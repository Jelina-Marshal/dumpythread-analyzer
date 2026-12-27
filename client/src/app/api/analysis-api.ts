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
  threadName?: string | null;
  evidence: string;
  monitorWaits?: MonitorWait[];
  dumpEvidence?: EvidenceExcerpt[];
}

export interface EvidenceExcerpt {
  part: number;
  role: string;
  lines: { location: string; text: string }[];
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
  assignedThreadNames?: Record<string, string>;
}

interface RecurringWait {
  threadName: string;
  monitor: string;
  topFrame: string;
  parts: number[];
  captureOwners?: {
    part: number;
    waiterThreadId?: string | null;
    ownerThreadId: string | null;
    ownerName: string | null;
    dumpEvidence?: EvidenceExcerpt[];
  }[];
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

export type ReportExportFormat = 'json' | 'zip';

export interface RepositoryConnection {
  repository: string;
  commit: string;
  sourceRoot: string;
}

export type SourceConnection = { sample: true }
  | { sample: false; repositories: readonly RepositoryConnection[] };

export interface FindingSource {
  source: string;
  sample: boolean;
  matches: {
    threadId?: string;
    threadName: string;
    role: string;
    path: string;
    line: number;
    url: string | null;
    excerpt: { number: number; text: string }[];
    suggestion: string;
    source: string;
  }[];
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

  exportReport(id: string, format: ReportExportFormat) {
    const url = format === 'zip' ? this.url(id, 'export', 'csv') : this.url(id, 'export');
    return this.http.get(url, { responseType: 'blob' });
  }

  extendExpiry(id: string) {
    return this.http.post<Pick<Report, 'expiresAt'>>(this.url(id, 'extend-expiry'), {});
  }

  threads(id: string, page: number, name: string, states: string[], revealThreadId?: string) {
    return this.http.get<ThreadPage>(this.url(id, 'threads'), {
      params: { page, size: 15, name, state: states.join(','), ...(revealThreadId ? { revealThreadId } : {}) },
    });
  }

  thread(id: string, threadId: string) {
    return this.http.get<ThreadDetail>(this.url(id, 'threads', threadId));
  }

  suggestion(id: string, findingId: string) {
    return this.http.get<Suggestion>(this.url(id, 'findings', findingId, 'suggestion'));
  }

  findingSource(id: string, findingId: string, connection: SourceConnection) {
    const url = this.url(id, 'findings', findingId, 'source');
    return connection.sample
      ? this.http.get<FindingSource>(url, { params: { sample: true } })
      : this.http.post<FindingSource>(url, connection.repositories);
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

export async function reportExportError(error: unknown): Promise<string> {
  if (error instanceof HttpErrorResponse && error.status === 404 && error.error instanceof Blob) {
    try {
      const problem = JSON.parse(await error.error.text());
      if (typeof problem?.detail === 'string' && problem.detail.startsWith('No static resource ')) {
        return 'Restart the backend with the current build to enable report export.';
      }
    } catch {
      return apiError(error, 'The report could not be exported.');
    }
  }
  return apiError(error, 'The report could not be exported.');
}
