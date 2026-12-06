import { createContext, type ReactNode } from 'react';

type TestRequire = ((name: string) => unknown) & { resolve(name: string): string };
const { createRequire } = require('module') as { createRequire(filename: string): TestRequire };

export type HostNode = {
  type: string;
  props: Record<string, unknown>;
  children: HostNode[];
};

interface Renderer {
  createContainer(...args: unknown[]): unknown;
  updateContainerSync(element: ReactNode, root: unknown, parent: null, callback: null): void;
  flushSyncWork(): void;
  flushSyncFromReconciler(callback: () => void): void;
  flushPassiveEffects(): boolean;
}

// Reuse the reconciler already pinned by Skia. Hooks, effects and child identity
// are real React; only the Native host views are represented by this small tree.
const nativeRequire = createRequire(import.meta.url);
const skiaRequire = createRequire(nativeRequire.resolve('@shopify/react-native-skia/package.json'));
const createRenderer = skiaRequire('react-reconciler') as (
  config: Record<string, unknown>,
) => Renderer;
const { DefaultEventPriority } = skiaRequire('react-reconciler/constants') as {
  DefaultEventPriority: number;
};

function remove(parent: HostNode, child: HostNode) {
  const index = parent.children.indexOf(child);
  if (index !== -1) parent.children.splice(index, 1);
}
function append(parent: HostNode, child: HostNode) {
  remove(parent, child);
  parent.children.push(child);
}
function insert(parent: HostNode, child: HostNode, before: HostNode) {
  remove(parent, child);
  parent.children.splice(parent.children.indexOf(before), 0, child);
}

export function mountReact() {
  const container: HostNode = { type: 'root', props: {}, children: [] };
  let priority = DefaultEventPriority;
  const renderer = createRenderer({
    supportsMutation: true,
    supportsPersistence: false,
    supportsHydration: false,
    isPrimaryRenderer: true,
    supportsMicrotasks: true,
    scheduleMicrotask: queueMicrotask,
    getRootHostContext: () => ({}),
    getChildHostContext: (context: unknown) => context,
    getPublicInstance: (instance: HostNode) => instance,
    prepareForCommit: () => null,
    resetAfterCommit: () => {},
    createInstance: (type: string, props: Record<string, unknown>) => ({
      type,
      props,
      children: [],
    }),
    createTextInstance: (text: string) => ({ type: '#text', props: { text }, children: [] }),
    appendInitialChild: append,
    appendChild: append,
    appendChildToContainer: append,
    insertBefore: insert,
    insertInContainerBefore: insert,
    removeChild: remove,
    removeChildFromContainer: remove,
    clearContainer: (parent: HostNode) => {
      parent.children = [];
    },
    finalizeInitialChildren: () => false,
    shouldSetTextContent: () => false,
    commitUpdate: (
      instance: HostNode,
      _type: string,
      _old: unknown,
      props: Record<string, unknown>,
    ) => {
      instance.props = props;
    },
    commitTextUpdate: (instance: HostNode, _old: string, text: string) => {
      instance.props.text = text;
    },
    resetTextContent: () => {},
    detachDeletedInstance: () => {},
    scheduleTimeout: setTimeout,
    cancelTimeout: clearTimeout,
    noTimeout: -1,
    setCurrentUpdatePriority: (value: number) => {
      priority = value;
    },
    getCurrentUpdatePriority: () => priority,
    resolveUpdatePriority: () => priority,
    maySuspendCommit: () => false,
    preloadInstance: () => true,
    NotPendingTransition: null,
    HostTransitionContext: createContext(null),
  });
  const fail = (error: Error) => {
    throw error;
  };
  const root = renderer.createContainer(
    container,
    0,
    null,
    false,
    null,
    '',
    fail,
    fail,
    fail,
    null,
  );
  function flush(callback: () => void = () => {}) {
    renderer.flushSyncFromReconciler(callback);
    while (renderer.flushPassiveEffects()) {}
  }
  function render(element: ReactNode) {
    renderer.updateContainerSync(element, root, null, null);
    renderer.flushSyncWork();
    flush();
  }
  function all(node: HostNode = container): HostNode[] {
    return [node, ...node.children.flatMap((child) => all(child))];
  }
  return { render, flush, all, unmount: () => render(null) };
}
