import { DecimalPipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { firstValueFrom } from 'rxjs';

import { AnalysisApi, apiError } from '../../api/analysis-api';
import { UploadThreadBackground } from './upload-thread-background';
import { DUMP_EXTENSIONS, MAX_FILE_BYTES, MAX_FILE_MIB, MAX_FILES } from './upload.constants';

@Component({
  imports: [DecimalPipe, UploadThreadBackground],
  templateUrl: './upload-screen.html',
})
export class UploadScreen {
  private readonly api = inject(AnalysisApi);
  private readonly router = inject(Router);
  readonly files = signal<File[]>([]);
  readonly error = signal('');
  readonly busy = signal(false);
  readonly dragging = signal(false);
  readonly maxFiles = MAX_FILES;
  readonly maxFileMib = MAX_FILE_MIB;
  readonly acceptedFiles = DUMP_EXTENSIONS.join(',');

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
    if (this.busy() || !this.files().length) return;
    this.busy.set(true);
    this.error.set('');
    try {
      const receipt = await firstValueFrom(this.api.upload(this.files()));
      await this.router.navigate(['/reports', receipt.analysisId]);
    } catch (error) {
      this.error.set(apiError(error, 'The dump could not be analyzed.'));
    } finally {
      this.busy.set(false);
    }
  }

  private add(incoming: File[]) {
    if (this.busy() || !incoming.length) return;
    const combined = [...this.files(), ...incoming];
    const unsupported = incoming.find(file => {
      const name = file.name.toLowerCase();
      return !DUMP_EXTENSIONS.some(extension => name.endsWith(extension));
    });
    const invalid = incoming.find(file => file.size === 0 || file.size > MAX_FILE_BYTES);
    if (combined.length > MAX_FILES) {
      this.error.set(`Choose at most ${MAX_FILES} files. Remove a file before adding more.`);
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
