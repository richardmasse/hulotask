import {TrashIcon} from './trash-icon.component';
import {TranslatePipe, tr} from './i18n';
import {Component, ElementRef, EventEmitter, HostListener, Input, OnChanges, Output, SimpleChanges, ViewChild} from '@angular/core';
import {FormsModule} from '@angular/forms';
import {parseDocument, stringify} from 'yaml';
import {SchemaForm} from './schema-form.component';
import {
  autoLayout, COMMON_FIELDS, Dependency, DependencyMode, dependencies, FlowNode, hasCycle, JsonSchema, NODE_HEIGHT, NODE_WIDTH,
  idOf, ordered, parseLayout, Point, RefInfo, setDependencies, slug, uniqueName, setStartCondition, startCondition, TaskStatusInfo, TaskType, TaskTypes, uniqueId
} from './model';

interface PaletteItem { key: string; label: string; sub: string; icon: string; category: string; online?: boolean; create: () => Partial<FlowNode>; }
interface PaletteSection { title: string; items: PaletteItem[]; }
interface Edge { key: string; from: string; to: string; when: DependencyMode; path: string; mid: Point; }
type DragState =
  | { kind: 'nodes'; start: Point; origins: Map<string, Point>; moved: boolean; snapshot: string }
  | { kind: 'pan'; sx: number; sy: number; px: number; py: number; moved: boolean }
  | { kind: 'connect'; from: string; at: Point }
  | { kind: 'marquee'; a: Point; b: Point };

const ICONS: Record<string, string> = {shell: '›_', http: '⇄', subflow: '◇', job: '⚙', plugin: '⬡'};
const MODE_LABEL: Record<DependencyMode, string> = {success: 'si succès', failure: 'si échec', always: 'toujours'};
const GRID = 10;

/**
 * No-code workflow designer. The YAML stays the source of truth: every change produces new YAML
 * (valueChange) and node positions are emitted separately (layoutChange). In 'run' mode the same
 * canvas shows the live status of an execution.
 */
/** Examples offered by the ƒx fields; the full list of functions is in Expressions.java. */
const EXPRESSION_EXAMPLES = [
  "${format(today(), 'yyyy-MM-dd')}", "${format(now(), 'yyyyMMdd-HHmmss')}", "${format(plusDays(today(), -1), 'yyyyMMdd')}",
  "${format(plusMonths(today(), -1), 'yyyy-MM')}", "${plusYears(today(), 1)}", "${firstDayOfMonth(today())}", "${lastDayOfMonth(today())}",
  "${year(today())}", "${dayOfWeek(today())}", "${upper(item)}", "${padLeft(item, 3)}", "${quote(item)}",
];
const CONDITION_EXAMPLES = [
  "dayOfWeek(today()) == 'MONDAY'", "weekday(today()) <= 5", "day(today()) == 1", "today() == lastDayOfMonth(today())",
];

