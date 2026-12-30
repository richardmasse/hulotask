import {TrashIcon} from './trash-icon.component';
import {Component, EventEmitter, Input, Output} from '@angular/core';
import {DatePipe} from '@angular/common';
import {AgentGroup} from './model';
import {TranslatePipe} from './i18n';

/** Worker groups, their connected instances and published jobs, plus the 3-step SDK guide. */
@Component({
  selector: 'hulotask-agents',
  standalone: true,
  imports: [TrashIcon, DatePipe, TranslatePipe],
  template: `
<section class="ag-grid">
  @for (group of groups; track group.name) {
    <article class="ag-card" [class.offline]="!group.online">
      <header>
        <span class="ag-icon">{{ group.name === 'default' ? '›_' : '⚙' }}</span>
        <div>
          <h3>{{ group.name === 'default' ? ('agents.builtin' | t) : group.name }}</h3>
          <small>{{ group.name === 'default' ? ('agents.builtinHint' | t) : ('agents.group' | t:{count: group.instances.length}) }}</small>
        </div>
        <span class="ag-state" [class.on]="group.online">{{ (group.online ? 'agents.online' : 'agents.offline') | t }}</span>
      </header>
      @if (group.instances.length) {
        <ul class="ag-instances">
          @for (instance of group.instances; track instance.id) {
            <li><i class="dz-dot" [class.on]="instance.online"></i>
              <span><b>{{ instance.host || instance.id }}</b> <small>{{ instance.appName }}{{ instance.version ? ' · v' + instance.version : '' }}</small></span>
              <small>{{ 'agents.slots' | t:{count: instance.capacity} }} · {{ 'agents.seen' | t }} {{ instance.lastSeen | date:'HH:mm:ss' }}</small></li>
          }
        </ul>
      }
      @if (group.jobs.length) {
        <h4>{{ 'agents.jobs' | t }}</h4>
        <ul class="ag-jobs">
          @for (job of group.jobs; track job.name) {
            <li><span class="ag-job-name"><code>{{ job.name }}</code><b>{{ job.label || job.name }}</b></span>
              <span class="pill plain">{{ job.namespace === 'default' ? ('agents.shared' | t) : job.namespace }}</span><span>{{ job.description || '—' }}</span>
              <small>{{ job.timeoutSeconds ? '⏱ ' + job.timeoutSeconds + 's' : '' }}{{ job.retries ? ' · ↻ ' + job.retries : '' }}{{ job.concurrency ? ' · max ' + job.concurrency : '' }}</small>
              @if (!job.published) {
                <span class="ag-stale" [title]="(group.online ? 'agents.staleHint' : 'agents.offlineHint') | t">{{ (group.online ? 'agents.stale' : 'agents.offline') | t }}</span>
                @if (canManage(job.namespace)) { <button class="icon-button trash" (click)="remove.emit(job)" [attr.aria-label]="'agents.delete'|t" [title]="'agents.delete'|t"><hulotask-trash/></button> }
              }</li>
          }
        </ul>
      }
    </article>
  } @empty {
    <article class="ag-card"><p>{{ 'agents.none' | t }}</p></article>
  }
</section>

<section class="panel ag-guide">
  <h2>{{ 'agents.guideTitle' | t }}</h2>
  <p>{{ 'agents.guideText' | t }}</p>
  <div class="ag-steps">
    <div><span>1</span><h4>{{ 'agents.step1' | t }}</h4>
<pre>&lt;dependency&gt;
  &lt;groupId&gt;io.github.richardmasse&lt;/groupId&gt;
  &lt;artifactId&gt;hulotask-job-spring-boot-starter&lt;/artifactId&gt;
  &lt;version&gt;0.3.0&lt;/version&gt;
&lt;/dependency&gt;</pre></div>
    <div><span>2</span><h4>{{ 'agents.step2' | t }}</h4>
<pre>hulotask:
  agent:
    url: https://hulotask.example.com
    token: \${{ '{' }}HULOTASK_AGENT_TOKEN{{ '}' }}
    max-concurrency: 4</pre></div>
    <div><span>3</span><h4>{{ 'agents.step3' | t }}</h4>
<pre>&#64;HulotaskJob(namespace = "finance", id = "close-month",
       name = "Clôture mensuelle",
       timeoutSeconds = 1800, retries = 2)
public Report close(&#64;HulotaskParam("month") YearMonth month,
                    JobContext ctx) {{ '{' }}
  ctx.log("Clôture de {{ '{}' }}", month);
  ctx.progress(50);
  ...
{{ '}' }}</pre></div>
  </div>
  <p class="dz-muted">{{ 'agents.idHelp' | t }}</p>
  <p class="dz-muted">{{ 'agents.outbound' | t }}</p>
</section>
`
})
export class AgentsView {
  @Input() groups: AgentGroup[] = [];
  @Input() canManage: (namespace: string) => boolean = () => false;
  @Output() remove = new EventEmitter<AgentGroup['jobs'][number]>();
}
