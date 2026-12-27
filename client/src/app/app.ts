import { Component, inject } from '@angular/core';
import { RouterLink, RouterOutlet } from '@angular/router';
import { AppSidebar } from './app-sidebar';
import { PageTourLauncher } from './page-tour-launcher';

@Component({
  selector: 'app-root',
  imports: [AppSidebar, RouterLink, RouterOutlet],
  template: `
    <header class="topbar">
      <div class="shell topbar-inner">
        <div class="topbar-brand">
          <app-sidebar />
          <a class="brand" routerLink="/">DumpyThread <span>Analyzer</span></a>
        </div>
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