@Component({
  selector: 'hulotask-flow-designer',
  standalone: true,
  imports: [TrashIcon, FormsModule, SchemaForm, TranslatePipe],
  template: `
<div class="dz" [class.dz-run]="mode === 'run'">
  @if (mode === 'edit') {
    <aside class="dz-palette" [attr.aria-label]="'Palette de tâches'|t">
      <input class="dz-search" [placeholder]="'Rechercher une tâche…'|t" [(ngModel)]="paletteFilter" [attr.aria-label]="'Rechercher dans la palette'|t">
      @for (section of palette(); track section.title) {
        <h4>{{ section.title | t }}</h4>
        @for (item of section.items; track item.key) {
          <div class="dz-item" [attr.data-cat]="item.category" [draggable]="!readOnly" [class.disabled]="readOnly"
               (dragstart)="paletteDrag($event, item)" [title]="item.sub | t">
            <span class="dz-item-icon">{{ item.icon }}</span>
            <span class="dz-item-text"><strong>{{ item.label }}</strong><small>{{ item.sub | t }}</small></span>
            @if (item.online !== undefined) {<i class="dz-dot" [class.on]="item.online" [title]="(item.online ? 'Application connectée' : 'Application hors ligne') | t"></i>}
          </div>
        }
      } @empty { <p class="dz-muted">{{'Aucun résultat.'|t}}</p> }
      <p class="dz-hint">{{'Glissez une tâche sur le canevas. Tirez la sortie'|t}} <b>●</b> {{'d’une tâche vers une autre pour les relier.'|t}}</p>
    </aside>
  }

  <div class="dz-main">
    <div class="dz-toolbar">
      @if (mode === 'edit') {
        <button (click)="undo()" [disabled]="readOnly || !history.length" [title]="'Annuler (Ctrl+Z)'|t" [attr.aria-label]="'Annuler'|t">↶</button>
        <button (click)="redo()" [disabled]="readOnly || !future.length" [title]="'Rétablir (Ctrl+Y)'|t" [attr.aria-label]="'Rétablir'|t">↷</button>
        <span class="dz-sep"></span>
        <button (click)="arrange()" [disabled]="readOnly || !nodes.length" [title]="'Disposition automatique'|t">{{'⌗ Organiser'|t}}</button>
      }
      <span class="dz-sep"></span>
      <button (click)="zoomBy(1 / 1.2)" [attr.aria-label]="'Dézoomer'|t">−</button>
      <button class="dz-zoom" (click)="fit()" [title]="'Ajuster à l’écran'|t">{{ zoomPercent() }}%</button>
      <button (click)="zoomBy(1.2)" [attr.aria-label]="'Zoomer'|t">+</button>
      <span class="dz-spacer"></span>
      @if (mode === 'edit') {<span class="dz-muted">{{ 'dz.counts' | t:{tasks: nodes.length, links: edgeCount()} }}</span>}
    </div>
    @if (parseError) {<div class="dz-banner error">{{ parseError }}</div>}
    @else if (errors?.message) {<div class="dz-banner error">⚠ {{ errors?.taskId ? nameOf(errors!.taskId!) + ' : ' : '' }}{{ errors?.message }}</div>}
    @if (message) {<div class="dz-banner">{{ message }}<button (click)="message = ''" [attr.aria-label]="'Fermer'|t">×</button></div>}

    <div #viewport class="dz-viewport" tabindex="0" [attr.aria-label]="'Canevas du workflow'|t"
         (pointerdown)="backgroundDown($event)" (wheel)="wheel($event)" (dragover)="$event.preventDefault()" (drop)="drop($event)"
         (keydown)="key($event)">
      <div class="dz-world" [style.transform]="'translate(' + panX + 'px,' + panY + 'px) scale(' + zoom + ')'">
        <svg class="dz-edges" width="1" height="1">
          <defs>
            @for (m of modes; track m) {
              <marker [attr.id]="'arrow-' + m + uid" markerWidth="10" markerHeight="10" refX="8" refY="5" orient="auto">
                <path d="M0,0 L10,5 L0,10 z" [attr.class]="'dz-arrow ' + m"/>
              </marker>
            }
          </defs>
          @for (edge of edges(); track edge.key) {
            <g class="dz-edge" [attr.data-when]="edge.when" [class.selected]="selectedEdge === edge.key"
               [class.active]="mode === 'run' && statusOf(edge.from) === 'SUCCESS'">
              <path class="dz-edge-hit" [attr.d]="edge.path" (pointerdown)="edgeDown($event, edge)"/>
              <path class="dz-edge-line" [attr.d]="edge.path" [attr.marker-end]="'url(#arrow-' + edge.when + uid + ')'"/>
            </g>
          }
          @if (drag?.kind === 'connect') {<path class="dz-edge-draft" [attr.d]="draftPath()"/>}
        </svg>
        @for (edge of edges(); track edge.key) {
          @if (edge.when !== 'success') {
            <span class="dz-edge-label" [attr.data-when]="edge.when" [style.left.px]="edge.mid.x" [style.top.px]="edge.mid.y">{{ modeLabel[edge.when] | t }}</span>
          }
        }
        @for (node of nodes; track node.id) {
          @let p = position(node.id);
          @let status = statusOf(node.id);
          <div class="dn" [attr.data-node-id]="node.id" [attr.data-cat]="category(node)" [attr.data-status]="status"
               [class.selected]="selected.has(node.id)" [class.invalid]="errors?.taskId === node.id"
               [style.left.px]="p.x" [style.top.px]="p.y" (pointerdown)="nodeDown($event, node)">
            <div class="dn-head">
              <span class="dn-icon">{{ icon(node) }}</span>
              <div class="dn-title"><strong [title]="label(node) + ' (' + node.id + ')'">{{ label(node) }}</strong><small [title]="describe(node) | t">{{ describe(node) | t }}</small></div>
              @if (jobOnline(node) !== null) {<i class="dz-dot" [class.on]="jobOnline(node)" [title]="(jobOnline(node) ? 'Application connectée' : 'Application hors ligne') | t"></i>}
            </div>
            <div class="dn-foot">
              @if (mode === 'run' && status) {
                <span class="dn-status" [attr.data-status]="status">{{ ('status.' + status) | t }}</span>
                @if ((statuses[node.id]?.attempt || 0) > 1) {<span class="dn-chip">essai {{ statuses[node.id]?.attempt }}</span>}
              } @else {
                @for (chip of chips(node); track chip) {<span class="dn-chip">{{ chip | t }}</span>}
              }
            </div>
            @if (mode === 'run' && statuses[node.id]?.progress != null) {
              <div class="dn-progress"><i [style.width.%]="statuses[node.id]?.progress"></i></div>
            }
            @if (errors?.taskId === node.id) {<span class="dn-error" [title]="errors?.message || ''">!</span>}
            <span class="dn-port in" aria-hidden="true"></span>
            @if (mode === 'edit' && !readOnly) {
              <span class="dn-port out" [title]="'Tirer pour relier'|t" (pointerdown)="connectDown($event, node)"></span>
            } @else {<span class="dn-port out passive" aria-hidden="true"></span>}
          </div>
        }
        @if (drag?.kind === 'marquee') {<div class="dz-marquee" [style.left.px]="marquee().x" [style.top.px]="marquee().y"
             [style.width.px]="marquee().w" [style.height.px]="marquee().h"></div>}
      </div>
      @if (!nodes.length && !parseError) {
        <div class="dz-empty">
          <div>✦</div><strong>{{'Commencez votre workflow'|t}}</strong>
          <p>{{ (mode === 'edit' ? 'Glissez une tâche depuis la palette.' : 'Aucune tâche.') | t }}</p>
        </div>
      }
      @if (nodes.length) {
        <svg class="dz-minimap" [attr.viewBox]="minimap().viewBox" (pointerdown)="minimapDown($event)" [attr.aria-label]="'Mini-carte'|t">
          @for (node of nodes; track node.id) {
            <rect [attr.x]="position(node.id).x" [attr.y]="position(node.id).y" [attr.width]="nodeWidth" [attr.height]="nodeHeight" rx="14"
                  [attr.data-cat]="category(node)" [attr.data-status]="statusOf(node.id)"/>
          }
          <rect class="dz-minimap-view" [attr.x]="minimap().view.x" [attr.y]="minimap().view.y" [attr.width]="minimap().view.w" [attr.height]="minimap().view.h"/>
        </svg>
      }
    </div>
  </div>

  @if (mode === 'edit') {
    <aside class="dz-panel" [attr.aria-label]="'Propriétés'|t">
      @if (selectedEdge && edgeInfo(); as edge) {
        <h3>{{'Lien'|t}}</h3>
        <p class="dz-muted"><b>{{ nameOf(edge.from) }}</b> → <b>{{ nameOf(edge.to) }}</b></p>
        <label>{{'dz.trigger'|t:{task: nameOf(edge.to)} }}
          <select [disabled]="readOnly" [ngModel]="edge.when" (ngModelChange)="setEdgeMode(edge, $event)">
            <option value="success">{{'dz.ifSuccess'|t:{task: nameOf(edge.from)} }}</option>
            <option value="failure">{{'dz.ifFailure'|t:{task: nameOf(edge.from)} }}</option>
            <option value="always">{{'dans tous les cas'|t}}</option>
          </select>
        </label>
        <button class="icon-button trash" [disabled]="readOnly" (click)="deleteEdge(edge)" [attr.aria-label]="'Supprimer le lien'|t" [title]="'Supprimer le lien'|t"><hulotask-trash/></button>
      } @else if (selected.size > 1) {
        <h3>{{'dz.selected'|t:{count: selected.size} }}</h3>
        <div class="dz-actions">
          <button (click)="duplicate()" [disabled]="readOnly">{{'Dupliquer'|t}}</button>
          <button (click)="align('x')" [disabled]="readOnly">{{'Aligner verticalement'|t}}</button>
          <button (click)="align('y')" [disabled]="readOnly">{{'Aligner horizontalement'|t}}</button>
          <button class="icon-button trash" (click)="deleteSelection()" [disabled]="readOnly" [attr.aria-label]="'Supprimer'|t" [title]="'Supprimer'|t"><hulotask-trash/></button>
        </div>
      } @else {
       @if (single(); as node) {
        <div class="dz-panel-head" [attr.data-cat]="category(node)">
          <span class="dn-icon">{{ icon(node) }}</span>
          <div><h3>{{ label(node) }}</h3><small>{{ subtitle(node) }}</small></div>
        </div>
        <label>{{'common.id'|t}}<input class="id-field" readonly [value]="node.id" [title]="'common.idHint'|t"></label>
        <label>{{'common.name'|t}}<input #nodeName class="dz-name" [disabled]="readOnly" [value]="label(node)" maxlength="120" (change)="rename(node, nodeName.value); nodeName.value = label(node)"></label>
        <label>{{'common.description'|t}}<input #nodeText [disabled]="readOnly" [value]="node.description || ''" maxlength="500" [placeholder]="baseDescription(node) | t" (change)="setDescription(node, nodeText.value)"></label>
        @if (typeOf(node); as type) {
         @if (type.category === 'job') {
           <div class="dz-note">{{ type.description ? (type.description | t) : ('dz.publishedBy' | t:{app: type.appName || type.group}) }}
             <span class="dz-tags"><i class="dz-dot" [class.on]="type.online"></i> {{ type.group }} · {{ (type.online ? 'agents.online' : 'agents.offline') | t }}</span></div>
         }
         @if (type.category === 'plugin' && type.description) {<div class="dz-note">{{ type.description | t }}</div>}
         @if (type.category === 'job' || type.category === 'plugin') {
           <h4>{{'Paramètres'|t}}</h4>
           <hulotask-schema-form [schema]="type.schema" [value]="params(node)" [readOnly]="readOnly" [expressions]="true"
                           [suggestions]="suggestions()" (valueChange)="setParams(node, $event)"/>
         } @else {
           <h4>{{ type.label }}</h4>
           <hulotask-schema-form [schema]="type.schema" [value]="fields(node, type.schema)" [readOnly]="readOnly"
                           [workflowIds]="otherWorkflows()" [workflowNames]="workflowNames()" (valueChange)="setFields(node, type.schema, $event)"/>
         }
        } @else {
         <div class="dz-note">{{'dz.unknownType'|t}} {{ node.type }}</div>
        }
        <details class="dz-section" [open]="hasCommon(node)">
          <summary>{{'Exécution'|t}}</summary>
          <hulotask-schema-form [schema]="commonSchema()" [value]="fields(node, commonSchema())" [readOnly]="readOnly"
                          [suggestions]="conditionSuggestions()" (valueChange)="setFields(node, commonSchema(), $event)"/>
        </details>
        <h4>{{'Dépend de'|t}}</h4>
        @if (deps(node).length > 1) {
          <label>{{'dz.start'|t}}
            <select class="dz-start" [disabled]="readOnly" [ngModel]="startOf(node)" (ngModelChange)="setStart(node, $event)">
              @for (option of startOptions(node); track option) {<option [value]="option">{{('dz.start.' + option.replace(':', '.')) | t}}</option>}
            </select>
          </label>
          <p class="dz-muted">{{('dz.startHelp.' + startOf(node).split(':')[0]) | t}}</p>
        }
        @for (dep of deps(node); track dep.task) {
          <div class="dz-dep">
            <span>← {{ nameOf(dep.task) }}</span>
            <select [disabled]="readOnly" [ngModel]="dep.when" (ngModelChange)="setEdgeMode({from: dep.task, to: node.id}, $event)">
              <option value="success">{{'si succès'|t}}</option><option value="failure">{{'si échec'|t}}</option><option value="always">{{'toujours'|t}}</option>
            </select>
            <button [disabled]="readOnly" (click)="deleteEdge({from: dep.task, to: node.id})" [attr.aria-label]="'Retirer la dépendance'|t">×</button>
          </div>
        } @empty { <p class="dz-muted">{{'Démarre dès le lancement du workflow.'|t}}</p> }
        <div class="dz-actions">
          <button (click)="duplicate()" [disabled]="readOnly">{{'Dupliquer'|t}}</button>
          <button class="icon-button trash" (click)="deleteSelection()" [disabled]="readOnly" [attr.aria-label]="'Supprimer'|t" [title]="'Supprimer'|t"><hulotask-trash/></button>
        </div>
       } @else {
        <h3>{{'Workflow'|t}}</h3>
        <label>{{'common.id'|t}}<input class="id-field" readonly [value]="$any(root['id'] || '')" [title]="(idLocked ? 'common.idFixed' : 'common.idHint')|t"></label>
        <label>{{'common.name'|t}}<input #flowName class="dz-name" [disabled]="readOnly" [value]="root['name'] || root['id'] || ''" maxlength="120" (change)="renameWorkflow(flowName.value); flowName.value = $any(root['name'] || root['id'] || '')"></label>
        <label>{{'common.description'|t}}<input [disabled]="readOnly" maxlength="500" [ngModel]="root['description']" (change)="setRoot('description', $any($event.target).value)"></label>
        <hulotask-schema-form [schema]="workflowSchema" [value]="root" [readOnly]="readOnly" [only]="['inputs', 'concurrency']"
                        (valueChange)="setWorkflowFields($event)"/>
        <div class="dz-shortcuts">
          <h4>{{'Raccourcis'|t}}</h4>
          <p><kbd>{{'Suppr'|t}}</kbd> {{'supprimer ·'|t}} <kbd>{{'Ctrl'|t}}</kbd>+<kbd>Z</kbd>/<kbd>Y</kbd> {{'annuler/rétablir ·'|t}} <kbd>{{'Ctrl'|t}}</kbd>+<kbd>C</kbd>/<kbd>V</kbd>/<kbd>D</kbd> {{'copier/coller/dupliquer ·'|t}} <kbd>{{'Ctrl'|t}}</kbd>+<kbd>A</kbd> {{'tout ·'|t}} <kbd>{{'Maj'|t}}</kbd>{{'+glisser sélection ·'|t}} <kbd>{{'Ctrl'|t}}</kbd>{{'+molette zoom'|t}}</p>
        </div>
       }
      }
    </aside>
  }
</div>
`
})
export class FlowDesigner implements OnChanges {
  @Input() value = '';
  @Input() layout: string | null = null;
  @Input() taskTypes: TaskTypes | null = null;
  /** Workflows that can be used here. */
  @Input() workflowItems: RefInfo[] = [];
  /** Set once the workflow is saved: its id no longer follows its name. */
  @Input() idLocked = false;
  @Input() readOnly = false;
  @Input() mode: 'edit' | 'run' = 'edit';
  @Input() statuses: Record<string, TaskStatusInfo | undefined> = {};
  @Input() errors: { taskId?: string | null; message: string } | null = null;
  @Output() valueChange = new EventEmitter<string>();
  @Output() layoutChange = new EventEmitter<string>();
  @Output() nodeSelect = new EventEmitter<string>();
  @ViewChild('viewport', {static: true}) viewport!: ElementRef<HTMLElement>;

