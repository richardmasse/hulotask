import {Component, EventEmitter, Input, Output} from '@angular/core';
import {FormsModule} from '@angular/forms';
import {JsonSchema} from './model';
import {TranslatePipe} from './i18n';

type Kind = 'enum' | 'password' | 'code' | 'expression' | 'workflow' | 'date' | 'month' | 'datetime' | 'time' | 'number' | 'boolean' | 'list' | 'map' | 'object' | 'json' | 'text';

let counter = 0;

/**
 * Renders a form from a JSON Schema and emits a new value object on every change. Supports enums,
 * dates, numbers, booleans, string lists, key/value maps, nested objects and a JSON fallback. With
 * {@code expressions}, any field can hold a ${...} expression (${inputs.x}, ${format(today(), 'yyyyMMdd')}…) instead of a typed value.
 */
@Component({
  selector: 'hulotask-schema-form',
  standalone: true,
  imports: [FormsModule, TranslatePipe],
  template: `
@for (key of keys(); track key) {
  @let prop = schema.properties![key];
  @let kind = kindOf(prop);
  @let expr = isExpression(key);
  <div class="sf-field" [class.sf-wide]="kind === 'code' || kind === 'object' || kind === 'map' || kind === 'json' || kind === 'list'">
    <div class="sf-label">
      <label [attr.for]="uid + key">{{ (prop.title || key) | t }}@if (isRequired(key)) {<b class="sf-required">*</b>}</label>
      @if (expressions && kind !== 'object' && kind !== 'map' && kind !== 'boolean') {
        <button type="button" class="sf-fx" [class.on]="expr" [disabled]="readOnly" (click)="toggleExpression(key)"
                [attr.aria-label]="'sf.expressionFor' | t:{key: key}" [title]="'sf.useExpression' | t">ƒx</button>
      }
    </div>
    @if (expr) {
      <input [id]="uid + key" class="sf-expression" [attr.list]="uid + 'suggestions'" [disabled]="readOnly" [ngModel]="text(key)"
             (ngModelChange)="setText(key, $event)" placeholder="\${inputs.nom}" spellcheck="false">
    } @else {
      @switch (kind) {
        @case ('enum') {
          <select [id]="uid + key" [disabled]="readOnly" [ngModel]="text(key)" (ngModelChange)="setText(key, $event)">
            <option value="">{{ prop.default !== undefined ? ('sf.default' | t:{value: prop.default}) : '—' }}</option>
            @for (option of prop.enum!; track option) {<option [value]="option">{{ (prop['x-labels']?.[option] || option) | t }}</option>}
          </select>
        }
        @case ('workflow') {
          <select [id]="uid + key" [disabled]="readOnly" [ngModel]="text(key)" (ngModelChange)="setText(key, $event)">
            <option value="">{{'Choisir un workflow…'|t}}</option>
            @for (id of workflowIds; track id) {<option [value]="id">{{ workflowNames[id] || id }}</option>}
          </select>
        }
        @case ('expression') {
          <input [id]="uid + key" class="sf-expression" [attr.list]="uid + 'suggestions'" [disabled]="readOnly" [ngModel]="text(key)"
                 (ngModelChange)="setText(key, $event)" [placeholder]="'condition.placeholder' | t" spellcheck="false">
        }
        @case ('code') {
          <textarea [id]="uid + key" class="sf-code" rows="4" spellcheck="false" [disabled]="readOnly" [ngModel]="text(key)"
                    (ngModelChange)="setText(key, $event)"></textarea>
        }
        @case ('password') {
          <input type="password" autocomplete="new-password" [id]="uid + key" [disabled]="readOnly" [ngModel]="saved(key) ? '' : text(key)"
                 (ngModelChange)="setText(key, $event)" [placeholder]="saved(key) ? ('sf.passwordSaved' | t) : ''">
          @if (saved(key) && !readOnly) {<button type="button" class="ghost small" (click)="set(key, undefined)">{{'sf.passwordClear'|t}}</button>}
        }
        @case ('boolean') {
          <label class="sf-switch"><input type="checkbox" [id]="uid + key" [disabled]="readOnly" [ngModel]="value[key] === true"
                 (ngModelChange)="set(key, $event ? true : undefined)"><span></span>{{ (value[key] === true ? 'Oui' : 'Non') | t }}</label>
        }
        @case ('number') {
          <input [id]="uid + key" inputmode="decimal" [disabled]="readOnly" [ngModel]="text(key)" (ngModelChange)="setNumber(key, $event)"
                 [placeholder]="prop.default !== undefined ? '' + prop.default : ''">
        }
        @case ('date') {<input type="date" [id]="uid + key" [disabled]="readOnly" [ngModel]="text(key)" (ngModelChange)="setText(key, $event)">}
        @case ('month') {<input type="month" [id]="uid + key" [disabled]="readOnly" [ngModel]="text(key)" (ngModelChange)="setText(key, $event)">}
        @case ('datetime') {<input type="datetime-local" [id]="uid + key" [disabled]="readOnly" [ngModel]="text(key)" (ngModelChange)="setText(key, $event)">}
        @case ('time') {<input type="time" [id]="uid + key" [disabled]="readOnly" [ngModel]="text(key)" (ngModelChange)="setText(key, $event)">}
        @case ('list') {
          <div class="sf-chips">
            @for (item of list(key); track $index) {
              <span class="sf-chip">{{ item }}@if (!readOnly) {<button type="button" (click)="removeItem(key, $index)" [attr.aria-label]="'sf.remove' | t:{item: item}">×</button>}</span>
            }
            @if (!readOnly) {
              <input [id]="uid + key" [placeholder]="'Ajouter puis Entrée'|t" (keydown.enter)="addItem(key, $event)" (blur)="addItem(key, $event)">
            }
          </div>
        }
        @case ('map') {
          <div class="sf-map">
            @for (entry of entries(key); track entry[0]) {
              <div class="sf-row"><input [value]="entry[0]" disabled><input [disabled]="readOnly" [ngModel]="entry[1]"
                   (ngModelChange)="setEntry(key, entry[0], $event)"><button type="button" [disabled]="readOnly" (click)="removeEntry(key, entry[0])" [attr.aria-label]="'Supprimer'|t">×</button></div>
            }
            @if (!readOnly) {
              <div class="sf-row sf-new"><input #k [placeholder]="'Nom'|t"><input #v [placeholder]="'Valeur'|t"
                   (keydown.enter)="addEntry(key, k, v)"><button type="button" (click)="addEntry(key, k, v)" [attr.aria-label]="'Ajouter'|t">+</button></div>
            }
          </div>
        }
        @case ('object') {
          <div class="sf-nested">
            <hulotask-schema-form [schema]="prop" [value]="objectValue(key)" [readOnly]="readOnly" [expressions]="expressions"
                            [suggestions]="suggestions" [workflowIds]="workflowIds" [workflowNames]="workflowNames" (valueChange)="setObject(key, $event)"/>
          </div>
        }
        @case ('json') {
          <textarea [id]="uid + key" class="sf-code" rows="3" spellcheck="false" [disabled]="readOnly" [value]="json(key)"
                    (change)="setJson(key, $any($event.target).value)"></textarea>
          @if (errors[key]) {<small class="sf-error">{{ errors[key] }}</small>}
        }
        @default {
          <input [id]="uid + key" [disabled]="readOnly" [ngModel]="text(key)" (ngModelChange)="setText(key, $event)"
                 [placeholder]="prop.default !== undefined ? '' + prop.default : ''" spellcheck="false">
        }
      }
    }
    @if (prop.description) {<small class="sf-help">{{ prop.description | t }}</small>}
  </div>
} @empty {
  <p class="sf-empty">{{'Aucun paramètre.'|t}}</p>
}
<datalist [id]="uid + 'suggestions'">@for (s of suggestions; track s) {<option [value]="s"></option>}</datalist>
`
})
export class SchemaForm {
  @Input() schema: JsonSchema = {type: 'object', properties: {}};
  @Input() value: Record<string, unknown> = {};
  @Input() readOnly = false;
  /** Allow ${...} expressions in place of typed values (job parameters): calculations, conditions and functions such as today(). */
  @Input() expressions = false;
  @Input() suggestions: string[] = [];
  @Input() workflowIds: string[] = [];
  /** Names shown instead of the ids. */
  @Input() workflowNames: Record<string, string> = {};
  /** Restricts and orders the rendered properties. */
  @Input() only: string[] | null = null;
  @Output() valueChange = new EventEmitter<Record<string, unknown>>();

