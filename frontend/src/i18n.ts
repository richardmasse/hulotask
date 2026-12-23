import {Pipe, PipeTransform, signal} from '@angular/core';
import {EN} from './i18n.en';
import {FR} from './i18n.fr';

/**
 * Console translations. A key is either a dotted id (`nav.home`) or, in older components, the French
 * source text itself; FR holds the French of dotted ids, EN the English of every key. A missing
 * translation shows the key, so French source text stays readable. `{name}` placeholders are
 * replaced by params.
 */
export type Lang = 'fr' | 'en';
export const LANGS: {id: Lang; label: string}[] = [{id: 'fr', label: 'Français'}, {id: 'en', label: 'English'}];

function initialLang(): Lang {
  const saved = typeof localStorage === 'undefined' ? null : localStorage.getItem('hulotask.lang');
  if (saved === 'fr' || saved === 'en') return saved;
  return typeof navigator !== 'undefined' && navigator.language?.toLowerCase().startsWith('fr') ? 'fr' : 'en';
}

export const lang = signal<Lang>(initialLang());
document.documentElement.lang = lang();

export function setLang(value: Lang) {
  lang.set(value);
  localStorage.setItem('hulotask.lang', value);
  document.documentElement.lang = value;
}

/** Translates a key in the current language. Reads the language signal, so templates re-render on change. */
export function tr(key: string, params?: Record<string, unknown>): string {
  const table = lang() === 'fr' ? FR : EN;
  const dotted = /^[a-z]+(\.[A-Za-z0-9_]+)+$/.test(key);
  let text = table[key] ?? (dotted ? EN[key] : undefined) ?? (/^(status|trigger|role|schedule\.kind)\./.test(key) ? key.slice(key.lastIndexOf('.') + 1) : key);
  if (params) for (const [name, value] of Object.entries(params)) text = text.split('{' + name + '}').join(String(value ?? ''));
  return text;
}

/** Locale for Angular's date pipe. Both locales use the built-in 'en-US' data; formats are chosen per language. */
export function dateFormat(kind: 'short' | 'day' | 'time' | 'full'): string {
  const fr = lang() === 'fr';
  return ({short: fr ? 'dd/MM HH:mm' : 'MMM d, HH:mm', day: fr ? 'dd/MM/yyyy' : 'MMM d, yyyy', time: 'HH:mm:ss',
    full: fr ? 'dd/MM/yyyy HH:mm:ss' : 'MMM d, yyyy HH:mm:ss'})[kind];
}

@Pipe({name: 't', standalone: true, pure: false})
export class TranslatePipe implements PipeTransform {
  transform(key: string | null | undefined, params?: Record<string, unknown>): string { return key ? tr(key, params) : ''; }
}

// ------------------------------------------------------------------ theme

export type Theme = 'light' | 'dark' | 'system';
const media = typeof matchMedia === 'undefined' ? null : matchMedia('(prefers-color-scheme: dark)');
export const theme = signal<Theme>((localStorage.getItem('hulotask.theme') as Theme) || 'system');

function applyTheme() {
  const value = theme();
  const dark = value === 'dark' || (value === 'system' && !!media?.matches);
  document.documentElement.dataset['theme'] = dark ? 'dark' : 'light';
  document.documentElement.style.colorScheme = dark ? 'dark' : 'light';
}
applyTheme();
media?.addEventListener('change', applyTheme);

export function setTheme(value: Theme) { theme.set(value); localStorage.setItem('hulotask.theme', value); applyTheme(); }
export function isDark() { theme(); return document.documentElement.dataset['theme'] === 'dark'; }
