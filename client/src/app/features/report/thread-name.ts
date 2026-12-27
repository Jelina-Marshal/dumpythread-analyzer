import { Component, computed, input, output } from '@angular/core';

export function threadLabel(name?: string | null, assignedName?: string): string {
  if (name?.trim()) return name;
  return assignedName ? `Unknown thread (assigned: ${assignedName})` : 'Unknown thread';
}

@Component({
  selector: 'app-thread-name',
  template: `
    @if (threadId(); as id) {
      <button type="button" class="thread-name-link" (click)="threadSelected.emit(id)">{{ label() }}</button>
    } @else {
      {{ label() }}
    }
  `,
})
export class ThreadName {
  readonly name = input<string | null>();
  readonly threadId = input<string | null>();
  readonly assignedNames = input<Record<string, string>>();
  readonly threadSelected = output<string>();
  protected readonly label = computed(() => {
    const id = this.threadId();
    return threadLabel(this.name(), id ? this.assignedNames()?.[id] : undefined);
  });
}
