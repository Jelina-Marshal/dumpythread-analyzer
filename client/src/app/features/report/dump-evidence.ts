import { Component, input } from '@angular/core';

import { EvidenceExcerpt } from '../../api/analysis-api';

@Component({
  selector: 'app-dump-evidence',
  template: `
    @if (excerpts()?.length) {
      <details class="dump-evidence">
        <summary>View dump evidence</summary>
        @for (excerpt of excerpts(); track $index) {
          <div class="dump-evidence-excerpt">
            <p><strong>Dump {{ excerpt.part }} · {{ excerpt.role }}</strong></p>
            @for (line of excerpt.lines; track $index) {
              <div class="dump-evidence-line"><span class="muted">{{ line.location }}</span><code>{{ line.text }}</code></div>
            }
          </div>
        }
      </details>
    }
  `,
})
export class DumpEvidence {
  readonly excerpts = input<readonly EvidenceExcerpt[]>();
}