  readonly uid = 'sf' + (++counter) + '-';
  errors: Record<string, string> = {};
  private forcedExpressions = new Set<string>();

  keys(): string[] {
    const all = Object.keys(this.schema?.properties || {}).filter(k => this.visible(k, this.value || {}));
    return this.only ? this.only.filter(k => all.includes(k)) : all;
  }

  /** A condition on a field set to an expression is only known at run time: the field stays visible. */
  private visible(key: string, value: Record<string, unknown>): boolean {
    const properties = this.schema.properties!;
    return Object.entries(properties[key]?.['x-visible-when'] || {}).every(([name, expected]) => {
      const actual = value[name] ?? properties[name]?.default ?? (properties[name]?.type === 'boolean' ? false : undefined);
      return actual === expected || (typeof actual === 'string' && actual.includes('${'));
    });
  }

  /** The server returns stored passwords encrypted. */
  saved(key: string) { return this.text(key).startsWith('enc:v1:'); }

  isRequired(key: string) { return (this.schema.required || []).includes(key); }

  kindOf(prop: JsonSchema): Kind {
    if (prop.enum) return 'enum';
    if (prop['x-widget'] === 'code') return 'code';
    if (prop['x-widget'] === 'expression') return 'expression';
    if (prop['x-widget'] === 'password') return 'password';
    if (prop['x-widget'] === 'workflow') return 'workflow';
    switch (prop.type) {
      case 'integer': case 'number': return 'number';
      case 'boolean': return 'boolean';
      case 'array': return !prop.items || ['string', 'integer', 'number'].includes(prop.items.type || '') && !prop.items.properties ? 'list' : 'json';
      case 'object':
        if (prop.properties && Object.keys(prop.properties).length) return 'object';
        if (prop.additionalProperties && typeof prop.additionalProperties === 'object' && prop.additionalProperties.type === 'string') return 'map';
        return 'json';
      case 'string':
        return prop.format === 'date' ? 'date' : prop.format === 'month' ? 'month' : prop.format === 'date-time' ? 'datetime'
          : prop.format === 'time' ? 'time' : 'text';
      default: return 'text';
    }
  }

