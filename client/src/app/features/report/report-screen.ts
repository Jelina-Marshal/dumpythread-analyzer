import { DatePipe, DecimalPipe, NgTemplateOutlet } from '@angular/common';
import { afterNextRender, Component, computed, ElementRef, inject, Injector, OnInit, signal, viewChild } from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { catchError, firstValueFrom, map, of, Subject, switchMap, timer } from 'rxjs';

import { AnalysisApi, apiError, Finding, Report, ReportExportFormat, reportExportError, RepositoryConnection, SourceConnection, ThreadDetail, ThreadPage } from '../../api/analysis-api';
import { FindingCard } from './finding-card';
import { DumpEvidence } from './dump-evidence';
import { ThreadName, threadLabel } from './thread-name';
import { PageTour } from '../../page-tour';
import { combinedFindingPrompt, dumpEvidencePrompt, editedFindingSection, FindingPromptDraft, FindingPrompts, findingTitle } from './finding-prompts';
import { UploadScreen } from '../upload/upload-screen';
import { UploadThreadBackground } from '../upload/upload-thread-background';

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

function isDeadlock(finding: Finding) {
  return finding.kind === 'JVM_REPORTED_DEADLOCK' || finding.kind === 'MONITOR_DEADLOCK';
}

function findingSearchText(finding: Finding) {
  const waits = (finding.monitorWaits ?? []).flatMap(wait => [wait.waiterName, wait.monitor, wait.ownerName, wait.ownerTopFrame]);
  return [findingTitle(finding), 'dump ' + finding.part, finding.threadName, finding.evidence, ...waits]
    .join(' ').toLowerCase();
}

function searchTerms(query: string) {
  return query.trim().toLowerCase().split(/\s+/).filter(Boolean);
}

const REPORT_TOUR_STEPS = [
  { target: 'summary', title: 'Capture overview', description: 'Start with the capture counts and findings summary. Use Capture Details to see which dumps were analyzed and what evidence they contain.' },
  { target: 'deadlocks', title: 'Top Findings', description: 'Review deadlocks first. A finding shows the participating threads and any captured monitor ownership.' },
  { target: 'recurring', title: 'Recurring Monitor Waits', description: 'Compare repeated waits across dumps from the same JVM. Waiting at shows where the thread was blocked, and each dump lists its lock owner when available.' },
  { target: 'findings', title: 'Per-Capture Findings', description: 'Search findings from individual dumps. Review the waiting thread and its lock owner, then open Preview Prompt for investigation guidance.' },
  { target: 'threads', title: 'Threads', description: 'Search by thread name or filter by state. Expand a thread to inspect its stack trace and recorded locks and waits.' },
  { target: 'repositories', title: 'Source Repositories', description: 'Connect up to four public GitHub repositories with their deployed commits and Java source roots. View Source checks captured frames for matching code.' },
  { target: 'combine', title: 'Combine Prompts', description: 'Select individual cards or use Select All in a section. Preview the combined prompt, edit it, and review it for sensitive details before copying.' },
  { target: 'add', title: 'Add Dumps', description: 'Add follow-up captures from the same JVM to compare with the captures already in this report.' },
  { target: 'expiry', title: 'Report expiry', description: 'Extend the report by 30 minutes while it is still available.' },
  { target: 'export', title: 'Export Report', description: 'Save the report as JSON or CSV before it expires.' },
  { target: 'captures', title: 'Capture Details', description: 'Review the analyzed dumps and the evidence each capture contains.' },
];

