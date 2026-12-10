import { DecimalPipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { firstValueFrom } from 'rxjs';

import { AnalysisApi, apiError } from '../../api/analysis-api';

const MAX_FILES = 4;
const MAX_FILE_BYTES = 4 * 1024 * 1024;

@Component({
  imports: [DecimalPipe],
  templateUrl: './upload-screen.html',
})
export class UploadScreen {
  private readonly api = inject(AnalysisApi);
  private readonly router = inject(Router);
  readonly files = signal<File[]>([]);
  readonly error = signal('');
  readonly busy = signal(false);
  readonly dragging = signal(false);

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
    const invalid = incoming.find(file => file.size === 0 || file.size > MAX_FILE_BYTES);
    if (combined.length > MAX_FILES) {
      this.error.set('Choose at most four files. Remove a file before adding more.');
    } else if (invalid) {
      this.error.set(`${invalid.name} must be nonempty and no larger than 4 MiB.`);
    } else {
      this.files.set(combined);
      this.error.set('');
    }
  }
}
