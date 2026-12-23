import {TrashIcon} from './trash-icon.component';
import {Component, OnDestroy, OnInit, computed, effect, signal} from '@angular/core';
import {CommonModule} from '@angular/common';
import {FormsModule} from '@angular/forms';
import {parseDocument, stringify} from 'yaml';
import {ScheduleManagement, Schedule} from './schedules.component';
import {ExecutionTimeline} from './timeline.component';
import {YamlEditor} from './editor.component';
import {FlowDesigner} from './designer.component';
import {AgentsView} from './agents.component';
import {ROLES, UserManagement, User, UserRequest, Role} from './user-management.component';
import {PluginOverview, AgentGroup, RefInfo, idOf, ordered, slug, uniqueId, TaskStatusInfo, TaskTypes, progressOf} from './model';
import {PluginsView} from './plugins.component';
import {AgentTokensView} from './agent-tokens.component';
import {LANGS, Lang, TranslatePipe, dateFormat, lang, setLang, setTheme, theme, tr} from './i18n';

interface Workflow { id: string; namespace?: string; name: string | null; description: string; yaml: string; enabled: boolean; nextFire: string | null; layout: string | null; }
interface Execution {
  id: string; workflowId: string; namespace?: string; status: string; triggerType: string; createdAt: string; startedAt: string | null; finishedAt: string | null;
  error: string | null; parentExecutionId?: string | null; definition?: string;
}
interface TaskRun {
  id: string; taskId: string; type: string | null; job: string | null; workerGroup: string | null; status: string; attempt: number;
  exitCode: number | null; logs: string; output: string; error: string | null; startedAt: string | null; finishedAt: string | null;
  childExecutionId: string | null;
}
interface Definition { id: string; name?: string; tasks: { id: string; name?: string; type: string; dependsOn: unknown[] | null }[]; }
interface StreamEvent { kind: string; workflowId: string | null; executionId: string | null; taskRunId: string | null; taskId: string | null; status: string | null; attempt: number | null; chunk: string | null; }
interface Namespace { id: string; description: string | null; createdAt: string; }
export const DEFAULT_NS = 'default';
/** Namespace of a stored key: "finance.month-end" → "finance"; unprefixed keys belong to the default namespace. */
export function nsOf(key: string): string { const i = key.indexOf('.'); return i < 0 ? DEFAULT_NS : key.slice(0, i); }
export function localId(key: string): string { const i = key.indexOf('.'); return i < 0 ? key : key.slice(i + 1); }
export function keyOf(ns: string, id: string): string { return !ns || ns === DEFAULT_NS ? id : ns + '.' + id; }
/** How a definition of namespace `from` refers to the resource stored under `key`. */
export function refFrom(key: string, from: string): string { const ns = nsOf(key); return ns === (from || DEFAULT_NS) ? localId(key) : ns + '.' + localId(key); }
class ApiError extends Error { constructor(message: string, readonly status: number, readonly payload: Record<string, string> | null) { super(message); } }