  isExpression(key: string) {
    const v = this.value?.[key];
    return this.forcedExpressions.has(key) || (typeof v === 'string' && v.includes('${'));
  }

  toggleExpression(key: string) {
    if (this.isExpression(key)) {
      this.forcedExpressions.delete(key);
      if (typeof this.value[key] === 'string' && (this.value[key] as string).includes('${')) this.set(key, undefined);
    } else {
      this.forcedExpressions.add(key);
    }
  }

  text(key: string): string {
    const v = this.value?.[key];
    return v === undefined || v === null ? '' : typeof v === 'object' ? JSON.stringify(v) : String(v);
  }

  set(key: string, v: unknown) {
    const next = {...(this.value || {})};
    if (v === undefined || v === '' || v === null || (Array.isArray(v) && !v.length) || (typeof v === 'object' && !Array.isArray(v) && !Object.keys(v as object).length)) delete next[key];
    else next[key] = v;
    // Emptying a hidden field can hide others.
    for (let hidden: string[]; (hidden = Object.keys(next).filter(name => this.schema.properties?.[name] && !this.visible(name, next))).length;) hidden.forEach(name => delete next[name]);
    this.value = next;
    this.valueChange.emit(next);
  }

  setText(key: string, v: string) { this.set(key, v); }

  setNumber(key: string, v: string) {
    const trimmed = (v ?? '').trim();
    this.set(key, trimmed === '' ? undefined : /^-?\d+(\.\d+)?$/.test(trimmed) ? Number(trimmed) : trimmed);
  }

  list(key: string): string[] {
    const v = this.value?.[key];
    return Array.isArray(v) ? v.map(String) : typeof v === 'string' && v ? [v] : [];
  }

  addItem(key: string, event: Event) {
    const input = event.target as HTMLInputElement;
    const items = input.value.split(',').map(s => s.trim()).filter(Boolean);
    if (!items.length) return;
    event.preventDefault();
    this.set(key, [...this.list(key), ...items]);
    input.value = '';
  }

  removeItem(key: string, index: number) { this.set(key, this.list(key).filter((_, i) => i !== index)); }

  entries(key: string): [string, string][] {
    const v = this.value?.[key];
    return v && typeof v === 'object' && !Array.isArray(v) ? Object.entries(v as Record<string, unknown>).map(([k, x]) => [k, String(x)]) : [];
  }

  setEntry(key: string, name: string, v: string) { this.set(key, {...Object.fromEntries(this.entries(key)), [name]: v}); }
  removeEntry(key: string, name: string) { const map = Object.fromEntries(this.entries(key)); delete map[name]; this.set(key, map); }

  addEntry(key: string, name: HTMLInputElement, v: HTMLInputElement) {
    if (!name.value.trim()) return;
    this.set(key, {...Object.fromEntries(this.entries(key)), [name.value.trim()]: v.value});
    name.value = '';
    v.value = '';
  }

  objectValue(key: string): Record<string, unknown> {
    const v = this.value?.[key];
    return v && typeof v === 'object' && !Array.isArray(v) ? v as Record<string, unknown> : {};
  }

  setObject(key: string, v: Record<string, unknown>) { this.set(key, v); }

  json(key: string) { const v = this.value?.[key]; return v === undefined ? '' : JSON.stringify(v, null, 2); }

  setJson(key: string, text: string) {
    if (!text.trim()) { delete this.errors[key]; this.set(key, undefined); return; }
    try { this.set(key, JSON.parse(text)); delete this.errors[key]; }
    catch { this.errors[key] = 'JSON invalide'; }
  }
}
