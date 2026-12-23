import { DestroyRef, Signal, inject, signal } from '@angular/core';

/** Whether a media query holds, kept current while the caller lives. */
export function screen(query: string): Signal<boolean> {
  const list = matchMedia(query), holds = signal(list.matches), look = () => holds.set(list.matches);
  list.addEventListener('change', look);
  inject(DestroyRef).onDestroy(() => list.removeEventListener('change', look));
  return holds;
}