/** Tasks of a new workflow in the default namespace. */
/** Views a console address can name (#/view, #/workflow/<key>/<tab>, with ?run=<execution id>). */
const ROUTE_VIEWS = ['home', 'workflows', 'workflow', 'executions', 'schedules', 'agents', 'namespaces', 'plugins', 'users', 'help'];
const ADMIN_VIEWS = ['namespaces', 'plugins', 'users'];
/** Address kept across the single sign-on round trip, which comes back to the post-login path without it. */
const ROUTE_KEY = 'hulotask.route';
interface Route { view: string; flow?: string; tab?: string; run?: string; }
function parseRoute(hash: string): Route | null {
  const [path, query = ''] = hash.replace(/^#\/?/, '').split('?');
  const [view, flow, tab] = path.split('/').map(part => { try { return decodeURIComponent(part); } catch { return part; } });
  if (!ROUTE_VIEWS.includes(view)) return null;
  return {view, flow: flow || undefined, tab: tab || undefined, run: new URLSearchParams(query).get('run') || undefined};
}

const EXAMPLE = `tasks:
  - id: prepare
    name: Prepare
    type: shell
    command: echo Hello
  - id: inspect
    name: Inspect
    type: shell
    command: echo Inspection complete
    dependsOn: [prepare]
  - id: report
    name: Report
    type: shell
    command: echo Report ready
    dependsOn: [prepare]
  - id: complete
    name: Complete
    type: shell
    command: echo Pipeline complete
    dependsOn: [inspect, report]
`;

@Component({
  selector: 'hulotask-app',
  standalone: true,
  imports: [TrashIcon, CommonModule, FormsModule, TranslatePipe, YamlEditor, FlowDesigner, AgentsView, AgentTokensView, PluginsView, UserManagement, ScheduleManagement, ExecutionTimeline],
  templateUrl: './app.html'
})
export class App implements OnInit, OnDestroy {
  // ------------------------------------------------------------------ state
  view = signal('home');
  wfTab = signal<'design' | 'runs' | 'schedules' | 'settings'>('design');
  readonly wfTabs = ['design', 'runs', 'schedules', 'settings'] as const;
  wfFilter = signal('all');
  readonly wfFilters = ['all', 'failed', 'running', 'scheduled', 'paused'];
  execFilter = signal('all');
  readonly execFilters = ['all', 'ACTIVE', 'FAILED', 'SUCCESS'];
  nsMenu = signal(false);
  userMenu = signal(false);
  nsQuery = '';
  readonly langs = LANGS;
  readonly lang = lang;
  readonly theme = theme;
  workflows = signal<Workflow[]>([]);
  executions = signal<Execution[]>([]);
  users = signal<User[]>([]);
  me = signal<User | null>(null);
  schedules = signal<Schedule[]>([]);
  taskTypes = signal<TaskTypes | null>(null);
  agents = signal<AgentGroup[]>([]);
  plugins = signal<PluginOverview | null>(null);
  previewDates = signal<string[]>([]);
  timelineRuns = signal<Execution[]>([]);
  timelineLoading = signal(false);
  selected = signal<Execution | null>(null);
  taskRuns = signal<TaskRun[]>([]);
  focusedTask = signal<string | null>(null);
  detailTab = signal<'graph' | 'tasks'>('graph');
  definition = signal<Definition | null>(null);
  validation = signal<{ taskId?: string | null; message: string } | null>(null);
  validState = signal<'idle' | 'checking' | 'valid' | 'invalid'>('idle');
  connected = signal(false);
  live = signal(false);
  busy = signal(false);
  error = signal('');
  message = signal('');
  launchId = signal('');
  launchRows = signal<{ key: string; value: string }[]>([]);
  backfillId = signal('');
  namespaces = signal<Namespace[]>([]);
  /** Selected namespace; '' shows every namespace the user can see. */
  namespace = signal<string>(localStorage.getItem('hulotask.namespace') ?? DEFAULT_NS);
  nsDraft = {id: '', description: ''};

  timelineFrom = ''; timelineTo = ''; timeRange = '24h';
  backfillFrom = ''; backfillTo = '';
  key = ''; username = ''; password = ''; loginVisible = signal(false); query = '';
  /** Single sign-on offered by the server (OpenID Connect). */
  sso = signal<{sso: boolean; ssoLabel: string}>({sso: false, ssoLabel: 'SSO'});
  yaml = ''; layout: string | null = null; editorTab = 'designer';
  launchMode: 'form' | 'json' = 'form'; inputText = '{}';

  statusMap = computed<Record<string, TaskStatusInfo>>(() => Object.fromEntries(
    this.taskRuns().map(t => [t.taskId, {status: t.status, attempt: t.attempt, progress: t.status === 'RUNNING' || t.status === 'SUCCESS' ? progressOf(t.logs) : null}])));
  /** Key of the saved workflow being edited; null while it is new and its id still follows its name. */
  editingFlow = signal<string | null>(null);
  /** Names of the workflows by key; the id completes a name used several times. */
  private flowNames = computed(() => {
    const count = new Map<string, number>();
    for (const w of this.workflows()) if (w.name) count.set(w.name, (count.get(w.name) || 0) + 1);
    return new Map(this.workflows().filter(w => w.name).map(w => [w.id, count.get(w.name!)! > 1 ? w.name + ' (' + this.display(w.id) + ')' : w.name!]));
  });
  /** Names of the tasks of the inspected execution, as they were when it started. */
  private runTaskNames = computed(() => {
    try { return new Map<string, string>((parseDocument(this.selected()?.definition || '').toJS()?.tasks || []).map((t: {id: string; name?: string}) => [t.id, t.name || t.id])); }
    catch { return new Map<string, string>(); }
  });
  private inNs = (ns: string | undefined) => !this.namespace() || (ns || DEFAULT_NS) === this.namespace();
  nsWorkflows = computed(() => this.workflows().filter(w => this.inNs(w.namespace)));
  nsExecutions = computed(() => this.executions().filter(e => this.inNs(e.namespace)));
  nsTimelineRuns = computed(() => this.timelineRuns().filter(e => this.inNs(e.namespace)));
  /** Timeline rows labelled with local ids when a namespace is selected. */
  timelineView = computed(() => this.nsTimelineRuns().map(r => ({...r, workflowId: this.flowName(r.workflowId)})));
  /** Schedules page: the shared catalogue for super administrators, else the schedules of the visible workflows. */
  shownSchedules = computed(() => {
    if (this.platformAdmin()) return this.schedules();
    const used = new Set(this.workflows().flatMap(w => this.flowScheduleIds(w)));
    return this.schedules().filter(s => used.has(s.id));
  });
  jobNames = computed(() => (this.taskTypes()?.types || []).filter(t => t.category === 'job').map(t => t.job!));
  pluginTypes = computed(() => (this.taskTypes()?.types || []).filter(t => t.category === 'plugin').map(t => t.type));
  /** Applications with the jobs usable in the selected namespace: its own and the shared ones. */
  nsAgents = computed(() => { const ns = this.namespace(); return !ns ? this.agents() : this.agents().map(g => ({...g, jobs: g.jobs.filter(j => j.namespace === ns || j.namespace === DEFAULT_NS)})); });

  private timelineRevision = 0;
  private detailRevision = 0;
  private timer?: ReturnType<typeof setInterval>;
  private stream?: EventSource;
  private detailStream?: EventSource;
  private streamLost = false;
  private refreshError = '';
  private pending = new Set<string>();
  private pendingTimer?: ReturnType<typeof setTimeout>;
  private validateTimer?: ReturnType<typeof setTimeout>;
  private validateRevision = 0;
  private polling = false;
  /** Address read at start-up, applied once signed in (the data it names is loaded then). */
  private pendingRoute = signal<Route | null>(null);

  /** Mirrors the current page in the address, so that a refresh (or a sign-in) comes back to it. */
  private routeSync = effect(() => {
    const view = this.view(), flow = this.editingFlow(), tab = this.wfTab(), run = this.selected()?.id;
    if (this.pendingRoute()) return;
    let path = view === 'workflow' ? (flow ? 'workflow/' + encodeURIComponent(flow) + (tab !== 'design' ? '/' + tab : '') : 'workflows') : view;
    if (path === 'home' && !run) path = '';
    const hash = path || run ? '#/' + path + (run ? '?run=' + encodeURIComponent(run) : '') : '';
    if (hash !== location.hash) history.replaceState(history.state, '', location.pathname + location.search + hash);
  });

  // ------------------------------------------------------------------ life cycle

  ngOnInit() {
    // A failed single sign-on comes back as ?sso_error=…: show it on the sign-in form and clean the address.
    const ssoError = new URLSearchParams(location.search).get('sso_error');
    if (ssoError) {
      history.replaceState(null, '', location.pathname + location.hash);
      this.error.set(tr('user.ssoFailed', {reason: ssoError}));
      this.loginVisible.set(true);
    }
    const stored = sessionStorage.getItem(ROUTE_KEY);
    sessionStorage.removeItem(ROUTE_KEY);
    const route = parseRoute(location.hash) ?? (stored ? parseRoute(stored) : null);
    this.pendingRoute.set(route);
    if (route) this.view.set(route.view === 'workflow' ? 'workflows' : route.view);
    void this.loadAuthConfig();
    void this.restore();
    // Live updates come from Server-Sent Events; this slow poll is only a safety net (or the API-key mode).
    let ticks = 0;
    this.timer = setInterval(() => {
      if (!this.connected()) return;
      ticks++;
      if (!this.live() || ticks % 10 === 0) void this.refresh();
    }, 3000);
  }

  ngOnDestroy() {
    clearInterval(this.timer);
    this.stream?.close();
    this.detailStream?.close();
  }

  async restore() {
    try {
      this.me.set(await this.api<User>('/auth/me'));
      this.connected.set(true);
      await this.refresh(true);
      this.openStream();
      await this.applyRoute();
    } catch { /* not signed in */ }
  }

  title() {
    return ({overview: 'Workspace overview', workflows: 'Workflows', executions: 'Executions', editor: 'Flow editor',
      users: 'User management', schedules: 'Planifications', agents: 'Applications & agents', plugins: 'Plugins & reference', namespaces: 'Namespaces'} as Record<string, string>)[this.view()];
  }

  subtitle() {
    return ({overview: 'See what is running and what needs attention.', workflows: 'Build workflows from tasks and dependencies.',
      executions: 'Inspect every step, its outputs and captured logs.', editor: 'Concevez votre workflow à la souris, ou en YAML.',
      tasks: 'Define a task once, then reuse it across workflows.', users: 'Manage accounts and resource permissions.',
      agents: 'Applications connectées et jobs qu’elles publient.', plugins: 'Building blocks and API operations.',
      namespaces: 'Cloisonnez workflows, tâches, planifications et exécutions par équipe ou par environnement.'} as Record<string, string>)[this.view()];
  }

  // ------------------------------------------------------------------ API & live events

  async api<T>(path: string, method = 'GET', body?: unknown): Promise<T> {
    const form = body instanceof FormData; // the browser sets the multipart content type
    const headers: Record<string, string> = {...(form ? {} : {'Content-Type': 'application/json'}), 'X-Requested-With': 'hulotask-console'};
    if (this.key) headers['X-API-Key'] = this.key;
    const response = await fetch('api' + path, {method, headers, credentials: 'same-origin', ...(body === undefined ? {} : {body: form ? body : JSON.stringify(body)})});
    const payload = response.status === 204 ? null : await response.json().catch(() => null);
    if (!response.ok) throw new ApiError(payload?.message || 'Request failed (' + response.status + ')', response.status, payload);
    return payload as T;
  }

  /** Server-Sent Events (session cookie). Not available with an API key: the console then polls. */
  private openStream() {
    this.stream?.close();
    if (this.key || typeof EventSource === 'undefined') { this.live.set(false); return; }
    const stream = new EventSource('api/stream');
    stream.onopen = () => {
      this.live.set(true);
      if (this.streamLost) { this.streamLost = false; void this.refresh(); } // events sent meanwhile are lost
    };
    stream.onerror = () => { this.live.set(false); this.streamLost = true; };
    for (const kind of ['execution', 'task', 'workflow', 'catalog', 'namespace']) {
      stream.addEventListener(kind, event => this.onEvent(JSON.parse((event as MessageEvent).data)));
    }
    this.stream = stream;
  }

  /** The browser gives up on a stream answered by an HTTP error (502 while the server restarts): open it again. */
  private reopenStreams() {
    const run = this.selected();
    if (run && this.detailStream?.readyState === EventSource.CLOSED) this.openDetailStream(run.id);
    if (this.stream?.readyState === EventSource.CLOSED) this.openStream();
  }

  private onEvent(event: StreamEvent) {
    const run = this.selected();
    if (run && event.executionId === run.id && event.kind === 'task' && event.taskRunId) {
      this.taskRuns.update(list => list.map(t => t.id === event.taskRunId ? {...t, status: event.status!, attempt: event.attempt ?? t.attempt} : t));
    }
    this.pending.add(event.kind);
    if (run && event.executionId === run.id) this.pending.add('detail');
    clearTimeout(this.pendingTimer);
    this.pendingTimer = setTimeout(() => void this.flushEvents(), 250);
  }

  private async flushEvents() {
    const kinds = new Set(this.pending);
    this.pending.clear();
    try {
      const jobs: Promise<unknown>[] = [];
      if (kinds.has('execution') || kinds.has('task')) jobs.push(this.api<Execution[]>('/executions').then(r => this.executions.set(r)));
      if (kinds.has('execution') && (this.view() === 'workflows' || this.view() === 'executions')) jobs.push(this.loadTimeline());
      if (kinds.has('workflow')) jobs.push(this.api<Workflow[]>('/workflows').then(r => this.workflows.set(r)));
      if (kinds.has('catalog')) { jobs.push(this.loadTaskTypes()); if (this.view() === 'agents') jobs.push(this.loadAgents()); }
      if (kinds.has('detail')) jobs.push(this.refreshDetail());
      if (kinds.has('namespace')) jobs.push(this.loadNamespaces());
      await Promise.all(jobs);
    } catch { /* the safety-net poll will catch up */ }
  }

  private openDetailStream(id: string) {
    this.detailStream?.close();
    this.detailStream = undefined;
    if (this.key || typeof EventSource === 'undefined') return;
    const stream = new EventSource('api/stream?execution=' + encodeURIComponent(id));
    stream.addEventListener('log', event => {
      const data: StreamEvent = JSON.parse((event as MessageEvent).data);
      this.taskRuns.update(list => list.map(t => t.id === data.taskRunId ? {...t, logs: t.logs + (data.chunk || '')} : t));
    });
    this.detailStream = stream;
  }

  async loadTaskTypes() { this.taskTypes.set(await this.api<TaskTypes>('/task-types')); }
  async loadNamespaces() {
    const list = await this.api<Namespace[]>('/namespaces');
    this.namespaces.set(list);
    if (this.namespace() && !list.some(n => n.id === this.namespace())) this.setNamespace(list.some(n => n.id === DEFAULT_NS) ? DEFAULT_NS : list[0]?.id ?? '');
  }
  setNamespace(ns: string) { this.namespace.set(ns); localStorage.setItem('hulotask.namespace', ns); }
  /** Namespace in which new resources are created: the selected one, or default when all are shown. */
  namespaceIds() { return this.namespaces().map(n => n.id); }
  targetNs() { return this.namespace() || DEFAULT_NS; }
  /** A resource key as shown to the user: local id when a namespace is selected, full key otherwise. */
  display(key: string) { return this.namespace() ? localId(key) : key; }
  flowName(key: string) { return this.flowNames().get(key) || this.display(key); }
  taskName(id: string) { return this.runTaskNames().get(id) || id; }
  pluginLabel(type: string) { return this.taskTypes()?.types.find(t => t.type === type)?.label || type; }
  jobLabel(key: string) { const label = this.taskTypes()?.types.find(t => t.job === key)?.label; return label && label !== key ? label + ' (' + key + ')' : key; }
  async createNamespace() {
    await this.action(async () => {
      const created = await this.api<Namespace>('/namespaces', 'POST', this.nsDraft);
      this.nsDraft = {id: '', description: ''};
      await this.loadNamespaces();
      this.setNamespace(created.id);
      this.message.set(tr('msg.nsCreated', {ns: created.id}));
    });
  }
  async saveNamespaceDescription(ns: Namespace, description: string) {
    await this.action(async () => { await this.api('/namespaces/' + encodeURIComponent(ns.id), 'PUT', {id: ns.id, description}); await this.loadNamespaces(); this.message.set(tr('msg.nsUpdated')); });
  }
  async deleteNamespace(ns: Namespace) {
    if (!confirm(tr('common.deleteConfirm', {id: ns.id}))) return;
    await this.action(async () => { await this.api('/namespaces/' + encodeURIComponent(ns.id), 'DELETE'); await this.loadNamespaces(); this.message.set(tr('msg.nsDeleted')); });
  }
  /** API access handed to self-loading views (agent tokens). */
  readonly apiCall = <T>(path: string, method?: string, body?: unknown) => this.api<T>(path, method, body);
  async loadAgents() { this.agents.set(await this.api<AgentGroup[]>('/agents')); }

  async refresh(throwError = false) {
    if (this.polling) return;
    this.polling = true;
    try {
      const [me, flows, runs, schedules, types] = await Promise.all([
        this.api<User>('/auth/me'), this.api<Workflow[]>('/workflows'), this.api<Execution[]>('/executions'),
        this.api<Schedule[]>('/schedules'), this.api<TaskTypes>('/task-types'), this.loadNamespaces()]);
      this.me.set(me); this.workflows.set(flows); this.executions.set(runs); this.schedules.set(schedules); this.taskTypes.set(types);
      if (this.view() === 'workflows' || this.view() === 'executions' || !this.timelineFrom) await this.loadTimeline();
      if (this.view() === 'agents') await this.loadAgents();
      if (this.selected()) await this.refreshDetail();
      if (this.refreshError && this.error() === this.refreshError) this.error.set('');
      this.refreshError = '';
      this.reopenStreams();
    } catch (e) {
      // Only an ended session stops the updates: after any other failure (server restart, network) the poll tries again.
      if (e instanceof ApiError && e.status === 401) this.connected.set(false);
      if (throwError) throw e;
      this.refreshError = e instanceof Error ? e.message : String(e);
      this.error.set(this.refreshError);
    } finally {
      this.polling = false;
    }
  }

  async action(fn: () => Promise<void>) {
    if (this.busy()) return;
    this.busy.set(true); this.error.set(''); this.message.set('');
    try { await fn(); } catch (e) { this.error.set(e instanceof Error ? e.message : String(e)); } finally { this.busy.set(false); }
  }

  // ------------------------------------------------------------------ session

  async loadAuthConfig() {
    try { this.sso.set(await this.api<{sso: boolean; ssoLabel: string}>('/auth/config')); } catch { /* older server: password only */ }
  }

  /** Leaves the console for the identity provider, which sends the browser back signed in. */
  ssoLogin() { this.busy.set(true); if (location.hash) sessionStorage.setItem(ROUTE_KEY, location.hash); location.href = 'api/auth/sso/login'; }

  /** Opens the page named by the address the console was loaded with, once its data can be read. */
  private async applyRoute() {
    const route = this.pendingRoute();
    if (!route) return;
    try {
      const view = ADMIN_VIEWS.includes(route.view) && !this.platformAdmin() ? 'home' : route.view;
      const flow = view === 'workflow' ? this.workflows().find(w => w.id === route.flow) : undefined;
      if (flow) {
        this.edit(flow);
        if ((this.wfTabs as readonly string[]).includes(route.tab || '')) this.wfTab.set(route.tab as typeof this.wfTabs[number]);
      } else this.view.set(view === 'workflow' ? 'workflows' : view);
      if (this.view() === 'executions' || this.view() === 'workflows') await this.loadTimeline();
      if (this.view() === 'agents') await this.loadAgents();
      if (this.view() === 'plugins') this.plugins.set(await this.api<PluginOverview>('/installed-plugins'));
      if (this.view() === 'users') this.users.set(await this.api<User[]>('/users'));
      if (route.run) await this.inspect(await this.api<Execution>('/executions/' + encodeURIComponent(route.run)));
    } catch (e) {
      this.error.set(e instanceof Error ? e.message : String(e));
    } finally {
      this.pendingRoute.set(null); // the address follows the page again from here
    }
  }

  async login() {
    await this.action(async () => {
      this.key = '';
      this.me.set(await this.api<User>('/auth/login', 'POST', {username: this.username, password: this.password}));
      this.password = ''; this.loginVisible.set(false); this.connected.set(true);
      await this.refresh(true);
      this.openStream();
      await this.applyRoute();
    });
  }

  async connect() {
    await this.action(async () => {
      this.me.set(await this.api<User>('/auth/me'));
      this.connected.set(true);
      await this.refresh(true);
      this.openStream();
      await this.applyRoute();
    });
  }

  async logout() { await this.action(async () => { await this.api('/auth/logout', 'POST'); this.clearSession(); }); }

  clearSession() {
    this.stream?.close(); this.detailStream?.close(); this.live.set(false);
    this.key = ''; this.me.set(null); this.connected.set(false); this.workflows.set([]); this.executions.set([]);
    this.users.set([]); this.selected.set(null); this.timelineRevision++; this.timelineRuns.set([]); this.timelineFrom = ''; this.timelineTo = '';
    this.schedules.set([]); this.previewDates.set([]); this.taskTypes.set(null); this.plugins.set(null); this.agents.set([]); this.namespaces.set([]); this.view.set('home');
  }

  // ------------------------------------------------------------------ navigation

  async openAgents() { this.view.set('agents'); await this.action(() => this.loadAgents()); }
  manages = (ns: string) => this.canManageNs(ns);
  async deleteJob(job: AgentGroup['jobs'][number]) {
    if (!confirm(tr('agents.deleteConfirm', {id: job.name}))) return;
    await this.action(async () => { await this.api('/jobs/' + encodeURIComponent(job.name), 'DELETE'); await Promise.all([this.loadAgents(), this.loadTaskTypes()]); this.message.set(tr('agents.deleted', {id: job.name})); });
  }
  async openPlugins() { this.view.set('plugins'); await this.action(async () => { this.plugins.set(await this.api<PluginOverview>('/installed-plugins')); }); }
  async reloadPlugins() {
    await this.action(async () => { this.plugins.set(await this.api<PluginOverview>('/installed-plugins/reload', 'POST')); await this.loadTaskTypes(); this.message.set(tr('plugins.reloaded')); });
  }
  async removePlugin(file: string) {
    await this.action(async () => { this.plugins.set(await this.api<PluginOverview>('/installed-plugins/' + encodeURIComponent(file), 'DELETE')); await this.loadTaskTypes(); this.message.set(tr('plugins.removed', {file})); });
  }
  async installPlugin(file: File) {
    await this.action(async () => {
      const body = new FormData();
      body.append('file', file);
      this.plugins.set(await this.api<PluginOverview>('/installed-plugins', 'POST', body));
      await this.loadTaskTypes();
      this.message.set(tr('plugins.added', {file: file.name}));
    });
  }
  async openUsers() { this.view.set('users'); await this.action(async () => { this.users.set(await this.api<User[]>('/users')); }); }

  // ------------------------------------------------------------------ timeline & schedules

  async loadTimeline() {
    const revision = ++this.timelineRevision;
    this.timelineLoading.set(true);
    const end = new Date(), start = new Date(end);
    if (this.timeRange === '1m') {
      const day = start.getDate(); start.setDate(1); start.setMonth(start.getMonth() - 1);
      start.setDate(Math.min(day, new Date(start.getFullYear(), start.getMonth() + 1, 0).getDate()));
    } else start.setTime(end.getTime() - ({'1h': 1, '6h': 6, '12h': 12, '24h': 24, '1d': 24, '7d': 168}[this.timeRange] || 24) * 3600000);
    const from = start.toISOString(), to = end.toISOString();
    try {
      const runs: Execution[] = [];
      for (let page = 0; ; page++) {
        const result = await this.api<{ items: Execution[]; hasNext: boolean }>('/executions/timeline?from=' + encodeURIComponent(from) + '&to=' + encodeURIComponent(to) + '&page=' + page);
        if (revision !== this.timelineRevision) return;
        runs.push(...result.items);
        if (!result.hasNext) break;
      }
      this.timelineFrom = from; this.timelineTo = to; this.timelineRuns.set(runs);
    } finally {
      if (revision === this.timelineRevision) this.timelineLoading.set(false);
    }
  }

  async changeRange(range: string) { this.timeRange = range; await this.action(() => this.loadTimeline()); }
  inspectTimeline(id: string) { const run = this.timelineRuns().find(r => r.id === id); if (run) void this.inspect(run); }
  async saveSchedule(schedule: Schedule) { await this.action(async () => { await this.api('/schedules', 'POST', schedule); await this.refresh(true); this.message.set(tr('msg.scheduleSaved')); }); }
  async removeSchedule(id: string) { if (!confirm(tr('common.deleteConfirm', {id: id}))) return; await this.action(async () => { await this.api('/schedules/' + encodeURIComponent(id), 'DELETE'); await this.refresh(true); this.message.set(tr('msg.scheduleDeleted')); }); }
  async previewSchedule(schedule: Schedule) {
    await this.action(async () => {
      const dates = await this.api<string[]>('/schedules/preview', 'POST', schedule);
      this.previewDates.set(dates);
      if (!dates.length) this.message.set(tr('msg.noOccurrence'));
    });
  }
  flowScheduleIds(flow: Workflow): string[] { try { return parseDocument(flow.yaml).toJS()?.scheduleIds || []; } catch { return []; } }
  selectedSchedules(): string[] { try { return parseDocument(this.yaml).toJS()?.scheduleIds || []; } catch { return []; } }
  /** Schedules of the edited workflow; those who can edit it choose among all of them. */
  flowSchedules() { const ids = this.selectedSchedules(); return this.currentEditable() ? this.schedules() : this.schedules().filter(s => ids.includes(s.id)); }
  assignSchedule(id: string, checked: boolean) {
    const doc = parseDocument(this.yaml);
    if (doc.errors.length) { this.error.set(tr('msg.fixYamlFirst')); return; }
    const root = doc.toJS();
    const ids = new Set<string>(root.scheduleIds || []);
    checked ? ids.add(id) : ids.delete(id);
    root.scheduleIds = [...ids];
    if (!root.scheduleIds.length) delete root.scheduleIds;
    this.updateYaml(stringify(root, {lineWidth: 0}));
  }

  // ------------------------------------------------------------------ permissions

  platformAdmin() { return this.me()?.role === 'SUPER_ADMIN'; }
  role(id: string, execution = false): Role {
    const user = this.me();
    if (!user) return 'NONE';
    if (user.role === 'SUPER_ADMIN') return 'SUPER_ADMIN';
    const scoped = id !== '*' && !id.endsWith('.*') ? user.grants[nsOf(id) + '.*'] : undefined;
    const grant = user.grants[id] || scoped || user.grants['*'];
    return grant ? (execution ? grant.executionRole : grant.workflowRole) : 'NONE';
  }
  can(id: string, execution = false, required: Role = 'READER') {
    return ROLES.indexOf(this.role(id, execution)) >= ROLES.indexOf(required);
  }
  canCreate() { return this.can(this.targetNs() + '.*', false, 'ADMIN'); }
  /** Administrators of a namespace (its jobs). */
  canManageNs(ns: string) { return this.can((ns || DEFAULT_NS) + '.*', false, 'ADMIN'); }

  // ------------------------------------------------------------------ editor

  currentFlowId() { try { return idOf(parseDocument(this.yaml).toJS()); } catch { return ''; } }
  currentFlowName(): string { try { return parseDocument(this.yaml).toJS()?.name || this.currentFlowId(); } catch { return ''; } }
  currentFlowNs(): string { try { return parseDocument(this.yaml).toJS()?.namespace || DEFAULT_NS; } catch { return DEFAULT_NS; } }
  /** Writers edit saved workflows; creating one takes an administrator of its namespace. */
  currentEditable() { const saved = this.editingFlow(); return saved ? this.can(saved, false, 'WRITER') : this.can(this.currentKey(), false, 'ADMIN'); }
  /** Resources as a definition of namespace `ns` refers to them (local ids inside it, "ns.id" elsewhere). */
  private refs(list: { id: string; name: string | null; description: string | null }[], ns: string): RefInfo[] {
    return list.map(i => ({ref: refFrom(i.id, ns), name: i.name || '', description: i.description || ''}));
  }
  /** Execution snapshots refer to workflows by key. */
  runWorkflowItems(): RefInfo[] { return this.workflows().map(w => ({ref: w.id, name: w.name || '', description: w.description || ''})); }
  workflowItems() { return this.refs(this.workflows(), this.currentFlowNs()); }
  /** Stored workflow keys (grants). */
  workflowKeys() { return this.workflows().map(w => w.id); }

  newFlow() {
    const ns = this.targetNs();
    const name = tr('wf.new'), id = uniqueId(name, new Set(this.refs(this.workflows(), ns).map(w => w.ref)));
    this.editingFlow.set(null);
    this.yaml = 'id: ' + id + '\nname: ' + name + '\n' + (ns === DEFAULT_NS ? EXAMPLE
      : 'namespace: ' + ns + '\ntasks:\n  - id: hello\n    name: Hello\n    type: shell\n    command: echo Hello\n');
    this.layout = null; this.editorTab = 'designer'; this.definition.set(null); this.view.set('workflow'); this.wfTab.set('design'); this.message.set('');
    this.scheduleValidation();
  }

  edit(flow: Workflow) {
    this.editingFlow.set(flow.id); this.yaml = flow.yaml; this.layout = flow.layout; this.definition.set(null); this.editorTab = 'designer'; this.view.set('workflow'); this.wfTab.set('design');
    this.scheduleValidation();
  }

  updateYaml(value: string) { this.yaml = value; this.definition.set(null); this.message.set(''); this.scheduleValidation(); }

  /** Validates on the server as you edit (debounced), so the designer can flag the offending node. */
  private scheduleValidation() {
    clearTimeout(this.validateTimer);
    this.validState.set('checking');
    const revision = ++this.validateRevision;
    this.validateTimer = setTimeout(async () => {
      try {
        await this.api('/workflows/validate', 'POST', {yaml: this.yaml});
        if (revision !== this.validateRevision) return;
        this.validation.set(null); this.validState.set('valid');
      } catch (e) {
        if (revision !== this.validateRevision) return;
        this.validation.set({message: e instanceof Error ? e.message : String(e), taskId: e instanceof ApiError ? e.payload?.['taskId'] : null});
        this.validState.set('invalid');
      }
    }, 450);
  }

  async validate() {
    await this.action(async () => {
      this.definition.set(await this.api<Definition>('/workflows/validate', 'POST', {yaml: this.yaml}));
      this.message.set(tr('msg.workflowValid'));
    });
  }

  async save() {
    await this.action(async () => {
      const key = this.currentKey();
      if (key !== this.editingFlow() && this.workflows().some(w => w.id === key)) throw new Error(tr('msg.idTaken', {id: key}));
      const saved = await this.api<Workflow>('/workflows', 'POST', {yaml: this.yaml, layout: this.layout});
      this.editingFlow.set(saved.id); this.yaml = saved.yaml;
      await this.refresh(true);
      this.message.set(tr('msg.workflowSaved'));
    });
  }

  // ------------------------------------------------------------------ redesign helpers

  df(kind: 'short' | 'day' | 'time' | 'full') { return dateFormat(kind); }
  setLang(value: Lang) { setLang(value); }
  cycleTheme() { setTheme(({light: 'dark', dark: 'system', system: 'light'} as const)[this.theme()]); }

  go(view: string) {
    this.view.set(view); this.nsMenu.set(false); this.userMenu.set(false);
    if (view === 'executions' || view === 'workflows') void this.action(() => this.loadTimeline());
  }
  pickNamespace(ns: string) { this.setNamespace(ns); this.nsMenu.set(false); this.nsQuery = ''; }
  filteredNamespaces() { const q = this.nsQuery.toLowerCase(); return this.namespaces().filter(n => n.id.includes(q) || (n.description || '').toLowerCase().includes(q)); }
  currentNamespace() { return this.namespaces().find(n => n.id === this.namespace()) || null; }
  nsCount(ns: string) { return this.workflows().filter(w => (w.namespace || DEFAULT_NS) === ns).length; }
  /** A stable color per namespace, so the switcher, breadcrumbs and lists agree. */
  nsColor(ns: string) {
    if (!ns) return 'var(--muted)';
    const palette = ['#2F4BD8', '#C4570A', '#6B4FD8', '#0E8A6A', '#B4237A', '#2B7BB9', '#8A6D00', '#5B6678'];
    let hash = 0; for (const c of ns) hash = (hash * 31 + c.charCodeAt(0)) >>> 0;
    return ns === DEFAULT_NS ? '#5B6678' : palette[hash % (palette.length - 1)];
  }
  initials() { return (this.me()?.displayName || '?').split(/\s+/).map(p => p[0]).join('').slice(0, 2).toUpperCase(); }
  firstName() { return (this.me()?.displayName || '').split(/\s+/)[0]; }

  activeRuns = computed(() => this.nsExecutions().filter(e => e.status === 'RUNNING' || e.status === 'QUEUED'));
  activeCount() { return this.activeRuns().length; }
  recentFailures = computed(() => { const since = Date.now() - 86400000; return this.nsExecutions().filter(e => (e.status === 'FAILED' || e.status === 'INTERRUPTED') && new Date(e.createdAt).getTime() >= since); });
  attentionCount() { return this.recentFailures().length; }
  upcoming = computed(() => this.nsWorkflows().filter(w => w.enabled && w.nextFire).sort((a, b) => a.nextFire!.localeCompare(b.nextFire!)));

  /** Workflows of the table: latest runs (oldest first), a summary state and the active filter. */
  private rows = computed(() => {
    const byFlow = new Map<string, Execution[]>();
    for (const run of this.executions()) { const list = byFlow.get(run.workflowId) || []; list.push(run); byFlow.set(run.workflowId, list); }
    const q = this.query.toLowerCase();
    return this.nsWorkflows().filter(w => !q || w.id.toLowerCase().includes(q) || (w.name || '').toLowerCase().includes(q) || (w.description || '').toLowerCase().includes(q)).map(flow => {
      const runs = (byFlow.get(flow.id) || []).slice(0, 10);
      const last = runs[0];
      const scheduled = !!flow.nextFire || this.flowScheduleIds(flow).length > 0;
      const state = scheduled && !flow.enabled ? 'paused' : !last ? 'never' : last.status === 'RUNNING' || last.status === 'QUEUED' ? 'running'
        : last.status === 'FAILED' || last.status === 'INTERRUPTED' ? 'failed' : last.status === 'CANCELLED' ? 'cancelled' : 'ok';
      const history = [...runs].reverse();
      return {flow, history, empty: Array(10 - history.length).fill(0), failed: runs.filter(r => r.status === 'FAILED').length, state, scheduled};
    });
  });
  private matchesFilter(row: {state: string; scheduled: boolean}, f: string) {
    return f === 'all' || (f === 'scheduled' ? row.scheduled && row.state !== 'paused' : row.state === f);
  }
  workflowRows() { const f = this.wfFilter(); return this.rows().filter(r => this.matchesFilter(r, f)); }
  wfFilterCount(f: string) { return this.rows().filter(r => this.matchesFilter(r, f)).length; }
  scheduleText(flow: Workflow) {
    const ids = this.flowScheduleIds(flow);
    if (ids.length) return ids.map(id => this.schedules().find(s => s.id === id)?.name || id).join(' · ');
    if (flow.nextFire) { try { return 'Cron ' + (parseDocument(flow.yaml).toJS()?.cron || ''); } catch { return 'Cron'; } }
    return tr('wf.onDemand');
  }

  currentKey() { return keyOf(this.currentFlowNs(), this.currentFlowId()); }
  currentFlow() { const key = this.currentKey(); return this.workflows().find(w => w.id === key) || null; }
  flowRuns() { const key = this.currentKey(); return this.executions().filter(e => e.workflowId === key); }
  lastRun() { return this.flowRuns()[0] || null; }
  rightsText() { const key = this.currentKey(); return tr('wf.rights', {wf: tr('role.' + this.role(key)), exec: tr('role.' + this.role(key, true))}); }
  async deleteFlow() {
    const flow = this.currentFlow();
    if (!flow || !confirm(tr('wf.deleteConfirm', {id: this.flowName(flow.id)}))) return;
    await this.action(async () => { await this.api('/workflows/' + encodeURIComponent(flow.id), 'DELETE'); await this.refresh(true); this.go('workflows'); this.message.set(tr('msg.workflowDeleted')); });
  }

  // ------------------------------------------------------------------ executions

  count(status: string) { return this.nsExecutions().filter(e => e.status === status).length; }
  successRate() { const total = this.count('SUCCESS') + this.count('FAILED'); return total ? Math.round(this.count('SUCCESS') / total * 100) + '%' : '—'; }
  filteredExecutions() {
    const f = this.execFilter(), q = this.query.toLowerCase();
    return (this.view() === 'executions' ? this.nsTimelineRuns() : this.nsExecutions())
      .filter(e => e.workflowId.toLowerCase().includes(q) || this.flowName(e.workflowId).toLowerCase().includes(q))
      .filter(e => f === 'all' || (f === 'ACTIVE' ? e.status === 'RUNNING' || e.status === 'QUEUED' : f === 'FAILED' ? e.status === 'FAILED' || e.status === 'INTERRUPTED' : e.status === f));
  }
  duration(start: string | null, end: string | null) {
    if (!start) return '—';
    const seconds = Math.max(0, Math.round(((end ? new Date(end).getTime() : Date.now()) - new Date(start).getTime()) / 1000));
    return seconds < 60 ? seconds + 's' : Math.floor(seconds / 60) + 'm ' + (seconds % 60) + 's';
  }

  openLaunch(flow: Workflow) {
    let inputs: Record<string, string> = {};
    try { inputs = parseDocument(flow.yaml).toJS()?.inputs || {}; } catch { /* keep empty */ }
    this.launchRows.set(Object.entries(inputs).map(([key, value]) => ({key, value: String(value)})));
    this.inputText = JSON.stringify(inputs, null, 2);
    this.launchMode = 'form';
    this.launchId.set(flow.id);
  }
  addLaunchRow() { this.launchRows.update(rows => [...rows, {key: '', value: ''}]); }
  removeLaunchRow(index: number) { this.launchRows.update(rows => rows.filter((_, i) => i !== index)); }

  async launch() {
    await this.action(async () => {
      let inputs: Record<string, string>;
      if (this.launchMode === 'json') {
        const parsed: unknown = JSON.parse(this.inputText);
        if (!parsed || Array.isArray(parsed) || typeof parsed !== 'object' || Object.values(parsed).some(v => typeof v !== 'string'))
          throw new Error(tr('msg.inputsJson'));
        inputs = parsed as Record<string, string>;
      } else {
        inputs = Object.fromEntries(this.launchRows().filter(r => r.key.trim()).map(r => [r.key.trim(), r.value]));
      }
      const run = await this.api<Execution>('/workflows/' + encodeURIComponent(this.launchId()) + '/executions', 'POST', inputs);
      this.launchId.set('');
      await this.inspect(run);
      await this.refresh(true);
    });
  }

  async inspect(run: Execution) {
    this.detailRevision++;
    this.selected.set(run);
    this.taskRuns.set([]);
    this.focusedTask.set(null);
    this.detailTab.set('graph');
    this.openDetailStream(run.id);
    try { await this.refreshDetail(); } catch (e) { this.error.set(String(e)); }
  }

  closeExecution() { this.detailRevision++; this.selected.set(null); this.detailStream?.close(); this.detailStream = undefined; }

  async refreshDetail() {
    const run = this.selected(), revision = this.detailRevision;
    if (!run) return;
    const [fresh, tasks] = await Promise.all([this.api<Execution>('/executions/' + run.id), this.api<TaskRun[]>('/executions/' + run.id + '/tasks')]);
    if (revision === this.detailRevision && this.selected()?.id === run.id) { this.selected.set(fresh); this.taskRuns.set(tasks); }
  }

  runLayout(run: Execution) { return this.workflows().find(w => w.id === run.workflowId)?.layout ?? null; }
  focusTask(id: string) {
    this.focusedTask.set(id);
    setTimeout(() => document.getElementById('task-focus')?.scrollIntoView({block: 'nearest'}), 50);
  }
  focused() { return this.taskRuns().find(t => t.taskId === this.focusedTask()) || null; }
  progress(task: TaskRun) { return progressOf(task.logs); }

  async openChild(task: TaskRun) {
    if (!task.childExecutionId) return;
    await this.inspect(await this.api<Execution>('/executions/' + task.childExecutionId));
  }

  async replay(run: Execution) { await this.action(async () => { await this.inspect(await this.api<Execution>('/executions/' + run.id + '/replay', 'POST')); await this.refresh(true); }); }
  async cancel(run: Execution) { await this.action(async () => { await this.api('/executions/' + run.id + '/cancel', 'POST'); await this.refreshDetail(); }); }
  async toggle(flow: Workflow) { await this.action(async () => { await this.api('/workflows/' + flow.id, 'PATCH', {enabled: !flow.enabled}); await this.refresh(true); }); }

  async backfill() {
    await this.action(async () => {
      if (!this.backfillFrom || !this.backfillTo) throw new Error(tr('msg.backfillBounds'));
      const runs = await this.api<Execution[]>('/workflows/' + this.backfillId() + '/backfill', 'POST',
        {from: new Date(this.backfillFrom + 'Z').toISOString(), to: new Date(this.backfillTo + 'Z').toISOString()});
      this.backfillId.set('');
      this.message.set(tr('msg.backfillQueued', {count: runs.length}));
      await this.refresh(true);
    });
  }

  async saveUser(event: { request: UserRequest; editing: boolean }) {
    await this.action(async () => {
      await this.api('/users' + (event.editing ? '/' + encodeURIComponent(event.request.username) : ''), event.editing ? 'PUT' : 'POST', event.request);
      if (event.request.username === this.me()?.username && !this.key) { this.clearSession(); this.loginVisible.set(true); this.message.set(tr('msg.accountUpdated')); return; }
      this.users.set(await this.api<User[]>('/users'));
      this.message.set(tr('msg.userSaved'));
    });
  }
}
