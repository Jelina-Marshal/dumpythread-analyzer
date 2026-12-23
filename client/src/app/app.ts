import { Component, inject } from '@angular/core';
import { RouterLink, RouterOutlet } from '@angular/router';
import { PageTourLauncher } from './page-tour-launcher';

@Component({
  selector: 'app-root',
  imports: [RouterLink, RouterOutlet],
  template: `
    <header class="topbar">
      <div class="shell topbar-inner">
        <a class="brand" routerLink="/">
          <span class="brand-mark" aria-hidden="true"><i></i><i></i><i></i></span>
          DumpyThread <span>Analyzer</span>
        </a>
        @if (tour.open(); as openTour) {
          <button class="tour-icon" type="button" aria-label="Start page tour" aria-haspopup="dialog"
                  title="Page tour" (click)="openTour()"><span aria-hidden="true">?</span></button>
        }
      </div>
    </header>
    <main class="shell"><router-outlet /></main>
  `,
})
export class App {
  protected readonly tour = inject(PageTourLauncher);
}
