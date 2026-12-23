import {TrashIcon} from './trash-icon.component';
import {Component, EventEmitter, Input, Output} from '@angular/core';
import {PluginOverview} from './model';
import {TranslatePipe} from './i18n';

/** Installed plugins (jars adding task types), for super admins. */
@Component({
  selector: 'hulotask-plugins',
  standalone: true,
  imports: [TrashIcon, TranslatePipe],
  template: `
<section class="panel">
  <div class="panel-header">
    <h2>{{ 'plugins.installed' | t }}</h2>
    <div class="actions">
      <button class="secondary" [disabled]="busy" (click)="reload.emit()">↻ {{ 'plugins.reload' | t }}</button>
      @if (overview?.uploadEnabled) {
        <input #file type="file" accept=".jar" hidden (change)="choose(file)">
        <button class="primary" [disabled]="busy" (click)="file.click()">+ {{ 'plugins.install' | t }}</button>
      }
    </div>
  </div>
  <div class="table-scroll"><table class="data">
    <thead><tr><th>{{ 'plugins.col.file' | t }}</th><th>{{ 'plugins.col.types' | t }}</th><th>{{ 'plugins.col.version' | t }}</th><th>{{ 'um.col.status' | t }}</th><th><span class="sr-only">{{ 'common.actions' | t }}</span></th></tr></thead>
    <tbody>
      @for (plugin of overview?.plugins || []; track plugin.file) {
        <tr>
          <td><strong>{{ plugin.file }}</strong><small>{{ kilobytes(plugin.size) }} Ko</small></td>
          <td>@for (type of plugin.types; track type.type) {<div><small class="row-id">{{ type.type }}</small><b>{{ type.label }}</b><small>{{ type.description | t }}</small></div>} @empty {—}</td>
          <td class="muted">{{ plugin.version || '—' }}</td>
          <td>@if (plugin.error) {<span class="pill" data-state="failed">{{ 'plugins.error' | t }}</span><small class="danger-text">{{ plugin.error }}</small>} @else {<span class="pill" data-state="ok">{{ 'plugins.active' | t }}</span>}</td>
          <td class="row-actions">@if (overview?.uploadEnabled) {<button class="icon-button trash" [disabled]="busy" (click)="confirming = plugin.file" [attr.aria-label]="'common.delete'|t" [title]="'common.delete'|t"><hulotask-trash/></button>}</td>
        </tr>
        @if (confirming === plugin.file) {
          <tr><td colspan="5"><div class="notice error"><span>{{ 'plugins.confirm' | t:{file: plugin.file} }}</span>
            <button class="danger small" [disabled]="busy" (click)="remove.emit(plugin.file); confirming = ''">{{ 'common.delete' | t }}</button>
            <button class="ghost small" (click)="confirming = ''">{{ 'plugins.keep' | t }}</button></div></td></tr>
        }
      } @empty {
        <tr><td colspan="5" class="empty"><strong>{{ 'plugins.none' | t }}</strong></td></tr>
      }
    </tbody>
  </table></div>
</section>
<section class="panel padded">
  <h2>{{ 'plugins.howTitle' | t }}</h2>
  <p>{{ 'plugins.how' | t }}</p>
  <p><code>{{ overview?.directory }}</code></p>
  <p class="muted">{{ 'plugins.settings' | t }}</p>
  @if (overview && !overview.uploadEnabled) {<p class="muted">{{ 'plugins.uploadOff' | t }}</p>}
  <p class="muted">{{ 'plugins.trust' | t }}</p>
</section>
`
})
export class PluginsView {
  @Input() overview: PluginOverview | null = null;
  @Input() busy = false;
  @Output() reload = new EventEmitter<void>();
  @Output() install = new EventEmitter<File>();
  @Output() remove = new EventEmitter<string>();
  confirming = '';

  kilobytes(size: number) { return Math.max(1, Math.round(size / 1024)); }
  choose(input: HTMLInputElement) {
    const file = input.files?.[0];
    if (file) this.install.emit(file);
    input.value = '';
  }
}
