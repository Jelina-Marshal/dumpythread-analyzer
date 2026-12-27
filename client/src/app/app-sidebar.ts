import { DOCUMENT } from '@angular/common';
import { Component, Injector, afterNextRender, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';

import { apiError } from './api/analysis-api';
import { NewAnalysis } from './features/upload/new-analysis';
import { DUMP_EXTENSIONS, MAX_FILES, MAX_FILE_MIB } from './features/upload/upload.constants';

const THEME_KEY = 'dumpythread.theme';
const THEMES = [
  { value: 'system', label: 'System default' },
  { value: 'light', label: 'Light' },
  { value: 'dark', label: 'Dark' },
] as const;
type Theme = typeof THEMES[number]['value'];

const PANEL_TITLES = { menu: 'Menu', guide: 'Thread Dump Guide', settings: 'Settings' };
type Panel = keyof typeof PANEL_TITLES;

@Component({
  selector: 'app-sidebar',
  imports: [RouterLink],
  templateUrl: './app-sidebar.html',
  styleUrl: './app-sidebar.css',
})
export class AppSidebar {
  private readonly document = inject(DOCUMENT);
  private readonly injector = inject(Injector);
  protected readonly newAnalysis = inject(NewAnalysis);
  protected readonly panel = signal<Panel>('menu');
  protected readonly titles = PANEL_TITLES;
  protected readonly error = signal('');
  protected readonly themes = THEMES;
  protected readonly theme = signal<Theme>('system');
  protected readonly maxFiles = MAX_FILES;
  protected readonly maxFileMib = MAX_FILE_MIB;
  protected readonly extensions = DUMP_EXTENSIONS.join(', ');

  constructor() {
    try {
      const saved = this.document.defaultView?.localStorage.getItem(THEME_KEY);
      this.theme.set(THEMES.find(option => option.value === saved)?.value ?? 'system');
    } catch {
      // The system theme still works when browser storage is unavailable.
    }
    this.document.documentElement.dataset['theme'] = this.theme();
  }

  protected setTheme(theme: Theme) {
    this.theme.set(theme);
    this.document.documentElement.dataset['theme'] = theme;
    try {
      this.document.defaultView?.localStorage.setItem(THEME_KEY, theme);
    } catch {
      // Keep the selection for this session when browser storage is unavailable.
    }
  }

  protected showPanel(panel: Panel, heading: HTMLElement) {
    this.panel.set(panel);
    afterNextRender(() => heading.focus(), { injector: this.injector });
  }

  protected closeFromBackdrop(event: MouseEvent, sidebar: HTMLDialogElement) {
    if (event.target === sidebar) sidebar.close();
  }

  protected async trySample(sidebar: HTMLDialogElement) {
    this.error.set('');
    try {
      if (await this.newAnalysis.trySample()) sidebar.close();
    } catch (error) {
      this.error.set(apiError(error, 'The sample could not be analyzed.'));
    }
  }
}