  readonly uid = '-' + Math.random().toString(36).slice(2, 8);
  readonly modes: DependencyMode[] = ['success', 'failure', 'always'];
  readonly modeLabel = MODE_LABEL;
  readonly nodeWidth = NODE_WIDTH;
  readonly nodeHeight = NODE_HEIGHT;
  readonly workflowSchema: JsonSchema = {
    type: 'object', properties: {
      inputs: {type: 'object', title: 'Entrées du workflow (valeurs par défaut)', additionalProperties: {type: 'string'},
        description: 'inputs.help'},
      concurrency: {type: 'integer', title: 'Exécutions simultanées max.', minimum: 1, maximum: 64}
    }
  };

  root: Record<string, unknown> = {};
  nodes: FlowNode[] = [];
  positions: Record<string, Point> = {};
  selected = new Set<string>();
  selectedEdge: string | null = null;
  zoom = 1;
  panX = 0;
  panY = 0;
  history: string[] = [];
  future: string[] = [];
  paletteFilter = '';
  parseError = '';
  message = '';
  drag: DragState | null = null;
  private clipboard: FlowNode[] = [];
  private common?: { source: TaskTypes | null; schema: JsonSchema };
  private emitted = '';
  private loadedId: unknown = null;

  // ------------------------------------------------------------------ inputs

