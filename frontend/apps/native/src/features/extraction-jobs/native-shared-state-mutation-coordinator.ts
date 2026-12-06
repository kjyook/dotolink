let nativeSharedStateMutationTail: Promise<void> = Promise.resolve();

/**
 * Serializes every JS-initiated mutation of the shared iOS installation vault.
 * The native lock protects individual calls; this queue also preserves order
 * across the notification and share-grant hooks while calls cross the bridge.
 */
export function enqueueNativeSharedStateMutation<T>(operation: () => Promise<T>): Promise<T> {
  const result = nativeSharedStateMutationTail.catch(() => undefined).then(operation);
  nativeSharedStateMutationTail = result.then(
    () => undefined,
    () => undefined,
  );
  return result;
}

export function assertNativeMutationActive(signal: AbortSignal): void {
  if (signal.aborted) throw new Error('Native registration cancelled');
}

/** Only bridge transactions hold the shared queue, never APNs or HTTP waits.
 * Once a bridge write starts, await its real completion even after cancellation:
 * releasing the queue early would let that write land after logout's clear.
 */
export function withNativeSharedStateTransactions<T extends object>(module: T, signal: AbortSignal): T {
  return new Proxy(module, {
    get(target, key, receiver) {
      const method = Reflect.get(target, key, receiver);
      if (typeof method !== 'function') return method;
      return (...args: unknown[]) => enqueueNativeSharedStateMutation(async () => {
        assertNativeMutationActive(signal);
        const pending = method.apply(target, args);
        // Read-only bridge calls cannot resurrect cleared state; cancellation
        // may release them. Writes/prepare/commit must actually settle first.
        const value = typeof key === 'string' && key.startsWith('read')
          ? await awaitNativeRegistration(pending, signal)
          : await pending;
        assertNativeMutationActive(signal);
        return value;
      });
    },
  });
}

export function awaitNativeRegistration<T>(pending: Promise<T>, signal: AbortSignal): Promise<T> {
  return new Promise((resolve, reject) => {
    const cancel = () => reject(new Error('Native registration cancelled'));
    pending.then(value => {
      signal.removeEventListener('abort', cancel);
      if (signal.aborted) cancel(); else resolve(value);
    }, error => { signal.removeEventListener('abort', cancel); reject(error); });
    if (signal.aborted) cancel();
    else signal.addEventListener('abort', cancel, { once: true });
  });
}

export function waitForNativeRegistrationRetry(delayMs: number, signal: AbortSignal): Promise<void> {
  return new Promise((resolve, reject) => {
    if (signal.aborted) { reject(new Error('Native registration cancelled')); return; }
    const cancel = () => { clearTimeout(timer); reject(new Error('Native registration cancelled')); };
    const timer = setTimeout(() => { signal.removeEventListener('abort', cancel); resolve(); }, delayMs);
    signal.addEventListener('abort', cancel, { once: true });
  });
}
