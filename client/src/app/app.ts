import { Component } from '@angular/core';
import { RouterLink, RouterOutlet } from '@angular/router';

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
        <a class="nav-link" routerLink="/">New analysis</a>
      </div>
    </header>
    <main class="shell"><router-outlet /></main>
  `,
})
export class App {}