@Component({
  imports: [RouterLink, DatePipe, DecimalPipe, NgTemplateOutlet, FindingCard, DumpEvidence, ThreadName, UploadScreen, UploadThreadBackground, PageTour],
  templateUrl: './report-screen.html',
})
export class ReportScreen implements OnInit {
  readonly tourSteps = REPORT_TOUR_STEPS;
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
  readonly topFindingQuery = signal('');
  readonly recurringWaitQuery = signal('');
  private readonly topFindingTerms = computed(() => searchTerms(this.topFindingQuery()));
  readonly allDeadlocks = computed(() => this.report()?.findings.filter(isDeadlock) ?? []);
  readonly allRecurringWaits = computed(() => (this.report()?.recurringWaits ?? []).map((wait, index) => ({
    ...wait,
    waiterThreadId: wait.captureOwners?.find(capture => capture.waiterThreadId)?.waiterThreadId,
    dumpEvidence: wait.captureOwners?.flatMap(owner => owner.dumpEvidence ?? []),
    selectionId: `recurring-wait:${JSON.stringify([wait.threadName, wait.monitor, wait.topFrame, wait.parts, index])}`,
  })));
  readonly deadlocks = computed(() => this.filterFindingList(this.allDeadlocks(), this.topFindingTerms()));
  readonly recurringWaits = computed(() => {
    const terms = searchTerms(this.recurringWaitQuery());
    const waits = this.allRecurringWaits();
    if (!terms.length) return waits;
    return waits.filter(wait => {
      const text = ['recurring monitor waits', wait.threadName, wait.monitor, wait.topFrame,
        ...wait.parts.map(part => `dump ${part}`)].join(' ').toLowerCase();
      return terms.every(term => text.includes(term));
    });
  });
  readonly filteringTopFindings = computed(() => this.topFindingTerms().length > 0);
  readonly captureFindingQuery = signal('');
  private readonly captureFindingTerms = computed(() => searchTerms(this.captureFindingQuery()));
  readonly filteringCaptureFindings = computed(() => this.captureFindingTerms().length > 0);
  readonly allCaptureFindings = computed(() => this.report()?.findings.filter(finding => !isDeadlock(finding)) ?? []);
  readonly otherFindings = computed(() => this.filterFindingList(this.allCaptureFindings(), this.captureFindingTerms()));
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
  readonly matchingTopFindingIds = computed(() => this.deadlocks().map(finding => finding.findingId));
  readonly matchingRecurringWaitIds = computed(() => this.recurringWaits().map(wait => wait.selectionId));
  readonly matchingCaptureFindingIds = computed(() => this.otherFindings().map(finding => finding.findingId));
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
  readonly threadQuery = signal('');
  readonly threadSection = viewChild<ElementRef<HTMLElement>>('threadSection');
  readonly threadLabel = threadLabel;
  private readonly injector = inject(Injector);
  private readonly threadRequests = new Subject<{ page: number; delay: number; threadId?: string }>();

