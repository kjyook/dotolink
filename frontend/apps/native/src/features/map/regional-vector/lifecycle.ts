export type RegionalFailure =
  | 'ASSET_INVALID'
  | 'IMAGE_REGISTRATION'
  | 'CAPABILITY_MISSING'
  | 'NAMESPACE_COLLISION'
  | 'TIMEOUT'
  | 'DETAIL_INVALID';
export type RegionalStatus = Readonly<{
  phase: 'OFF' | 'PREPARING' | 'ACTIVE' | 'FALLBACK';
  reason: RegionalFailure | null;
  details?: Readonly<{ plants: number; roofs: number; landscape: number }>;
}>;
export const REGIONAL_TIMEOUT_MS = 3000;

/** One actual native decode/registration batch per epoch; late callbacks are inert. */
export function createRegionalRegistration(options: {
  id: string;
  count: number;
  ready: () => void;
  fail: (reason: RegionalFailure) => void;
  schedule?: (callback: () => void, delay: number) => ReturnType<typeof setTimeout>;
  cancel?: (timer: ReturnType<typeof setTimeout>) => void;
}) {
  let terminal = false;
  const cancel = options.cancel ?? clearTimeout;
  const fail = (reason: RegionalFailure) => {
    if (terminal) return;
    terminal = true;
    cancel(timer);
    options.fail(reason);
  };
  const timer = (options.schedule ?? setTimeout)(() => fail('TIMEOUT'), REGIONAL_TIMEOUT_MS);
  return {
    receive(event: unknown) {
      if (terminal || !event || typeof event !== 'object') return;
      const value = event as Record<string, unknown>;
      // Events from a retired renderer cannot fail or activate the new epoch.
      if (value.registrationId !== options.id) return;
      if (value.status !== 'ready' || value.requestedImageCount !== options.count) {
        fail('IMAGE_REGISTRATION');
        return;
      }
      terminal = true;
      cancel(timer);
      options.ready();
    },
    missing() {
      fail('IMAGE_REGISTRATION');
    },
    dispose() {
      terminal = true;
      cancel(timer);
    },
  };
}

export function createRegionalRetryBudget() {
  let consumed = false;
  return {
    consume() {
      if (consumed) return false;
      consumed = true;
      return true;
    },
  };
}