  ngOnChanges(changes: SimpleChanges) {
    if (changes['value'] && this.value !== this.emitted) this.load();
    else if (changes['layout'] && !changes['layout'].previousValue && this.layout) this.applyLayout(parseLayout(this.layout));
  }

  private load() {
    try {
      const doc = parseDocument(this.value || '');
      if (doc.errors.length) throw new Error(doc.errors[0].message);
      const root = doc.toJS() || {};
      if (typeof root !== 'object' || Array.isArray(root)) throw new Error(tr('dz.notWorkflow'));
      if (root.tasks !== undefined && !Array.isArray(root.tasks)) throw new Error(tr('dz.tasksList'));
      root.id = idOf(root) || undefined;
      const fresh = root.id !== this.loadedId;
      this.root = root;
      this.nodes = (root.tasks || []).filter((t: unknown) => t && typeof t === 'object');
      const taken = new Set(this.nodes.filter(n => n.id != null).map(n => n.id = String(n.id)));
      for (const n of this.nodes) if (n.id == null) { n.id = uniqueId(n.name || '', taken); taken.add(n.id); }
      this.parseError = '';
      if (fresh) {
        this.loadedId = root.id;
        this.history = [];
        this.future = [];
        this.selected.clear();
        this.positions = {};
        this.applyLayout(parseLayout(this.layout));
        setTimeout(() => this.fit(), 0);
      } else {
        this.applyLayout(this.positions);
      }
    } catch (e) {
      this.parseError = tr('dz.fixYaml') + (e instanceof Error ? e.message : e);
      this.nodes = [];
    }
  }

  /** Keeps known positions and lays out the nodes that have none. */
  private applyLayout(known: Record<string, Point>) {
    const missing = this.nodes.filter(n => !known[n.id]);
    const auto = missing.length ? autoLayout(this.nodes) : {};
    const next: Record<string, Point> = {};
    for (const n of this.nodes) next[n.id] = known[n.id] || this.positions[n.id] || auto[n.id];
    this.positions = next;
  }

  // ------------------------------------------------------------------ palette

  palette(): PaletteSection[] {
    const filter = this.paletteFilter.trim().toLowerCase();
    const match = (i: PaletteItem) => !filter || (i.label + ' ' + i.sub).toLowerCase().includes(filter);
    const types = this.taskTypes?.types || [
      {type: 'shell', label: 'Shell', category: 'builtin', online: true, schema: {}, defaults: {}},
      {type: 'http', label: 'HTTP', category: 'builtin', online: true, schema: {}, defaults: {}}] as TaskType[];
    const sections: PaletteSection[] = [];
    const builtin = types.filter(t => t.category === 'builtin').map(t => ({
      key: 'type:' + t.type, label: t.label, sub: t.description || t.type, icon: ICONS[t.type] || '◆', category: t.type,
      create: () => t.type === 'shell' ? {type: 'shell', command: 'echo "Hello"'} : t.type === 'http' ? {type: 'http', url: 'https://example.com', method: 'GET'} : {type: t.type}
    } as PaletteItem));
    sections.push({title: 'Intégrées', items: builtin.filter(match)});
    sections.push({title: 'nav.plugins', items: types.filter(t => t.category === 'plugin').map(t => ({
      key: 'type:' + t.type, label: t.label, sub: t.description || t.type, icon: ICONS['plugin'], category: 'plugin',
      create: () => ({type: t.type, params: this.defaultParams(t.schema)})
    } as PaletteItem)).filter(match)});
    const groups = new Map<string, PaletteItem[]>();
    for (const t of types.filter(t => t.category === 'job')) {
      const item: PaletteItem = {
        key: 'job:' + t.job, label: t.label, sub: (t.label === t.job ? '' : t.job + ' · ') + (t.description || tr('dz.jobOf', {app: t.appName || t.group})), icon: ICONS['job'], category: 'job', online: t.online,
        create: () => ({type: 'job', job: t.job, params: this.defaultParams(t.schema)})
      };
      const group = 'Application · ' + (t.group || '?');
      groups.set(group, [...(groups.get(group) || []), item]);
    }
    for (const [title, items] of groups) sections.push({title, items: items.filter(match)});
    sections.push({title: 'Sous-workflows', items: this.workflowItems.filter(w => w.ref !== this.root['id']).map(({ref: id, name, description}) => ({key: 'flow:' + id, label: name || id, sub: description || 'Exécute ce workflow', icon: ICONS['subflow'], category: 'subflow', create: () => ({type: 'subflow', workflow: id})} as PaletteItem)).filter(match)});
    return sections.filter(s => s.items.length);
  }

