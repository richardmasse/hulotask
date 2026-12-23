/** Shared types and pure helpers of the console. */

export type JsonSchema = {
  type?: string;
  title?: string;
  description?: string;
  enum?: string[];
  format?: string;
  pattern?: string;
  default?: unknown;
  minimum?: number;
  maximum?: number;
  maxLength?: number;
  required?: string[];
  properties?: Record<string, JsonSchema>;
  items?: JsonSchema;
  additionalProperties?: JsonSchema | boolean;
  'x-widget'?: string;
  /** Labels of the enum values. */
  'x-labels'?: Record<string, string>;
  /** Shown only when these sibling fields have these values; emptied when it disappears. */
  'x-visible-when'?: Record<string, unknown>;
};

export interface TaskType {
  type: string;
  job?: string;
  label: string;
  category: 'builtin' | 'plugin' | 'flow' | 'job';
  description?: string;
  group?: string | null;
  online: boolean;
  appName?: string;
  namespace?: string;
  schema: JsonSchema;
  defaults: Record<string, number>;
}

export interface TaskTypes { common: JsonSchema; types: TaskType[]; }

export interface AgentGroup {
  name: string;
  online: boolean;
  instances: { id: string; appName: string; version: string | null; host: string | null; capacity: number; registeredAt: string; lastSeen: string; online: boolean }[];
  /** name is the key; label the display name. */
  jobs: { name: string; namespace: string; label: string | null; description: string | null; timeoutSeconds: number | null; retries: number | null; concurrency: number | null; updatedAt: string;
    /** False when no connected instance publishes it any more. */ published: boolean }[];
}

/** Answer of /api/installed-plugins. */
export interface PluginOverview {
  directory: string;
  uploadEnabled: boolean;
  plugins: { file: string; version: string | null; size: number; types: { type: string; label: string; description: string }[]; error: string | null }[];
}

export type DependencyMode = 'success' | 'failure' | 'always';
export interface Dependency { task: string; when: DependencyMode; }

/** A workflow task as written in YAML. Unknown keys are preserved. */
export interface FlowNode {
  id: string;
  name?: string;
  type?: string;
  job?: string;
  workflow?: string;
  description?: string;
  dependsOn?: (string | { task: string; when?: string })[];
  /** How several dependencies combine: all the links (default) or any of them. */
  startWhen?: string;
  params?: Record<string, unknown>;
  [key: string]: unknown;
}

/** A workflow, as the edited definition refers to it. */
export interface RefInfo { ref: string; name: string; description: string; }

export interface Point { x: number; y: number; }
export interface Layout { v: 1; positions: Record<string, Point>; }

export interface TaskStatusInfo { status: string; attempt: number; progress?: number | null; }

export const COMMON_FIELDS = ['timeoutSeconds', 'retries', 'retryDelaySeconds', 'continueOnFailure', 'condition', 'forEach'];

export function dependencies(node: FlowNode): Dependency[] {
  return (node.dependsOn || []).map(d => typeof d === 'string'
    ? { task: d, when: 'success' as DependencyMode }
    : { task: d.task, when: (d.when || 'success') as DependencyMode });
}

export function setDependencies(node: FlowNode, list: Dependency[]) {
  const unique = list.filter((d, i) => list.findIndex(o => o.task === d.task) === i);
  if (unique.length < 2) delete node.startWhen;
  if (!unique.length) { delete node.dependsOn; return; }
  node.dependsOn = unique.map(d => d.when === 'success' ? d.task : { task: d.task, when: d.when });
}

/**
 * Start condition shown in the designer: `<all|any>:<mode>`, where mode is the trigger shared by every
 * link (success or always), or `custom` when the links differ or wait for a failure.
 */
export function startCondition(node: FlowNode): string {
  const modes = new Set(dependencies(node).map(d => d.when));
  const mode = modes.size === 1 && !modes.has('failure') ? [...modes][0] : 'custom';
  return (node.startWhen === 'any' ? 'any' : 'all') + ':' + mode;
}

export function setStartCondition(node: FlowNode, condition: string) {
  const [join, mode] = condition.split(':');
  if (mode !== 'custom') setDependencies(node, dependencies(node).map(d => ({ ...d, when: mode as DependencyMode })));
  if (join === 'any') node.startWhen = 'any'; else delete node.startWhen;
}

/** True if adding/keeping these dependencies creates a cycle. */
export function hasCycle(nodes: FlowNode[]): boolean {
  const byId = new Map(nodes.map(n => [n.id, n]));
  const visiting = new Set<string>(), done = new Set<string>();
  const visit = (id: string): boolean => {
    if (visiting.has(id)) return true;
    if (done.has(id)) return false;
    visiting.add(id);
    for (const d of dependencies(byId.get(id) || { id })) if (byId.has(d.task) && visit(d.task)) return true;
    visiting.delete(id);
    done.add(id);
    return false;
  };
  return nodes.some(n => visit(n.id));
}

