import {Component} from '@angular/core';

/** Pencil drawn in the colour of its button, which carries the accessible name. */
@Component({
  selector: 'hulotask-pencil',
  standalone: true,
  template: `<svg viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M4 20h4L19 9a2.8 2.8 0 0 0-4-4L4 16v4zM13.5 6.5l4 4"/></svg>`,
  styles: [':host { display: inline-grid; place-items: center; }']
})
export class PencilIcon {}
