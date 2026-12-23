import {TrashIcon} from './trash-icon.component';
import {Component, Input, OnInit, signal} from '@angular/core';
import {DatePipe} from '@angular/common';
import {FormsModule} from '@angular/forms';
import {TranslatePipe, dateFormat, tr} from './i18n';

export interface AgentToken {
  id: string; name: string; prefix: string | null; enabled: boolean;
  createdAt: string; createdBy: string | null; lastUsedAt: string | null;
}
type Api = <T>(path: string, method?: string, body?: unknown) => Promise<T>;

/**
 * Agent tokens, for super admins. The server keeps only a hash: the secret is shown once,
 * right after creation, and cannot be displayed again.
 */
@Component({
  selector: 'hulotask-agent-tokens',
  standalone: true,
  imports: [TrashIcon, DatePipe, FormsModule, TranslatePipe],
  template: `
<section class="panel agent-tokens">
  <div class="panel-header"><div><h2>{{ 'tokens.title' | t }}</h2><p>{{ 'tokens.subtitle' | t }}</p></div></div>
  @if (secret()) {
    <div class="notice token-secret" role="status">
      <div>
        <b>{{ (secretRenewed ? 'tokens.renewedFor' : 'tokens.createdFor') | t:{name: secretName} }}</b>
        <p>{{ 'tokens.copyNow' | t }}</p>
        <code>{{ secret() }}</code>
      </div>
      <button class="secondary small" (click)="copy()">{{ (copied ? 'tokens.copied' : 'tokens.copy') | t }}</button>
      <button class="ghost small" (click)="secret.set('')">{{ 'tokens.done' | t }}</button>
    </div>
  }
  @if (error()) { <div class="notice error"><span>{{ error() }}</span><button (click)="error.set('')" [attr.aria-label]="'common.dismiss' | t">×</button></div> }
  <div class="table-scroll"><table class="data">
    <thead><tr><th>{{ 'common.name' | t }}</th><th>{{ 'tokens.created' | t }}</th><th>{{ 'tokens.lastUsed' | t }}</th><th>{{ 'um.col.status' | t }}</th><th><span class="sr-only">{{ 'common.actions' | t }}</span></th></tr></thead>
    <tbody>
      @for (token of tokens(); track token.id) {
        <tr>
          <td><strong>{{ token.name }}</strong><small><code>{{ token.prefix ? token.prefix + '…' : ('tokens.imported' | t) }}</code></small></td>
          <td class="muted">{{ token.createdAt | date:df('short') }}@if (token.createdBy) {<small>{{ token.createdBy }}</small>}</td>
          <td class="muted">{{ token.lastUsedAt ? (token.lastUsedAt | date:df('short')) : ('tokens.never' | t) }}</td>
          <td><span class="pill" [attr.data-state]="token.enabled ? 'ok' : 'never'">{{ (token.enabled ? 'tokens.active' : 'tokens.disabled') | t }}</span></td>
          <td class="row-actions">
            <button class="ghost small" [disabled]="busy()" (click)="confirming = ''; renewing = token.id">↻ {{ 'tokens.renew' | t }}</button>
            <button class="ghost small" [disabled]="busy()" (click)="toggle(token)">{{ (token.enabled ? 'tokens.disable' : 'tokens.enable') | t }}</button>
            <button class="icon-button trash" [disabled]="busy()" (click)="renewing = ''; confirming = token.id" [attr.aria-label]="'tokens.revoke' | t" [title]="'tokens.revoke' | t"><hulotask-trash/></button>
          </td>
        </tr>
        @if (renewing === token.id) {
          <tr><td colspan="5"><div class="notice"><span>{{ 'tokens.renewConfirm' | t:{name: token.name} }}</span>
            <button class="primary small" [disabled]="busy()" (click)="renew(token)">{{ 'tokens.renew' | t }}</button>
            <button class="ghost small" (click)="renewing = ''">{{ 'tokens.cancel' | t }}</button></div></td></tr>
        }
        @if (confirming === token.id) {
          <tr><td colspan="5"><div class="notice error"><span>{{ 'tokens.confirm' | t:{name: token.name} }}</span>
            <button class="danger small" [disabled]="busy()" (click)="remove(token)">{{ 'tokens.revoke' | t }}</button>
            <button class="ghost small" (click)="confirming = ''">{{ 'tokens.keep' | t }}</button></div></td></tr>
        }
      } @empty {
        <tr><td colspan="5" class="empty"><strong>{{ 'tokens.none' | t }}</strong></td></tr>
      }
    </tbody>
  </table></div>
  <form class="namespace-form" (ngSubmit)="create()">
    <label>{{ 'tokens.name' | t }}<input name="tokenName" [(ngModel)]="name" required maxlength="120" [placeholder]="'tokens.namePlaceholder' | t"></label>
    <button class="primary" type="submit" [disabled]="busy() || !name.trim()">+ {{ 'tokens.create' | t }}</button>
  </form>
  <p class="muted namespace-help">{{ 'tokens.help' | t }}</p>
</section>
`
})
export class AgentTokensView implements OnInit {
  @Input({required: true}) api!: Api;
  tokens = signal<AgentToken[]>([]);
  busy = signal(false);
  error = signal('');
  secret = signal('');
  secretName = '';
  name = '';
  confirming = '';
  renewing = '';
  secretRenewed = false;
  copied = false;

  df(kind: 'short' | 'day' | 'time' | 'full') { return dateFormat(kind); }

  ngOnInit() { void this.run(() => this.load()); }

  private async load() { this.tokens.set(await this.api<AgentToken[]>('/agent-tokens')); }

  private async run(fn: () => Promise<void>) {
    this.busy.set(true);
    this.error.set('');
    try { await fn(); } catch (e) { this.error.set(e instanceof Error ? e.message : String(e)); } finally { this.busy.set(false); }
  }

  create() {
    const name = this.name.trim();
    if (!name) return;
    void this.run(async () => {
      const created = await this.api<{token: AgentToken; secret: string}>('/agent-tokens', 'POST', {name});
      this.show(created, false);
      this.name = '';
      await this.load();
    });
  }

  renew(token: AgentToken) {
    this.renewing = '';
    void this.run(async () => {
      this.show(await this.api<{token: AgentToken; secret: string}>('/agent-tokens/' + encodeURIComponent(token.id) + '/renew', 'POST'), true);
      await this.load();
    });
  }

  private show(created: {token: AgentToken; secret: string}, renewed: boolean) {
    this.secretName = created.token.name;
    this.secretRenewed = renewed;
    this.secret.set(created.secret);
    this.copied = false;
  }

  toggle(token: AgentToken) {
    void this.run(async () => { await this.api('/agent-tokens/' + encodeURIComponent(token.id), 'PUT', {enabled: !token.enabled}); await this.load(); });
  }

  remove(token: AgentToken) {
    this.confirming = '';
    void this.run(async () => { await this.api('/agent-tokens/' + encodeURIComponent(token.id), 'DELETE'); await this.load(); });
  }

  async copy() {
    try { await navigator.clipboard.writeText(this.secret()); this.copied = true; }
    catch { this.error.set(tr('tokens.copyFailed')); }
  }
}