  private defaultParams(schema: JsonSchema): Record<string, unknown> {
    const params: Record<string, unknown> = {};
    for (const key of schema.required || []) {
      const prop = schema.properties?.[key];
      if (prop?.default === undefined) params[key] = prop?.enum?.[0] ?? (prop?.type === 'integer' || prop?.type === 'number' ? 0 : '');
    }
    return Object.fromEntries(Object.entries(params).filter(([, v]) => v !== ''));
  }

  paletteDrag(event: DragEvent, item: PaletteItem) { event.dataTransfer?.setData('application/hulotask-palette', item.key); }

  drop(event: DragEvent) {
    event.preventDefault();
    const key = event.dataTransfer?.getData('application/hulotask-palette');
    const item = this.palette().flatMap(s => s.items).find(i => i.key === key);
    if (item && !this.readOnly) this.add(item, this.toWorld(event.clientX, event.clientY, -NODE_WIDTH / 2, -NODE_HEIGHT / 2));
  }

  private add(item: PaletteItem, at: Point) {
    this.mutate(() => {
      const name = uniqueName(item.label.slice(0, 110), new Set(this.nodes.map(n => n.id)));
      const id = slug(name);
      this.nodes = [...this.nodes, {id, name, ...item.create()} as FlowNode];
      this.positions[id] = this.snap(at);
      this.select(id);
    });
  }

  // ------------------------------------------------------------------ node helpers (template)

