import { Component, DestroyRef, ElementRef, Injector, afterNextRender, inject, input, signal, viewChild } from '@angular/core';

import { PageTourLauncher } from './page-tour-launcher';

export interface TourStep {
  target: string;
  title: string;
  description: string;
}

@Component({
  selector: 'app-page-tour',
  host: {
    '(window:resize)': 'position()',
    '(window:scroll)': 'position()',
  },
  template: `
    <dialog #popup class="page-tour-dialog" aria-labelledby="tour-step-title">
      @if (steps()[index()]; as step) {
        <div class="dialog-header">
          <span class="muted">Step {{ index() + 1 }} of {{ steps().length }}</span>
          <button class="text-button" type="button" autofocus (click)="popup.close()">Close</button>
        </div>
        <div class="tour-step" aria-live="polite">
          <h2 id="tour-step-title">{{ step.title }}</h2>
          <p>{{ step.description }}</p>
        </div>
        <div class="tour-actions">
          <button class="button secondary" type="button" [disabled]="index() === 0" (click)="show(index() - 1)">Back</button>
          <button class="button primary" type="button" (click)="next()">
            {{ index() + 1 === steps().length ? 'Done' : 'Next' }}
          </button>
        </div>
      }
    </dialog>
  `,
})
export class PageTour {
  private readonly launcher = inject(PageTourLauncher);
  private readonly injector = inject(Injector);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef).nativeElement;
  private readonly popup = viewChild.required<ElementRef<HTMLDialogElement>>('popup');
  readonly pageSteps = input.required<readonly TourStep[]>();
  protected readonly steps = signal<readonly TourStep[]>([]);
  protected readonly index = signal(0);

  constructor() {
    const launch = () => this.start();
    this.launcher.open.set(launch);
    inject(DestroyRef).onDestroy(() => {
      if (this.launcher.open() === launch) this.launcher.open.set(null);
    });
  }

  private start() {
    this.steps.set(this.pageSteps().filter(step => this.target(step.target)));
    if (!this.steps().length) return;
    this.index.set(0);
    afterNextRender(() => {
      this.popup().nativeElement.showModal();
      this.reveal();
    }, { injector: this.injector });
  }

  protected show(index: number) {
    this.index.set(index);
    afterNextRender(() => this.reveal(), { injector: this.injector });
  }

  protected next() {
    if (this.index() + 1 === this.steps().length) this.popup().nativeElement.close();
    else this.show(this.index() + 1);
  }

  private target(name: string) {
    return this.host.parentElement?.querySelector<HTMLElement>(`[data-tour="${name}"]`);
  }

  private reveal() {
    const step = this.steps()[this.index()];
    this.target(step.target)?.scrollIntoView({ block: 'center', behavior: 'instant' });
    this.position();
  }

  protected position() {
    const popup = this.popup().nativeElement;
    if (!popup.open) return;
    const rect = this.target(this.steps()[this.index()].target)?.getBoundingClientRect();
    if (!rect) return;

    const edge = 12;
    const gap = 12;
    const viewportWidth = document.documentElement.clientWidth;
    const viewportHeight = document.documentElement.clientHeight;
    const above = rect.top - gap - edge;
    const below = viewportHeight - rect.bottom - gap - edge;
    const useBelow = below >= popup.scrollHeight || below >= above;
    const available = useBelow ? below : above;
    popup.style.maxHeight = `${Math.max(0, available)}px`;
    const left = Math.max(edge, Math.min(rect.left, viewportWidth - popup.offsetWidth - edge));
    const top = useBelow ? rect.bottom + gap : rect.top - gap - popup.offsetHeight;
    popup.style.left = `${left}px`;
    popup.style.top = `${Math.max(edge, Math.min(top, viewportHeight - popup.offsetHeight - edge))}px`;

    popup.style.setProperty('--spot-left', `${Math.max(0, rect.left - 4)}px`);
    popup.style.setProperty('--spot-top', `${Math.max(0, rect.top - 4)}px`);
    popup.style.setProperty('--spot-right', `${Math.min(viewportWidth, rect.right + 4)}px`);
    popup.style.setProperty('--spot-bottom', `${Math.min(viewportHeight, rect.bottom + 4)}px`);
  }
}
