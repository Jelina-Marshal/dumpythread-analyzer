import { DatePipe, DecimalPipe, NgTemplateOutlet } from '@angular/common';
import { Component, computed, inject, OnInit, signal, viewChild } from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { catchError, firstValueFrom, map, of, Subject, switchMap, timer } from 'rxjs';

import { AnalysisApi, apiError, Finding, Report, ReportExportFormat, reportExportError, SourceConnection, ThreadDetail, ThreadPage } from '../../api/analysis-api';
import { FindingCard } from './finding-card';
import { combinedFindingPrompt, editedFindingSection, FindingPromptDraft, FindingPrompts } from './finding-prompts';
import { UploadScreen } from '../upload/upload-screen';

const FORMAT_NAMES: Record<string, string> = {
  HOTSPOT_THREAD_PRINT: 'HotSpot thread dump',
  JCMD_THREAD_DUMP_TEXT: 'jcmd text',
  JCMD_THREAD_DUMP_JSON: 'jcmd JSON',
};
const EXPIRY_WARNING_SECONDS = 10 * 60;
const DEFAULT_FINDINGS_PAGE_SIZE = 5;
const SAMPLE_REPOSITORY = {
  repository: 'apache/commons-lang',
  commit: '31d874d6fdbe1c581da2e1d76e3330e2e4d6ec8a',
  sourceRoot: 'src/main/java',
};

interface ExpandedThread {
  detail?: ThreadDetail;
  error?: string;
}