  position(id: string): Point { return this.positions[id] || {x: 0, y: 0}; }
  category(node: FlowNode) { return this.isPlugin(node) ? 'plugin' : node.type || 'unknown'; }
  private isPlugin(node: FlowNode) { return !!this.taskTypes?.types.some(t => t.category === 'plugin' && t.type === node.type); }
  icon(node: FlowNode) { return ICONS[this.category(node)] || '◆'; }
  label(node: FlowNode): string { return node.name || node.id; }
  nameOf(id: string): string { const node = this.nodes.find(n => n.id === id); return node ? this.label(node) : id; }
  refInfo(items: RefInfo[], ref?: string) { return items.find(i => i.ref === ref); }
  /** Description of what the node runs: workflow, job or plugin. */
  baseDescription(node: FlowNode): string {
    if (node.type === 'subflow') return this.refInfo(this.workflowItems, node.workflow)?.description || '';
    return node.type === 'job' || this.isPlugin(node) ? this.typeOf(node)?.description || '' : '';
  }
  /** Grey line under the name: the node's description, else that of what it runs, else a technical summary. */
  describe(node: FlowNode): string { return node.description || this.baseDescription(node) || this.subtitle(node); }
  subtitle(node: FlowNode) {
    if (node.type === 'job') return this.typeOf(node)?.label || 'job';
    if (node.type === 'subflow') return 'workflow · ' + (this.refInfo(this.workflowItems, node.workflow)?.name || node.workflow || '?');
    if (node.type === 'http') return ((node['method'] as string) || 'GET') + ' ' + ((node['url'] as string) || '').replace(/^https?:\/\//, '');
    if (node.type === 'shell') return ((node['command'] as string) || '').split('\n')[0];
    return this.typeOf(node)?.label || node.type || '';
  }
  chips(node: FlowNode): string[] {
    const chips: string[] = [];
    if (node.startWhen === 'any' && dependencies(node).length > 1) chips.push('dz.chipAny');
    if (node['retries']) chips.push('↻ ' + node['retries']);
    if (node['timeoutSeconds']) chips.push('⏱ ' + node['timeoutSeconds'] + 's');
    if (Array.isArray(node['forEach'])) chips.push('∀ ' + (node['forEach'] as unknown[]).length);
    if (node['condition']) chips.push('? condition');
    if (node['continueOnFailure']) chips.push('⚑ toléré');
    return chips.length ? chips : [node.type || ''];
  }
  typeOf(node: FlowNode): TaskType | undefined {
    const types = this.taskTypes?.types || [];
    if (node.type === 'job') return types.find(t => t.category === 'job' && t.job === node.job)
      || {type: 'job', job: node.job, label: node.job || 'job', category: 'job', online: false, group: '?', schema: {type: 'object', properties: {}}, defaults: {}};
    return types.find(t => t.type === node.type && t.category !== 'job');
  }
  jobOnline(node: FlowNode): boolean | null {
    if (node.type !== 'job' || !this.taskTypes) return null;
    return this.taskTypes.types.find(t => t.job === node.job)?.online ?? false;
  }
  statusOf(id: string): string | null { return this.statuses?.[id]?.status || null; }
  statusLabel(status: string) {
    return ({PENDING: 'En attente', READY: 'Prête', RUNNING: 'En cours', SUCCESS: 'Réussie', FAILED: 'Échec', SKIPPED: 'Ignorée', CANCELLED: 'Annulée', INTERRUPTED: 'Interrompue'} as Record<string, string>)[status] || status;
  }
  zoomPercent() { return Math.round(this.zoom * 100); }
  edgeCount() { return this.nodes.reduce((n, node) => n + dependencies(node).length, 0); }
  otherWorkflows() { return this.workflowItems.map(w => w.ref).filter(id => id !== this.root['id']); }
  workflowNames(): Record<string, string> { return Object.fromEntries(this.workflowItems.map(w => [w.ref, w.name])); }
  single(): FlowNode | undefined { return this.selected.size === 1 ? this.nodes.find(n => this.selected.has(n.id)) : undefined; }
  deps(node: FlowNode) { return dependencies(node); }
  /** Execution settings; the description has its own field under the name. */
  commonSchema(): JsonSchema {
    if (this.common?.source !== this.taskTypes) {
      const {description, ...properties} = this.taskTypes?.common.properties || {};
      this.common = {source: this.taskTypes, schema: {type: 'object', properties}};
    }
    return this.common!.schema;
  }
  hasCommon(node: FlowNode) { return COMMON_FIELDS.some(k => node[k] !== undefined); }
  private inputNames(): string[] {
    return this.root['inputs'] && typeof this.root['inputs'] === 'object' ? Object.keys(this.root['inputs'] as object) : [];
  }
  /** ƒx proposals: variables, then calculations and date functions (see Expressions.java). */
  suggestions(): string[] {
    const inputs = this.inputNames();
    return [...inputs.map(k => '${inputs.' + k + '}'), '${item}', '${execution.id}', ...EXPRESSION_EXAMPLES,
      ...inputs.slice(0, 1).map(k => "${inputs." + k + " == 'valeur' ? 'oui' : 'non'}")];
  }
  /** Condition proposals: true or false, without ${...}; item is not available there. */
  conditionSuggestions(): string[] {
    const inputs = this.inputNames();
    return [...inputs.map(k => "inputs." + k + " == 'valeur'"), ...inputs.slice(0, 2).map(k => "inputs." + k + " != 'valeur'"),
      ...(inputs.length > 1 ? ["inputs." + inputs[0] + " == 'a' && inputs." + inputs[1] + " != 'b'"] : []), ...CONDITION_EXAMPLES];
  }
  params(node: FlowNode): Record<string, unknown> { return node.params && typeof node.params === 'object' ? node.params : {}; }

  fields(node: FlowNode, schema: JsonSchema): Record<string, unknown> {
    const value: Record<string, unknown> = {};
    for (const key of Object.keys(schema.properties || {})) if (node[key] !== undefined) value[key] = node[key];
    return value;
  }

  startOf(node: FlowNode) { return startCondition(node); }
  startOptions(node: FlowNode) {
    const options = ['all:success', 'any:success', 'any:always', 'all:always'];
    return startCondition(node).endsWith(':custom') ? [...options, 'all:custom', 'any:custom'] : options;
  }
  setStart(node: FlowNode, condition: string) { this.mutate(() => setStartCondition(node, condition)); }

  // ------------------------------------------------------------------ edges

  edges(): Edge[] {
    const ids = new Set(this.nodes.map(n => n.id));
    const result: Edge[] = [];
    for (const node of this.nodes) {
      for (const dep of dependencies(node)) {
        if (!ids.has(dep.task)) continue;
        const a = this.position(dep.task), b = this.position(node.id);
        const x1 = a.x + NODE_WIDTH + 6, y1 = a.y + NODE_HEIGHT / 2, x2 = b.x - 8, y2 = b.y + NODE_HEIGHT / 2;
        const c = Math.max(40, Math.abs(x2 - x1) / 2);
        result.push({key: dep.task + '>' + node.id, from: dep.task, to: node.id, when: dep.when,
          path: `M ${x1} ${y1} C ${x1 + c} ${y1}, ${x2 - c} ${y2}, ${x2} ${y2}`, mid: {x: (x1 + x2) / 2, y: (y1 + y2) / 2}});
      }
    }
    return result;
  }

  draftPath() {
    if (this.drag?.kind !== 'connect') return '';
    const a = this.position(this.drag.from), x1 = a.x + NODE_WIDTH + 6, y1 = a.y + NODE_HEIGHT / 2, {x: x2, y: y2} = this.drag.at;
    const c = Math.max(40, Math.abs(x2 - x1) / 2);
    return `M ${x1} ${y1} C ${x1 + c} ${y1}, ${x2 - c} ${y2}, ${x2} ${y2}`;
  }

  edgeInfo(): { from: string; to: string; when: DependencyMode } | null {
    if (!this.selectedEdge) return null;
    const [from, to] = this.selectedEdge.split('>');
    const dep = dependencies(this.nodes.find(n => n.id === to) || {id: ''}).find(d => d.task === from);
    return dep ? {from, to, when: dep.when} : null;
  }

  edgeDown(event: PointerEvent, edge: Edge) {
    event.stopPropagation();
    if (this.mode !== 'edit') return;
    this.selected.clear();
    this.selectedEdge = edge.key;
    this.viewport.nativeElement.focus();
  }

  setEdgeMode(edge: { from: string; to: string }, when: DependencyMode) {
    this.mutate(() => {
      const node = this.nodes.find(n => n.id === edge.to);
      if (node) setDependencies(node, dependencies(node).map(d => d.task === edge.from ? {...d, when} : d));
    });
  }

  deleteEdge(edge: { from: string; to: string }) {
    this.mutate(() => {
      const node = this.nodes.find(n => n.id === edge.to);
      if (node) setDependencies(node, dependencies(node).filter(d => d.task !== edge.from));
      this.selectedEdge = null;
    });
  }

  private connect(from: string, to: string) {
    if (from === to) return;
    const target = this.nodes.find(n => n.id === to);
    if (!target || dependencies(target).some(d => d.task === from)) return;
    const snapshot = this.snapshot();
    setDependencies(target, [...dependencies(target), {task: from, when: 'success'}]);
    if (hasCycle(this.nodes)) {
      this.restore(snapshot);
      this.message = tr('dz.cycle');
      return;
    }
    this.history.push(snapshot);
    this.future = [];
    this.selectedEdge = from + '>' + to;
    this.selected.clear();
    this.emit();
  }

  // ------------------------------------------------------------------ pointer interactions

  private toWorld(clientX: number, clientY: number, dx = 0, dy = 0): Point {
    const rect = this.viewport.nativeElement.getBoundingClientRect();
    return {x: (clientX - rect.left - this.panX) / this.zoom + dx, y: (clientY - rect.top - this.panY) / this.zoom + dy};
  }

  private snap(p: Point): Point { return {x: Math.round(p.x / GRID) * GRID, y: Math.round(p.y / GRID) * GRID}; }

  nodeDown(event: PointerEvent, node: FlowNode) {
    if (event.button !== 0) return;
    event.stopPropagation();
    this.viewport.nativeElement.focus();
    this.selectedEdge = null;
    if (this.mode === 'run') { this.select(node.id); this.nodeSelect.emit(node.id); return; }
    if (event.shiftKey || event.ctrlKey || event.metaKey) {
      this.selected.has(node.id) ? this.selected.delete(node.id) : this.selected.add(node.id);
      return;
    }
    if (!this.selected.has(node.id)) this.select(node.id);
    if (this.readOnly) return;
    const origins = new Map<string, Point>();
    this.selected.forEach(id => origins.set(id, {...this.position(id)}));
    this.drag = {kind: 'nodes', start: this.toWorld(event.clientX, event.clientY), origins, moved: false, snapshot: this.snapshot()};
  }

  connectDown(event: PointerEvent, node: FlowNode) {
    if (event.button !== 0 || this.readOnly) return;
    event.stopPropagation();
    event.preventDefault();
    this.drag = {kind: 'connect', from: node.id, at: this.toWorld(event.clientX, event.clientY)};
  }

  backgroundDown(event: PointerEvent) {
    if (event.button !== 0 && event.button !== 1) return;
    this.viewport.nativeElement.focus();
    if (event.shiftKey && this.mode === 'edit') {
      const p = this.toWorld(event.clientX, event.clientY);
      this.drag = {kind: 'marquee', a: p, b: p};
      return;
    }
    this.drag = {kind: 'pan', sx: event.clientX, sy: event.clientY, px: this.panX, py: this.panY, moved: false};
  }

  @HostListener('document:pointermove', ['$event'])
  pointerMove(event: PointerEvent) {
    const drag = this.drag;
    if (!drag) return;
    if (drag.kind === 'pan') {
      this.panX = drag.px + event.clientX - drag.sx;
      this.panY = drag.py + event.clientY - drag.sy;
      drag.moved ||= Math.abs(event.clientX - drag.sx) + Math.abs(event.clientY - drag.sy) > 3;
    } else if (drag.kind === 'nodes') {
      const p = this.toWorld(event.clientX, event.clientY);
      const dx = p.x - drag.start.x, dy = p.y - drag.start.y;
      if (!drag.moved && Math.abs(dx) + Math.abs(dy) < 3) return;
      drag.moved = true;
      drag.origins.forEach((o, id) => this.positions[id] = event.altKey ? {x: o.x + dx, y: o.y + dy} : this.snap({x: o.x + dx, y: o.y + dy}));
    } else if (drag.kind === 'connect') {
      drag.at = this.toWorld(event.clientX, event.clientY);
    } else {
      drag.b = this.toWorld(event.clientX, event.clientY);
    }
  }

  @HostListener('document:pointerup', ['$event'])
  pointerUp(event: PointerEvent) {
    const drag = this.drag;
    this.drag = null;
    if (!drag) return;
    if (drag.kind === 'pan' && !drag.moved) { this.selected.clear(); this.selectedEdge = null; }
    if (drag.kind === 'nodes' && drag.moved) {
      this.history.push(drag.snapshot);
      this.future = [];
      this.emitLayout();
    }
    if (drag.kind === 'connect') {
      const target = (document.elementFromPoint(event.clientX, event.clientY) as HTMLElement | null)?.closest('[data-node-id]');
      const to = target?.getAttribute('data-node-id');
      if (to) this.connect(drag.from, to);
    }
    if (drag.kind === 'marquee') {
      const m = this.rect(drag.a, drag.b);
      this.selected.clear();
      for (const n of this.nodes) {
        const p = this.position(n.id);
        if (p.x < m.x + m.w && p.x + NODE_WIDTH > m.x && p.y < m.y + m.h && p.y + NODE_HEIGHT > m.y) this.selected.add(n.id);
      }
    }
  }

  marquee() { return this.drag?.kind === 'marquee' ? this.rect(this.drag.a, this.drag.b) : {x: 0, y: 0, w: 0, h: 0}; }
  private rect(a: Point, b: Point) { return {x: Math.min(a.x, b.x), y: Math.min(a.y, b.y), w: Math.abs(a.x - b.x), h: Math.abs(a.y - b.y)}; }

  wheel(event: WheelEvent) {
    event.preventDefault();
    if (event.ctrlKey || event.metaKey) {
      this.zoomAt(Math.exp(-event.deltaY / 300), event.clientX, event.clientY);
    } else {
      this.panX -= event.shiftKey ? event.deltaY : event.deltaX;
      this.panY -= event.shiftKey ? 0 : event.deltaY;
    }
  }

  zoomBy(factor: number) {
    const rect = this.viewport.nativeElement.getBoundingClientRect();
    this.zoomAt(factor, rect.left + rect.width / 2, rect.top + rect.height / 2);
  }

  private zoomAt(factor: number, clientX: number, clientY: number) {
    const rect = this.viewport.nativeElement.getBoundingClientRect();
    const next = Math.min(2, Math.max(0.25, this.zoom * factor));
    const ox = clientX - rect.left, oy = clientY - rect.top;
    this.panX = ox - (ox - this.panX) * next / this.zoom;
    this.panY = oy - (oy - this.panY) * next / this.zoom;
    this.zoom = next;
  }

  fit() {
    const rect = this.viewport.nativeElement.getBoundingClientRect();
    if (!this.nodes.length || !rect.width) { this.zoom = 1; this.panX = 0; this.panY = 0; return; }
    const b = this.bounds();
    this.zoom = Math.min(1.1, Math.max(0.3, Math.min((rect.width - 80) / b.w, (rect.height - 80) / b.h)));
    this.panX = (rect.width - b.w * this.zoom) / 2 - b.x * this.zoom;
    this.panY = (rect.height - b.h * this.zoom) / 2 - b.y * this.zoom;
  }

  private bounds() {
    const ps = this.nodes.map(n => this.position(n.id));
    const x = Math.min(...ps.map(p => p.x)), y = Math.min(...ps.map(p => p.y));
    return {x, y, w: Math.max(...ps.map(p => p.x)) + NODE_WIDTH - x, h: Math.max(...ps.map(p => p.y)) + NODE_HEIGHT - y};
  }

  minimap() {
    const b = this.bounds();
    const rect = this.viewport.nativeElement.getBoundingClientRect();
    const view = {x: -this.panX / this.zoom, y: -this.panY / this.zoom, w: rect.width / this.zoom, h: rect.height / this.zoom};
    const x = Math.min(b.x, view.x) - 40, y = Math.min(b.y, view.y) - 40;
    const w = Math.max(b.x + b.w, view.x + view.w) + 40 - x, h = Math.max(b.y + b.h, view.y + view.h) + 40 - y;
    return {viewBox: `${x} ${y} ${w} ${h}`, view};
  }

  minimapDown(event: PointerEvent) {
    event.stopPropagation();
    const svg = event.currentTarget as SVGSVGElement;
    const box = svg.getBoundingClientRect(), [x, y, w, h] = this.minimap().viewBox.split(' ').map(Number);
    const scale = Math.max(w / box.width, h / box.height);
    const offsetX = (box.width - w / scale) / 2, offsetY = (box.height - h / scale) / 2;
    const wx = x + (event.clientX - box.left - offsetX) * scale, wy = y + (event.clientY - box.top - offsetY) * scale;
    const rect = this.viewport.nativeElement.getBoundingClientRect();
    this.panX = rect.width / 2 - wx * this.zoom;
    this.panY = rect.height / 2 - wy * this.zoom;
  }

  // ------------------------------------------------------------------ keyboard

  key(event: KeyboardEvent) {
    if ((event.target as HTMLElement) !== this.viewport.nativeElement || this.mode !== 'edit') return;
    const ctrl = event.ctrlKey || event.metaKey, k = event.key.toLowerCase();
    if (ctrl && k === 'z' && !event.shiftKey) this.undo();
    else if (ctrl && (k === 'y' || (k === 'z' && event.shiftKey))) this.redo();
    else if (ctrl && k === 'a') this.nodes.forEach(n => this.selected.add(n.id));
    else if (ctrl && k === 'c') this.copy();
    else if (ctrl && k === 'v') this.paste();
    else if (ctrl && k === 'd') this.duplicate();
    else if (k === 'delete' || k === 'backspace') this.selectedEdge && this.edgeInfo() ? this.deleteEdge(this.edgeInfo()!) : this.deleteSelection();
    else if (k === 'escape') { this.selected.clear(); this.selectedEdge = null; }
    else return;
    event.preventDefault();
  }

  // ------------------------------------------------------------------ editing

  select(id: string) { this.selected = new Set([id]); this.selectedEdge = null; }


  /** Sets the name; the id follows it, with the links of the other tasks. */
  rename(node: FlowNode, name: string) {
    name = name.trim();
    if (name === this.label(node)) return;
    if (!slug(name)) { this.message = tr('dz.nameRequired'); return; }
    this.message = '';
    this.mutate(() => {
      const old = node.id, id = uniqueId(name, new Set(this.nodes.filter(n => n !== node).map(n => n.id)));
      node.name = name;
      if (id === old) return;
      node.id = id;
      this.nodes.forEach(n => setDependencies(n, dependencies(n).map(d => d.task === old ? {...d, task: id} : d)));
      this.positions[id] = this.positions[old];
      delete this.positions[old];
      this.select(id);
    });
  }

  setDescription(node: FlowNode, value: string) {
    this.mutate(() => { if (value.trim()) node.description = value.trim(); else delete node.description; });
  }

  renameWorkflow(name: string) {
    name = name.trim();
    if (name === (this.root['name'] || this.root['id'])) return;
    if (!slug(name)) { this.message = tr('dz.nameRequired'); return; }
    this.message = '';
    this.mutate(() => {
      this.root['name'] = name;
      if (!this.idLocked) this.root['id'] = uniqueId(name, new Set(this.workflowItems.map(w => w.ref)));
    });
  }

  setParams(node: FlowNode, params: Record<string, unknown>) {
    this.mutate(() => { if (Object.keys(params).length) node.params = params; else delete node.params; });
  }

  setFields(node: FlowNode, schema: JsonSchema, value: Record<string, unknown>) {
    this.mutate(() => {
      for (const key of Object.keys(schema.properties || {})) delete node[key];
      Object.assign(node, value);
    });
  }

  setRoot(key: string, value: string) {
    this.mutate(() => { if (value.trim()) this.root[key] = value.trim(); else delete this.root[key]; });
  }

  setWorkflowFields(value: Record<string, unknown>) {
    this.mutate(() => {
      for (const key of ['inputs', 'concurrency']) {
        if (value[key] === undefined) delete this.root[key]; else this.root[key] = value[key];
      }
    });
  }

  deleteSelection() {
    if (!this.selected.size || this.readOnly) return;
    this.mutate(() => {
      const gone = new Set(this.selected);
      this.nodes = this.nodes.filter(n => !gone.has(n.id));
      this.nodes.forEach(n => setDependencies(n, dependencies(n).filter(d => !gone.has(d.task))));
      gone.forEach(id => delete this.positions[id]);
      this.selected.clear();
    });
  }

  copy() { this.clipboard = this.nodes.filter(n => this.selected.has(n.id)).map(n => structuredClone(n)); }

  paste() {
    if (!this.clipboard.length || this.readOnly) return;
    this.mutate(() => {
      const taken = new Set(this.nodes.map(n => n.id)), renamed = new Map<string, string>();
      const names = new Map<string, string>();
      for (const n of this.clipboard) {
        const name = n.name && uniqueName(n.name, taken), id = name ? slug(name) : uniqueId(n.id, taken);
        if (name) names.set(n.id, name);
        taken.add(id);
        renamed.set(n.id, id);
      }
      const copies = this.clipboard.map(n => {
        const copy = structuredClone(n);
        copy.id = renamed.get(n.id)!;
        if (names.has(n.id)) copy.name = names.get(n.id);
        setDependencies(copy, dependencies(n).filter(d => renamed.has(d.task)).map(d => ({...d, task: renamed.get(d.task)!})));
        const origin = this.positions[n.id] || {x: 40, y: 40};
        this.positions[copy.id] = {x: origin.x + 40, y: origin.y + 40};
        return copy;
      });
      this.nodes = [...this.nodes, ...copies];
      this.selected = new Set(copies.map(c => c.id));
    });
  }

  duplicate() { this.copy(); this.paste(); }

  align(axis: 'x' | 'y') {
    this.mutate(() => {
      const ids = [...this.selected];
      const value = Math.min(...ids.map(id => this.position(id)[axis]));
      ids.forEach(id => this.positions[id] = {...this.position(id), [axis]: value});
    });
  }

  arrange() {
    this.mutate(() => { this.positions = autoLayout(this.nodes); });
    setTimeout(() => this.fit(), 0);
  }

  // ------------------------------------------------------------------ history & emission

  private snapshot() { return JSON.stringify({root: {...this.root, tasks: undefined}, nodes: this.nodes, positions: this.positions}); }

  private restore(snapshot: string) {
    const s = JSON.parse(snapshot);
    this.root = {...s.root};
    this.nodes = s.nodes;
    this.positions = s.positions;
    this.selected = new Set([...this.selected].filter(id => this.nodes.some(n => n.id === id)));
  }

  private mutate(change: () => void) {
    if (this.readOnly) return;
    const before = this.snapshot();
    change();
    if (this.snapshot() === before) return;
    this.history.push(before);
    if (this.history.length > 200) this.history.shift();
    this.future = [];
    this.emit();
  }

  undo() {
    const previous = this.history.pop();
    if (!previous) return;
    this.future.push(this.snapshot());
    this.restore(previous);
    this.emit();
  }

  redo() {
    const next = this.future.pop();
    if (!next) return;
    this.history.push(this.snapshot());
    this.restore(next);
    this.emit();
  }

  private emit() {
    this.root['tasks'] = this.nodes.map(ordered);
    this.loadedId = this.root['id'];
    this.emitted = stringify(ordered(this.root), {lineWidth: 0});
    this.valueChange.emit(this.emitted);
    this.emitLayout();
  }

  private emitLayout() {
    const positions: Record<string, Point> = {};
    for (const n of this.nodes) if (this.positions[n.id]) positions[n.id] = {x: Math.round(this.positions[n.id].x), y: Math.round(this.positions[n.id].y)};
    this.layoutChange.emit(JSON.stringify({v: 1, positions}));
  }
}
