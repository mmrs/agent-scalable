import { Component, ElementRef, inject } from '@angular/core';

/** The cross of the text field inside it: there while the field holds text (styles.css), and it empties the field as typing would. */
@Component({
  selector: 'app-clear',
  template: `<ng-content /><button type="button" aria-label="Clear" (click)="clear()"><svg viewBox="0 0 24 24"><path d="M6 6l12 12M18 6L6 18"/></svg></button>`,
})
export class Clear {
  private readonly box = inject<ElementRef<HTMLElement>>(ElementRef).nativeElement;
  protected clear(): void {
    const field = this.box.querySelector('input')!;
    field.value = '';
    field.dispatchEvent(new Event('input', { bubbles: true }));
    field.focus();
  }
}
