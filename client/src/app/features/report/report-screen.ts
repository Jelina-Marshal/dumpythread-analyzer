import { DatePipe, DecimalPipe } from '@angular/common';
import { Component, inject, OnInit, signal } from '@angular/core';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { catchError, firstValueFrom, map, of, Subject, switchMap, timer } from 'rxjs';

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
  readonly selectedStates = signal<string[]>([]);
  readonly draftStates = signal<string[]>([]);
  private name = '';
  private readonly threadRequests = new Subject<{ page: number; delay: number }>();
  private detailRequest = 0;

  constructor() {
    this.threadRequests.pipe(
      switchMap(({ page, delay }) => {
        const name = this.name;
        const states = this.selectedStates();
        return (delay ? timer(delay) : of(0)).pipe(
          switchMap(() => this.api.threads(this.id, page, name, states)),
          map(threads => ({ threads, error: '' })),
          catchError(error => of({ threads: null, error: apiError(error, 'The thread list could not be loaded.') })),
        );
      }),
      takeUntilDestroyed(),
    ).subscribe(({ threads, error }) => {
      this.threads.set(threads);
      this.threadsError.set(error);
      this.threadsBusy.set(false);
    });
  }

  async ngOnInit() {
    try {
      this.report.set(await firstValueFrom(this.api.report(this.id)));
      this.loadThreads();
    } catch (error) {
      this.error.set(apiError(error, 'The analysis report could not be loaded.'));
    }
  }

  search(name: string) {
    this.name = name;
    this.loadThreads(0, 200);
  }

  openStateFilter(popup: HTMLDialogElement) {
    this.draftStates.set(this.selectedStates());
    popup.showModal();
  }

  pageCount(page: ThreadPage): number {
    return Math.ceil(page.total / page.size);
  }

  toggleState(state: string, checked: boolean) {
    this.draftStates.update(states => checked ? [...states, state] : states.filter(value => value !== state));
  }

  applyStates(states: string[], popup: HTMLDialogElement) {
    this.selectedStates.set(states);
    popup.close();
    this.loadThreads();
  }

  loadThreads(page = 0, delay = 0) {
    this.threadsBusy.set(true);
    this.threadsError.set('');
    this.threads.set(null);
    this.clearDetail();
    this.threadRequests.next({ page, delay });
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
