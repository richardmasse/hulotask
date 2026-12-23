import {Component} from '@angular/core';

/** Bin drawn in the colour of its button, which carries the accessible name. */
@Component({
  selector: 'hulotask-trash',
  standalone: true,
  template: `<svg viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M4 7h16M9 7V4.5h6V7M6.5 7l.8 12.5h9.4L17.5 7M10 11v5M14 11v5"/></svg>`,
  styles: [':host { display: inline-grid; place-items: center; }']
})
export class TrashIcon {}