  constructor() {
    timer(0, 1000).pipe(takeUntilDestroyed()).subscribe(() => this.now.set(Date.now()));
    this.threadRequests.pipe(
      switchMap(({ page, delay, threadId }) => {
        const name = this.threadQuery();
        const states = this.selectedStates();
        return (delay ? timer(delay) : of(0)).pipe(
          switchMap(() => this.api.threads(this.id, page, name, states, threadId)),
          map(threads => ({ threads, error: '', threadId })),
          catchError(error => of({ threads: null, error: apiError(error, 'The thread list could not be loaded.'), threadId })),
        );
      }),
      takeUntilDestroyed(),
    ).subscribe(({ threads, error, threadId }) => {
      this.threads.set(threads);
      this.threadsError.set(error);
      this.threadsBusy.set(false);
      if (threadId && threads) void this.openLinkedThread(threadId, threads);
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

  searchCaptureFindings(query: string) {
    this.captureFindingQuery.set(query);
    this.findingsPage.set(1);
  }

  private filterFindingList(findings: Finding[], terms: string[]) {
    if (!terms.length) return findings;
    return findings.filter(finding => {
      const text = findingSearchText(finding);
      return terms.every(term => text.includes(term));
    });
  }

  toggleFindingSelection() {
    this.selectingFindings.update(selecting => !selecting);
    this.selectedFindings.set(new Set());
  }

  hasUnselectedMatches(ids: readonly string[]) {
    const selected = this.selectedFindings();
    return ids.some(id => !selected.has(id));
  }

  toggleMatchingFindings(ids: readonly string[]) {
    const updateSelection = this.hasUnselectedMatches(ids) ? 'add' : 'delete';
    this.selectedFindings.update(selected => {
      const next = new Set(selected);
      for (const id of ids) {
        next[updateSelection](id);
      }
      return next;
    });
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
    const waits = this.allRecurringWaits().filter(wait => selected.has(wait.selectionId));
    if (!findings.length && !waits.length) return;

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
      for (const wait of waits) {
        sections.push([
          'Recurring Monitor Wait',
          `Thread: ${wait.threadName || 'Unnamed thread'}`,
          `Monitor: ${wait.monitor}`,
          `Observed waiting to acquire in dumps: ${wait.parts.join(', ')}`,
          `Top frame: ${wait.topFrame}`,
          ...dumpEvidencePrompt(wait.dumpEvidence),
          'Compare captures from the same JVM. These snapshots do not establish how long the thread was blocked between captures.',
        ].join('\n'));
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

  readonly maxRepositories = 4;
  readonly repositoryDrafts = signal<RepositoryConnection[]>([]);

  openRepositories(dialog: HTMLDialogElement) {
    const connection = this.sourceConnection();
    this.repositoryDrafts.set(connection && !connection.sample && connection.repositories.length
      ? [...connection.repositories]
      : [this.emptyRepository()]);
    dialog.showModal();
  }

  addRepository() {
    this.repositoryDrafts.update(rows => [...rows, this.emptyRepository()]);
  }

  removeRepository(index: number) {
    this.repositoryDrafts.update(rows => rows.filter((_, row) => row !== index));
  }

  editRepository(index: number, field: keyof RepositoryConnection, value: string) {
    this.repositoryDrafts.update(rows => rows.map((row, i) => i === index ? { ...row, [field]: value } : row));
  }

  fillSampleRepository() {
    this.repositoryDrafts.update(rows => [SAMPLE_REPOSITORY, ...rows.slice(1)]);
  }

  connectRepositories(dialog: HTMLDialogElement) {
    const repositories = this.repositoryDrafts().map(row => ({
      repository: row.repository.trim(),
      commit: row.commit.trim(),
      sourceRoot: row.sourceRoot.trim(),
    }));
    this.sourceConnection.set(repositories.length ? { sample: false, repositories } : null);
    dialog.close();
  }

  private emptyRepository(): RepositoryConnection {
    return { repository: '', commit: '', sourceRoot: 'src/main/java' };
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
      this.topFindingQuery.set('');
      this.recurringWaitQuery.set('');
      this.searchCaptureFindings('');
      this.selectedFindings.set(new Set());
      this.selectingFindings.set(false);
      this.threadQuery.set('');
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
    this.threadQuery.set(name);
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

  revealThread(threadId: string) {
    this.threadQuery.set('');
    this.selectedStates.set([]);
    this.loadThreads(0, 0, threadId);
  }

  private async openLinkedThread(threadId: string, page: ThreadPage) {
    if (!page.items.some(thread => thread.threadId === threadId)) {
      this.threadsError.set('The linked thread could not be located. Make sure the backend is running the current build.');
      return;
    }
    await this.openThread(threadId);
    if (this.threads() !== page || !this.expandedThreads().has(threadId)) return;
    afterNextRender(() => {
      if (this.threads() !== page || !this.expandedThreads().has(threadId)) return;
      const row = this.threadSection()?.nativeElement.querySelector<HTMLElement>(
        `[data-thread-id="${CSS.escape(threadId)}"]`,
      );
      row?.focus({ preventScroll: true });
      row?.scrollIntoView({ block: 'start', behavior: 'instant' });
    }, { injector: this.injector });
  }

  loadThreads(page = 0, delay = 0, threadId?: string) {
    this.threadsBusy.set(true);
    this.threadsError.set('');
    this.threads.set(null);
    this.expandedThreads.set(new Map());
    this.threadRequests.next({ page, delay, threadId });
  }

  toggleThread(threadId: string) {
    const rows = new Map(this.expandedThreads());
    if (rows.delete(threadId)) {
      this.expandedThreads.set(rows);
      return;
    }
    void this.openThread(threadId);
  }

  private async openThread(threadId: string) {
    const rows = new Map(this.expandedThreads());
    if (rows.has(threadId)) return;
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
