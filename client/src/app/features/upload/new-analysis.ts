import { Injectable, inject, signal } from '@angular/core';
import { NavigationSkipped, NavigationSkippedCode, NavigationStart, Router } from '@angular/router';
import { firstValueFrom } from 'rxjs';

import { AnalysisApi } from '../../api/analysis-api';
import { sampleDumps } from './sample-dumps';

@Injectable({ providedIn: 'root' })
export class NewAnalysis {
  private readonly api = inject(AnalysisApi);
  private readonly router = inject(Router);
  private readonly submitting = signal<'upload' | 'sample' | null>(null);
  readonly pending = this.submitting.asReadonly();

  upload(files: File[]) {
    return this.openReport(files, 'upload');
  }

  trySample() {
    return this.openReport(sampleDumps(), 'sample');
  }

  private async openReport(files: File[], kind: 'upload' | 'sample') {
    if (this.submitting()) return false;
    let navigationRequested = false;
    const navigation = this.router.events.subscribe(event => {
      if (event instanceof NavigationStart ||
          (event instanceof NavigationSkipped && event.code === NavigationSkippedCode.IgnoredSameUrlNavigation)) {
        navigationRequested = true;
      }
    });
    this.submitting.set(kind);
    try {
      const receipt = await firstValueFrom(this.api.upload(files, null));
      if (navigationRequested) return false;
      return await this.router.navigate(['/reports', receipt.analysisId], {
        queryParams: kind === 'sample' ? { sample: 'true' } : undefined,
      });
    } finally {
      navigation.unsubscribe();
      this.submitting.set(null);
    }
  }
}