@Component({
  imports: [RouterLink, DatePipe, DecimalPipe, NgTemplateOutlet, FindingCard, UploadScreen],
  templateUrl: './report-screen.html',
})
export class ReportScreen implements OnInit {
  private readonly api = inject(AnalysisApi);
  private readonly findingPrompts = inject(FindingPrompts);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private get id() { return this.route.snapshot.paramMap.get('id') ?? ''; }
  readonly report = signal<Report | null>(null);
  readonly sourceConnection = signal<SourceConnection | null>(
    this.route.snapshot.queryParamMap.get('sample') === 'true' ? { sample: true } : null,
  );
  readonly addingDumps = signal(false);
  readonly dumpUpload = viewChild(UploadScreen);
  readonly deadlocks = computed(() => (this.report()?.findings ?? []).filter(
    finding => finding.kind === 'JVM_REPORTED_DEADLOCK' || finding.kind === 'MONITOR_DEADLOCK',
  ));
  readonly otherFindings = computed(() => (this.report()?.findings ?? []).filter(
    finding => finding.kind !== 'JVM_REPORTED_DEADLOCK' && finding.kind !== 'MONITOR_DEADLOCK',
  ));
  readonly findingsPage = signal(1);
  readonly findingsPageSizes = [DEFAULT_FINDINGS_PAGE_SIZE, 10, 15, 25, 50];
  readonly findingsPageSize = signal(DEFAULT_FINDINGS_PAGE_SIZE);
  readonly findingsPageCount = computed(() => Math.ceil(this.otherFindings().length / this.findingsPageSize()));
  readonly visibleFindings = computed(() => {
    const size = this.findingsPageSize();
    const first = (this.findingsPage() - 1) * size;
    return this.otherFindings().slice(first, first + size);
  });
  readonly selectingFindings = signal(false);
  readonly selectedFindings = signal(new Set<string>());
  readonly findingDrafts = signal(new Map<string, FindingPromptDraft>());
  readonly combinedPrompt = signal('');
  readonly combining = signal(false);
  readonly combineError = signal('');
  readonly combinedCopyStatus = signal('');
  private readonly now = signal(Date.now());
  readonly secondsRemaining = computed(() => {
    const report = this.report();
    return report ? Math.max(0, Math.ceil((Date.parse(report.expiresAt) - this.now()) / 1000)) : 0;
  });
  readonly countdown = computed(() => {
    const seconds = this.secondsRemaining();
    return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`;
  });
  readonly showExpiryControls = computed(() => {
    const remaining = this.secondsRemaining();
    return remaining > 0 && remaining <= EXPIRY_WARNING_SECONDS;
  });
  readonly extending = signal(false);
  readonly expiryMessage = signal('');
  readonly expiryError = signal('');
  readonly exporting = signal(false);
  readonly exportError = signal('');
  readonly error = signal('');
  readonly threads = signal<ThreadPage | null>(null);
  readonly threadsBusy = signal(false);
  readonly threadsError = signal('');
  readonly expandedThreads = signal(new Map<string, ExpandedThread>());
  readonly states = ['BLOCKED', 'RUNNABLE', 'WAITING', 'TIMED_WAITING', 'NEW', 'TERMINATED'];
  readonly selectedStates = signal<string[]>([]);
  readonly draftStates = signal<string[]>([]);
  private name = '';
  private readonly threadRequests = new Subject<{ page: number; delay: number }>();

  constructor() {
    timer(0, 1000).pipe(takeUntilDestroyed()).subscribe(() => this.now.set(Date.now()));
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

  async extendExpiry() {
    if (this.extending() || !this.secondsRemaining()) return;
    this.extending.set(true);
    this.expiryMessage.set('');
    this.expiryError.set('');
    try {
      const { expiresAt } = await firstValueFrom(this.api.extendExpiry(this.id));
      this.now.set(Date.now());
      this.report.update(report => report && { ...report, expiresAt });
      this.expiryMessage.set('Report availability extended by 30 minutes.');
    } catch (error) {
      this.expiryError.set(apiError(error, 'The report expiry could not be extended.'));
    } finally {
      this.extending.set(false);
    }
  }

  async ngOnInit() {
    await this.refreshReport();
  }

  showFindingsPage(page: number, heading: HTMLElement) {
    this.findingsPage.set(page);
    heading.focus({ preventScroll: true });
    heading.scrollIntoView({ block: 'start' });
  }

  changeFindingsPageSize(size: string, heading: HTMLElement) {
    const count = Number(size);
    if (!this.findingsPageSizes.includes(count)) return;
    this.findingsPageSize.set(count);
    this.showFindingsPage(1, heading);
  }

  toggleFindingSelection() {
    this.selectingFindings.update(selecting => !selecting);
    this.selectedFindings.set(new Set());
  }

  selectFinding(id: string, selected: boolean) {
    this.selectedFindings.update(current => {
      const next = new Set(current);
      if (selected) next.add(id);
      else next.delete(id);
      return next;
    });
  }

  saveFindingDraft(id: string, draft: FindingPromptDraft | null) {
    this.findingDrafts.update(current => {
      const next = new Map(current);
      if (draft) next.set(id, draft);
      else next.delete(id);
      return next;
    });
  }

  async previewCombinedPrompt(dialog: HTMLDialogElement) {
    const report = this.report();
    if (!report || this.combining()) return;
    const selected = this.selectedFindings();
    const findings = report.findings.filter(finding => selected.has(finding.findingId));
    if (!findings.length) return;

    const connection = this.sourceConnection();
    const drafts = this.findingDrafts();
    this.combinedPrompt.set('');
    this.combineError.set('');
    this.combinedCopyStatus.set('');
    this.combining.set(true);
    dialog.showModal();

    try {
      const sections: string[] = [];
      for (const finding of findings) {
        if (!dialog.open) return;
        const draft = drafts.get(finding.findingId);
        if (draft?.text.trim()) {
          sections.push(editedFindingSection(finding, draft, connection));
        } else {
          const prepared = await this.findingPrompts.prepare(report.analysisId, finding, connection);
          sections.push(prepared.section);
        }
      }
      if (dialog.open) this.combinedPrompt.set(combinedFindingPrompt(sections));
    } catch (error) {
      this.combineError.set(apiError(error, 'The combined prompt could not be prepared. Close this window and try again.'));
    } finally {
      this.combining.set(false);
    }
  }

  async copyCombinedPrompt(preview: HTMLTextAreaElement) {
    try {
      await navigator.clipboard.writeText(this.combinedPrompt());
      this.combinedCopyStatus.set('Combined prompt copied.');
    } catch {
      preview.focus();
      preview.select();
      this.combinedCopyStatus.set('Clipboard unavailable. Copy the selected text manually.');
    }
  }

  openExport(dialog: HTMLDialogElement) {
    this.exportError.set('');
    dialog.showModal();
  }

  dismissOnBackdrop(event: MouseEvent, dialog: HTMLDialogElement) {
    if ('closedBy' in HTMLDialogElement.prototype || event.target !== dialog) return;

    const bounds = dialog.getBoundingClientRect();
    const outside = event.clientX < bounds.left || event.clientX >= bounds.right
      || event.clientY < bounds.top || event.clientY >= bounds.bottom;
    if (outside && dialog.dispatchEvent(new Event('cancel', { cancelable: true }))) {
      dialog.close();
    }
  }

  connectRepository(repository: string, commit: string, sourceRoot: string, dialog: HTMLDialogElement) {
    this.sourceConnection.set({ sample: false, repository: repository.trim(), commit: commit.trim(), sourceRoot: sourceRoot.trim() });
    dialog.close();
  }

  fillSampleRepository(repository: HTMLInputElement, commit: HTMLInputElement, sourceRoot: HTMLInputElement) {
    repository.value = SAMPLE_REPOSITORY.repository;
    commit.value = SAMPLE_REPOSITORY.commit;
    sourceRoot.value = SAMPLE_REPOSITORY.sourceRoot;
  }

  async exportReport(format: ReportExportFormat, dialog: HTMLDialogElement) {
    const report = this.report();
    if (!report || this.exporting() || !this.secondsRemaining()) return;
    this.exporting.set(true);
    this.exportError.set('');
    try {
      const blob = await firstValueFrom(this.api.exportReport(report.analysisId, format));
      const url = URL.createObjectURL(blob);
      const link = document.createElement('a');
      link.href = url;
      link.download = `dumpythread-analysis-${report.analysisId}.${format}`;
      document.body.append(link);
      link.click();
      link.remove();
      setTimeout(() => URL.revokeObjectURL(url), 1000);
      dialog.close();
    } catch (error) {
      this.exportError.set(await reportExportError(error));
    } finally {
      this.exporting.set(false);
    }
  }

  openAddDumps(dialog: HTMLDialogElement) {
    this.addingDumps.set(true);
    dialog.showModal();
  }

  cancelAddDumps(event: Event) {
    if (this.dumpUpload()?.busy()) event.preventDefault();
  }

  async finishAddDumps(analysisId: string, dialog: HTMLDialogElement) {
    dialog.close();
    if (analysisId !== this.id) {
      await this.router.navigate(['/reports', analysisId]);
      this.sourceConnection.set(null);
      this.findingDrafts.set(new Map());
      this.selectedFindings.set(new Set());
      this.selectingFindings.set(false);
      this.name = '';
      this.selectedStates.set([]);
    }
    await this.refreshReport();
  }

  private async refreshReport() {
    try {
      const report = await firstValueFrom(this.api.report(this.id));
      this.findingsPage.set(1);
      this.report.set(report);
      this.error.set('');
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
    this.expandedThreads.set(new Map());
    this.threadRequests.next({ page, delay });
  }

  async showThread(threadId: string) {
    const rows = new Map(this.expandedThreads());
    if (rows.delete(threadId)) {
      this.expandedThreads.set(rows);
      return;
    }
    const pending: ExpandedThread = {};
    this.expandedThreads.set(rows.set(threadId, pending));
    let result: ExpandedThread;
    try {
      result = { detail: await firstValueFrom(this.api.thread(this.id, threadId)) };
    } catch (error) {
      result = { error: apiError(error, 'Thread details could not be loaded.') };
    }
    this.expandedThreads.update(current => current.get(threadId) === pending
      ? new Map(current).set(threadId, result)
      : current);
  }

  formatLabel(format: string) {
    return FORMAT_NAMES[format] ?? format;
  }

}
