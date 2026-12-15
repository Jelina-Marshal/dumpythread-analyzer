import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';

export interface DumpReceipt {
  part: number;
  format: string;
  sizeBytes: number;
  captureTime: string | null;
  threadCount: number;
  threadsMissingState: number;
  threadsWithLockRecords: number;
  findingCount: number;
}

export interface Finding {
  findingId: string;
  kind: string;
  part: number;
  threadId: string | null;
  evidence: string;
  monitorWaits?: MonitorWait[];
}

interface MonitorWait {
  waiterThreadId: string;
  waiterName: string;
  monitor: string;
  ownerThreadId: string | null;
  ownerName: string | null;
  ownerTopFrame: string | null;
}

interface UploadReceipt {
  analysisId: string;
  dumps: DumpReceipt[];
  duplicatesSkipped: number;
}

export interface Report extends UploadReceipt {
  status: string;
  expiresAt: string;
  threadCount: number;
  findings: Finding[];
  recurringWaits?: RecurringWait[];
  limitations: string[];
}

interface RecurringWait {
  threadName: string;
  monitor: string;
  topFrame: string;
  parts: number[];
}

interface ThreadSummary {
  threadId: string;
  part: number;
  name: string;
  state: string | null;
  virtual: boolean | null;
}

export interface ThreadDetail extends ThreadSummary {
  stack: string[];
  locks: { kind: string; object: string }[];
}

export interface ThreadPage {
  page: number;
  size: number;
  total: number;
  items: ThreadSummary[];
}

export interface Suggestion {
  guidance: string;
  evidence: string;
  limitation: string;
}

@Injectable({ providedIn: 'root' })
export class AnalysisApi {
  private readonly http = inject(HttpClient);

  upload(files: File[], analysisId: string | null = null) {
    const body = new FormData();
    for (const file of files) body.append('dumps', file);
    const url = analysisId ? this.url(analysisId, 'dumps') : '/api/analyses';
    return this.http.post<UploadReceipt>(url, body);
  }

  report(id: string) {
    return this.http.get<Report>(this.url(id));
  }

  extendExpiry(id: string) {
    return this.http.post<Pick<Report, 'expiresAt'>>(this.url(id, 'extend-expiry'), {});
  }

  threads(id: string, page: number, name: string, states: string[]) {
    return this.http.get<ThreadPage>(this.url(id, 'threads'), {
      params: { page, size: 15, name, state: states.join(',') },
    });
  }

  thread(id: string, threadId: string) {
    return this.http.get<ThreadDetail>(this.url(id, 'threads', threadId));
  }

  suggestion(id: string, findingId: string) {
    return this.http.get<Suggestion>(this.url(id, 'findings', findingId, 'suggestion'));
  }

  private url(...segments: string[]) {
    return '/api/analyses/' + segments.map(encodeURIComponent).join('/');
  }
}

export function apiError(error: unknown, fallback: string): string {
  if (!(error instanceof HttpErrorResponse)) return fallback;
  if (error.status === 404) return 'This report or item is unavailable. Reports may expire or be evicted.';
  if (error.status === 413) return 'The upload exceeds the file or request size limit.';
  if (error.status === 0 || error.status >= 500) return 'The analysis server is unavailable. Try again shortly.';
  return typeof error.error?.detail === 'string' ? error.error.detail : fallback;
}
