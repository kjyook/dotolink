/** Deterministic Native component renderer. Each component path owns its hook slots. */
type Element = { type: any; key?: string; props: any };
type Slot = { value?: any; deps?: readonly unknown[]; cleanup?: () => void };
type Instance = { slots: Slot[]; cursor: number };
const same = (a?: readonly unknown[], b?: readonly unknown[]) => !!a && !!b && a.length === b.length && a.every((v, i) => Object.is(v, b[i]));
export const announcementTestRuntime = {
  instances: new Map<string, Instance>(), current: null as Instance | null,
  effects: [] as (() => void)[], dirty: false,
  slot() { const instance = this.current!; const i = instance.cursor++; return { instance, i, old: instance.slots[i] }; },
  useState(initial: any) {
    const { instance, i } = this.slot();
    const slot = instance.slots[i] ??= { value: typeof initial === 'function' ? initial() : initial };
    return [slot.value, (next: any) => { const value = typeof next === 'function' ? next(slot.value) : next;
      if (!Object.is(value, slot.value)) { slot.value = value; this.dirty = true; } }];
  },
  useRef(initial: any) { return this.useState(() => ({ current: initial }))[0]; },
  useMemo(factory: () => any, deps?: readonly unknown[]) {
    const { instance, i, old } = this.slot();
    if (old && same(old.deps, deps)) return old.value;
    return (instance.slots[i] = { value: factory(), deps }).value;
  },
  useEffect(effect: () => void | (() => void), deps?: readonly unknown[]) {
    const { instance, i, old } = this.slot();
    if (old && same(old.deps, deps)) return;
    this.effects.push(() => { old?.cleanup?.(); instance.slots[i] = { deps, cleanup: effect() || undefined }; });
  },
  render(root: () => unknown): any {
    let tree: any;
    for (let cycle = 0; cycle < 40; cycle++) {
      this.dirty = false;
      const seen = new Set<string>();
      const expand = (node: any, path: string): any => {
        if (Array.isArray(node)) return node.map((child, i) => expand(child, path + '/' + (child?.key ?? i)));
        if (!node || typeof node !== 'object' || !('props' in node)) return node;
        const element = node as Element;
        if (typeof element.type === 'function') {
          const id = path + '/' + element.type.name + ':' + (element.key ?? '');
          seen.add(id);
          const instance = this.instances.get(id) ?? { slots: [], cursor: 0 };
          this.instances.set(id, instance); instance.cursor = 0; this.current = instance;
          return expand(element.type(element.props), id);
        }
        if (element.props.ref && typeof element.props.ref === 'object')
          element.props.ref.current ??= { node: element.props.testID, scrollToOffset() {} };
        return { type: element.type, props: { ...element.props, children: expand(element.props.children, path + '/children') } };
      };
      tree = expand(root(), 'root');
      this.current = null;
      for (const [id, instance] of this.instances) if (!seen.has(id)) {
        instance.slots.forEach(slot => slot.cleanup?.()); this.instances.delete(id);
      }
      this.effects.splice(0).forEach(effect => effect());
      if (!this.dirty) return tree;
    }
    throw new Error('Announcement component renderer did not settle');
  },
  reset() {
    this.instances.forEach(instance => instance.slots.forEach(slot => slot.cleanup?.()));
    this.instances.clear(); this.current = null; this.effects = []; this.dirty = false;
  },
};
