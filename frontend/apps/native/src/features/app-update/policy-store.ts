import { useState, useSyncExternalStore } from 'react';
import type { UpdatePolicyController, UpdateSnapshot } from './policy-controller';
const inactive: UpdateSnapshot = Object.freeze({
  checking: false,
  decision: 'allowed',
  prompt: 'allowed',
  productMounted: true,
});
let installed: UpdatePolicyController | null = null;
export function bindInstalledUpdatePolicy(controller: UpdatePolicyController): void {
  installed = controller;
}
const subscribe = (listener: () => void) => installed?.subscribe(listener) ?? (() => {});
const snapshot = () => installed?.snapshot() ?? inactive;
/** A process-scoped policy store, independent of the authentication/provider tree. */
export function useAppUpdate() {
  return { controller: installed, snapshot: useSyncExternalStore(subscribe, snapshot, snapshot) };
}

/** Retain an already-presented modal, but defer a new automatic presentation behind the gate. */
export function useUpdatePresentation(wanted: boolean): boolean {
  const { snapshot } = useAppUpdate();
  const [admitted] = useState(() => ({ current: false }));
  if (!wanted) admitted.current = false;
  else if (snapshot.prompt === 'allowed') admitted.current = true;
  return wanted && admitted.current;
}
