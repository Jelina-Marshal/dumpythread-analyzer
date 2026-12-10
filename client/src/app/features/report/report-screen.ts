import { DatePipe, DecimalPipe } from '@angular/common';
import { Component, inject, OnInit, signal } from '@angular/core';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { firstValueFrom } from 'rxjs';

import { AnalysisApi, apiError, Report, ThreadDetail, ThreadPage } from '../../api/analysis-api';
import { FindingCard } from './finding-card';

const FORMAT_NAMES: Record<string, string> = {
  HOTSPOT_THREAD_PRINT: 'HotSpot thread dump',
  JCMD_THREAD_DUMP_TEXT: 'jcmd text',
  JCMD_THREAD_DUMP_JSON: 'jcmd JSON',
};

@Component({
  imports: [RouterLink, DatePipe, DecimalPipe, FindingCard],
  templateUrl: './report-screen.html',
})
export class ReportScreen implements OnInit {
  private readonly api = inject(AnalysisApi);
  private readonly route = inject(ActivatedRoute);
  private readonly id = this.route.snapshot.paramMap.get('id') ?? '';
  readonly report = signal<Report | null>(null);
  readonly error = signal('');
  readonly threads = signal<ThreadPage | null>(null);
  readonly threadsBusy = signal(false);
  readonly threadsError = signal('');
  readonly activeThread = signal('');
  readonly detail = signal<ThreadDetail | null>(null);
  readonly detailError = signal('');
  readonly states = ['BLOCKED', 'RUNNABLE', 'WAITING', 'TIMED_WAITING', 'NEW', 'TERMINATED'];
  private filters = { name: '', state: '' };
  private detailRequest = 0;

  async ngOnInit() {
    try {
      this.report.set(await firstValueFrom(this.api.report(this.id)));
      await this.loadThreads();
    } catch (error) {
      this.error.set(apiError(error, 'The analysis report could not be loaded.'));
    }
  }

  filter(name: string, state: string) {
    this.filters = { name, state };
    void this.loadThreads();
  }

  async loadThreads(page = 0) {
    if (this.threadsBusy()) return;
    this.threadsBusy.set(true);
    this.threadsError.set('');
    this.threads.set(null);
    this.clearDetail();
    try {
      this.threads.set(await firstValueFrom(this.api.threads(this.id, page, this.filters.name, this.filters.state)));
    } catch (error) {
      this.threadsError.set(apiError(error, 'The thread list could not be loaded.'));
    } finally {
      this.threadsBusy.set(false);
    }
  }

  async showThread(threadId: string) {
    const alreadyOpen = this.activeThread() === threadId;
    this.clearDetail();
    if (alreadyOpen) return;

    const request = this.detailRequest;
    this.activeThread.set(threadId);
    try {
      const detail = await firstValueFrom(this.api.thread(this.id, threadId));
      if (request === this.detailRequest) this.detail.set(detail);
    } catch (error) {
      if (request === this.detailRequest) this.detailError.set(apiError(error, 'Thread details could not be loaded.'));
    }
  }

  formatLabel(format: string) {
    return FORMAT_NAMES[format] ?? format;
  }

  private clearDetail() {
    this.detailRequest++;
    this.activeThread.set('');
    this.detail.set(null);
    this.detailError.set('');
  }
}
