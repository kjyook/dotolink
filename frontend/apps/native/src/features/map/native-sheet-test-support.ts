/** Deterministic hook/renderer double for Native's existing Node Vitest project. */
export interface TestElement {
  readonly key?: string | null;
  type: unknown;
  props: Record<string, any>;
}
export function elements(root: unknown, predicate: (node: TestElement) => boolean): TestElement[] {
  const found: TestElement[] = [];
  function visit(node: unknown) {
    if (Array.isArray(node)) return node.forEach(visit);
    if (!node || typeof node !== 'object' || !('props' in node)) return;
    const element = node as TestElement;
    if (predicate(element)) found.push(element);
    visit(element.props.children);
  }
  visit(root);
  return found;
}
export function renderedText(root: unknown): string {
  const parts: string[] = [];
  function visit(node: unknown) {
    if (typeof node === 'string' || typeof node === 'number') parts.push(String(node));
    else if (Array.isArray(node)) node.forEach(visit);
    else if (node && typeof node === 'object' && 'props' in node)
      visit((node as TestElement).props.children);
  }
  visit(root);
  return parts.join('|');
}
type Slot = {
  value?: any;
  deps?: readonly unknown[];
  cleanup?: () => void;
  effect?: () => void | (() => void);
};
export const hooks = {
  cursor: 0,
  slots: [] as Slot[],
  effects: [] as (() => void)[],
  dirty: false,
  reset() {
    this.slots.forEach((slot) => slot.cleanup?.());
    this.slots = [];
    this.effects = [];
    this.dirty = false;
  },
  replayEffects() {
    const effects = this.slots.filter((slot) => slot.effect);
    effects.forEach((slot) => slot.cleanup?.());
    effects.forEach((slot) => {
      slot.cleanup = slot.effect!() || undefined;
    });
  },
  useState<T>(initial: T | (() => T)): [T, (value: T | ((previous: T) => T)) => void] {
    const index = this.cursor++;
    const slot = (this.slots[index] ??= {
      value: typeof initial === 'function' ? (initial as () => T)() : initial,
    });
    return [
      slot.value,
      (next) => {
        const value = typeof next === 'function' ? (next as (previous: T) => T)(slot.value) : next;
        if (!Object.is(value, slot.value)) {
          slot.value = value;
          this.dirty = true;
        }
      },
    ];
  },
  useRef<T>(initial: T): { current: T } {
    const index = this.cursor++;
    return (this.slots[index] ??= { value: { current: initial } }).value;
  },
  useMemo<T>(factory: () => T, deps?: readonly unknown[]): T {
    const index = this.cursor++;
    const old = this.slots[index];
    if (
      old &&
      deps &&
      old.deps?.length === deps.length &&
      deps.every((value, i) => Object.is(value, old.deps![i]))
    )
      return old.value;
    const value = factory();
    this.slots[index] = { value, deps };
    return value;
  },
  useEffect(effect: () => void | (() => void), deps?: readonly unknown[]) {
    const index = this.cursor++;
    const old = this.slots[index];
    if (
      old &&
      deps &&
      old.deps?.length === deps.length &&
      deps.every((value, i) => Object.is(value, old.deps![i]))
    )
      return;
    this.effects.push(() => {
      old?.cleanup?.();
      this.slots[index] = { deps, effect, cleanup: effect() || undefined };
    });
  },
  render(render: () => unknown): unknown {
    for (let cycle = 0; cycle < 25; cycle++) {
      this.cursor = 0;
      this.dirty = false;
      const tree = render();
      for (const element of elements(tree, (node) => Boolean(node.props.ref))) {
        if (typeof element.props.ref === 'object')
          element.props.ref.current = {
            testNode: element.props.accessibilityLabel ?? element.type,
          };
      }
      const effects = this.effects.splice(0);
      effects.forEach((effect) => effect());
      if (!this.dirty) return tree;
    }
    throw new Error('Native test renderer did not settle');
  },
};

/** Frame queue lets component tests observe and cancel deferred native focus. */
export const frames = {
  next: 0,
  pending: new Map<number, FrameRequestCallback>(),
  request(callback: FrameRequestCallback) {
    const id = ++this.next;
    this.pending.set(id, callback);
    return id;
  },
  cancel(id: number) {
    this.pending.delete(id);
  },
  tick() {
    const callbacks = [...this.pending.values()];
    this.pending.clear();
    callbacks.forEach((callback) => callback(0));
  },
  flush() {
    this.tick();
    this.tick();
  },
};
