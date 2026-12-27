import { Component, computed, inject, input, output, signal } from '@angular/core';
import { firstValueFrom } from 'rxjs';

import { AnalysisApi, apiError, Finding, FindingSource, SourceConnection, Suggestion } from '../../api/analysis-api';
import { FindingPromptDraft, FindingPrompts, findingTitle, singleFindingPrompt } from './finding-prompts';
import { DumpEvidence } from './dump-evidence';
import { ThreadName } from './thread-name';

interface SourcePreview {
  connection: SourceConnection;
  report?: FindingSource;
  error?: string;
}

@Component({
  selector: 'app-finding-card',
  imports: [DumpEvidence, ThreadName],
  templateUrl: './finding-card.html',
})
export class FindingCard {
  private readonly api = inject(AnalysisApi);
  private readonly prompts = inject(FindingPrompts);
  readonly analysisId = input.required<string>();
  readonly finding = input.required<Finding>();
  readonly sourceConnection = input<SourceConnection | null>(null);
  readonly selectable = input(false);
  readonly selected = input(false);
  readonly assignedNames = input<Record<string, string>>();
  readonly threadSelected = output<string>();
  readonly selectionChanged = output<boolean>();
  readonly draft = input<FindingPromptDraft>();
  readonly draftChanged = output<FindingPromptDraft | null>();
  private readonly sourcePreview = signal<SourcePreview | null>(null);
  readonly visibleSource = computed(() => {
    const preview = this.sourcePreview();
    return preview?.connection === this.sourceConnection() ? preview : null;
  });
  readonly jvmReported = computed(() => this.finding().kind === 'JVM_REPORTED_DEADLOCK');
  readonly deadlock = computed(() => this.jvmReported() || this.finding().kind === 'MONITOR_DEADLOCK');
  readonly title = computed(() => findingTitle(this.finding()));
  readonly selectionLabel = computed(() => {
    const finding = this.finding();
    const name = finding.threadName ?? finding.monitorWaits?.[0]?.waiterName;
    return `Include ${this.title()}, dump ${finding.part}${name ? ', ' + name : ''}`;
  });
  readonly suggestion = signal<Suggestion | null>(null);
  private readonly promptConnection = signal<SourceConnection | null>(null);
  private readonly promptSourceUnavailable = signal(false);
  readonly promptSourceChanged = computed(() => this.promptConnection() !== this.sourceConnection());
  readonly canRefreshPrompt = computed(() => this.promptSourceChanged() || this.promptSourceUnavailable());
  readonly prompt = signal('');
  readonly open = signal(false);
  readonly loading = signal(false);
  readonly error = signal('');
  readonly copyStatus = signal('');

  async toggleSource() {
    const connection = this.sourceConnection();
    if (!connection) return;
    if (this.visibleSource()) {
      this.sourcePreview.set(null);
      return;
    }

    const pending: SourcePreview = { connection };
    this.sourcePreview.set(pending);
    let preview: SourcePreview;
    try {
      const report = await firstValueFrom(this.api.findingSource(this.analysisId(), this.finding().findingId, connection));
      preview = { connection, report };
    } catch (error) {
      preview = { connection, error: apiError(error, 'The source preview could not be loaded.') };
    }
    if (this.sourcePreview() === pending) this.sourcePreview.set(preview);
  }

  async togglePrompt() {
    if (this.open()) {
      this.open.set(false);
      return;
    }
    this.open.set(true);
    if (!this.suggestion()) await this.preparePrompt(false);
  }

  async preparePrompt(replaceDraft = true) {
    if (this.loading()) return;
    this.loading.set(true);
    this.error.set('');
    this.copyStatus.set('');
    const connection = this.sourceConnection();
    const draft = replaceDraft ? undefined : this.draft();
    try {
      const prepared = await this.prompts.prepare(this.analysisId(), this.finding(), connection, this.visibleSource()?.report);
      this.suggestion.set(prepared.suggestion);
      this.prompt.set(draft?.text ?? singleFindingPrompt(prepared.section));
      this.promptConnection.set(draft ? draft.connection : connection);
      this.promptSourceUnavailable.set(prepared.sourceUnavailable);
      if (replaceDraft) this.draftChanged.emit(null);
    } catch (error) {
      this.error.set(apiError(error, 'The prompt could not be prepared. Reopen it to try again.'));
    } finally {
      this.loading.set(false);
    }
  }

  editPrompt(text: string) {
    this.prompt.set(text);
    this.copyStatus.set('');
    this.draftChanged.emit({ text, connection: this.promptConnection() });
  }

  async copy(preview: HTMLTextAreaElement) {
    try {
      await navigator.clipboard.writeText(this.prompt());
      this.copyStatus.set('Prompt copied.');
    } catch {
      preview.focus();
      preview.select();
      this.copyStatus.set('Clipboard unavailable. Copy the selected text manually.');
    }
  }
}