export const NODE_WIDTH = 232;
export const NODE_HEIGHT = 92;

/**
 * Layered layout (Sugiyama-style): longest-path layering, then barycenter ordering to reduce
 * crossings. Fast enough for hundreds of nodes, no dependency.
 */
export function autoLayout(nodes: FlowNode[]): Record<string, Point> {
  const ids = nodes.map(n => n.id);
  const preds = new Map(nodes.map(n => [n.id, dependencies(n).map(d => d.task).filter(t => ids.includes(t))]));
  const level = new Map<string, number>();
  const depth = (id: string, path: Set<string>): number => {
    if (level.has(id)) return level.get(id)!;
    if (path.has(id)) return 0;
    path.add(id);
    const value = Math.max(0, ...preds.get(id)!.map(p => depth(p, path) + 1));
    path.delete(id);
    level.set(id, value);
    return value;
  };
  ids.forEach(id => depth(id, new Set()));
  const layers: string[][] = [];
  ids.forEach(id => (layers[level.get(id)!] ||= []).push(id));
  const order = new Map<string, number>();
  layers.forEach(layer => layer.forEach((id, i) => order.set(id, i)));
  for (let sweep = 0; sweep < 4; sweep++) {
    for (let l = 1; l < layers.length; l++) {
      const score = (id: string) => {
        const p = preds.get(id)!;
        return p.length ? p.reduce((sum, x) => sum + order.get(x)!, 0) / p.length : order.get(id)!;
      };
      layers[l].sort((a, b) => score(a) - score(b));
      layers[l].forEach((id, i) => order.set(id, i));
    }
  }
  const tallest = Math.max(1, ...layers.map(l => l.length));
  const positions: Record<string, Point> = {};
  layers.forEach((layer, l) => {
    const offset = (tallest - layer.length) * (NODE_HEIGHT + 48) / 2;
    layer.forEach((id, i) => positions[id] = { x: 60 + l * (NODE_WIDTH + 110), y: 60 + offset + i * (NODE_HEIGHT + 48) });
  });
  return positions;
}

export function parseLayout(text: string | null | undefined): Record<string, Point> {
  if (!text) return {};
  try {
    const layout = JSON.parse(text) as Layout;
    return layout && layout.positions ? layout.positions : {};
  } catch {
    return {};
  }
}

export function progressOf(logs: string): number | null {
  const matches = logs.match(/\[progress\] (\d{1,3})%/g);
  if (!matches) return null;
  return Number(matches[matches.length - 1].replace(/\D/g, ''));
}

export function uniqueId(base: string, taken: Set<string>): string {
  const clean = slug(base) || 'task';
  let id = clean, n = 2;
  while (taken.has(id)) id = clean + '-' + n++;
  return id;
}

/** Id derived from a name: "Clôture du mois" → "cloture-du-mois". Same rule as Slugs on the server. */
export function slug(name: unknown): string {
  const plain = String(name ?? '').replace(/œ/gi, 'oe').replace(/æ/gi, 'ae').replace(/ß/g, 'ss').normalize('NFD').replace(/\p{M}+/gu, '').toLowerCase();
  const trim = (value: string) => value.replace(/^-+|-+$/g, '');
  return trim(trim(plain.replace(/[^a-z0-9]+/g, '-')).slice(0, 70));
}

/** The name, numbered if needed so that the id derived from it is free: "Shell", "Shell 2"… */
export function uniqueName(name: string, taken: Set<string>): string {
  const numbered = name.match(/^(.*\S) (\d{1,2})$/);
  const base = numbered ? numbered[1] : name;
  let result = name;
  for (let n = numbered ? Number(numbered[2]) : 1; taken.has(slug(result)) || !slug(result); ) result = (slug(base) ? base : 'Task') + ' ' + ++n;
  return result;
}

/** Definition with id, name and description first, for readable YAML. */
export function ordered<T extends Record<string, unknown>>(value: T): T {
  const {id, name, description, ...rest} = value;
  return Object.fromEntries(Object.entries({id, name, description, ...rest}).filter(([, v]) => v !== undefined)) as T;
}

/** Id of a parsed definition; derived from its name when the YAML has none. */
export function idOf(definition: { id?: unknown; name?: unknown } | null | undefined): string {
  return definition?.id == null ? slug(definition?.name) : String(definition.id);
}
