import { Injectable, signal } from '@angular/core';

@Injectable({ providedIn: 'root' })
export class PageTourLauncher {
  readonly open = signal<(() => void) | null>(null);
}
