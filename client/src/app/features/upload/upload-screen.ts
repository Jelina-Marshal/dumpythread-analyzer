import { DecimalPipe } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { Component, computed, inject, input, OnInit, output, signal } from '@angular/core';
import { firstValueFrom } from 'rxjs';

import { AnalysisApi, apiError } from '../../api/analysis-api';
import { PageTour } from '../../page-tour';
import { NewAnalysis } from './new-analysis';
import { UploadThreadBackground } from './upload-thread-background';
import { DUMP_EXTENSIONS, MAX_FILE_BYTES, MAX_FILE_MIB, MAX_FILES } from './upload.constants';

@Component({
  selector: 'app-upload-screen',
  imports: [DecimalPipe, UploadThreadBackground, PageTour],
  templateUrl: './upload-screen.html',
})
export class UploadScreen implements OnInit {
  readonly tourSteps = [
    { target: 'upload-files', title: 'Choose thread dumps', description: `Drop files here or use Browse files. You can add up to ${MAX_FILES} JVM text or JSON dumps, with a limit of ${MAX_FILE_MIB} MiB per file.` },
    { target: 'analyze', title: 'Analyze dumps', description: 'After selecting files, open the analysis report to inspect blocked threads, lock owners, and stack traces.' },
    { target: 'compare', title: 'Compare captures', description: 'For an intermittent hang, upload several captures from the same JVM and incident. Comparing them can reveal repeated waits.' },
    { target: 'sample', title: 'Try Sample Analysis', description: 'Open a report from bundled example dumps to explore the analyzer without uploading files.' },
  ];
  private readonly api = inject(AnalysisApi);
  private readonly newAnalysis = inject(NewAnalysis);
  readonly analysisId = input<string | null>(null);
  readonly uploaded = output<string>();
  readonly cancelled = output<void>();
  readonly files = signal<File[]>([]);
  readonly error = signal('');
  private readonly submitting = signal(false);
  readonly busy = computed(() => this.submitting() || (!this.analysisId() && this.newAnalysis.pending() !== null));
  readonly sampling = computed(() => !this.analysisId() && this.newAnalysis.pending() === 'sample');
  readonly checkingReport = signal(false);
  readonly reportUnavailable = signal(false);
  private readonly usedSlots = signal<number | null>(null);
  readonly slotsLeft = computed(() => {
    const used = this.usedSlots();
    return used === null ? null : Math.max(0, MAX_FILES - used);
  });
  readonly dragging = signal(false);
  readonly maxFiles = MAX_FILES;
  readonly maxFileMib = MAX_FILE_MIB;
  readonly acceptedFiles = DUMP_EXTENSIONS.join(',');

  async ngOnInit() {
    const id = this.analysisId();
    if (!id) return;
    this.checkingReport.set(true);
    try {
      const report = await firstValueFrom(this.api.report(id));
      this.usedSlots.set(report.dumps.length);
    } catch (error) {
      this.handleUploadError(error, 'Could not check whether the analysis is still available.', id);
    } finally {
      this.checkingReport.set(false);
    }
  }

  pick(input: HTMLInputElement) {
    this.add(Array.from(input.files ?? []));
    input.value = '';
  }

  drop(event: DragEvent) {
    event.preventDefault();
    this.dragging.set(false);
    this.add(Array.from(event.dataTransfer?.files ?? []));
  }

  remove(index: number) {
    this.files.update(files => files.filter((_, current) => current !== index));
    this.error.set('');
  }

  async analyze() {
    if (this.busy() || this.checkingReport() || this.slotsLeft() === 0 || !this.files().length) return;
    const targetReport = this.reportUnavailable() ? null : this.analysisId();
    await this.submit(this.files(), targetReport);
  }

  async trySampleAnalysis() {
    if (this.busy()) return;
    this.error.set('');
    try {
      await this.newAnalysis.trySample();
    } catch (error) {
      this.error.set(apiError(error, 'The sample could not be analyzed.'));
    }
  }

  private async submit(files: File[], targetReport: string | null) {
    this.submitting.set(true);
    this.error.set('');
    try {
      if (this.analysisId()) {
        const receipt = await firstValueFrom(this.api.upload(files, targetReport));
        this.uploaded.emit(receipt.analysisId);
      } else {
        await this.newAnalysis.upload(files);
      }
    } catch (error) {
      this.handleUploadError(error, 'The dump could not be analyzed.', targetReport);
    } finally {
      this.submitting.set(false);
    }
  }

  private handleUploadError(error: unknown, fallback: string, targetReport: string | null) {
    if (targetReport && error instanceof HttpErrorResponse && error.status === 404) {
      this.usedSlots.set(null);
      this.reportUnavailable.set(true);
      return;
    }
    this.error.set(apiError(error, fallback));
  }

  private add(incoming: File[]) {
    if (this.busy() || !incoming.length) return;
    const combined = [...this.files(), ...incoming];
    const unsupported = incoming.find(file => {
      const name = file.name.toLowerCase();
      return !DUMP_EXTENSIONS.some(extension => name.endsWith(extension));
    });
    const invalid = incoming.find(file => file.size === 0 || file.size > MAX_FILE_BYTES);
    const available = this.slotsLeft() ?? MAX_FILES;
    if (combined.length > available) {
      this.error.set(`Choose at most ${available} ${available === 1 ? 'file' : 'files'}. Remove a file before adding more.`);
    } else if (unsupported) {
      this.error.set(`${unsupported.name} has an unsupported extension. Choose a JVM thread dump (${DUMP_EXTENSIONS.join(', ')}).`);
    } else if (invalid) {
      this.error.set(`${invalid.name} must be nonempty and no larger than ${MAX_FILE_MIB} MiB.`);
    } else {
      this.files.set(combined);
      this.error.set('');
    }
  }
}
