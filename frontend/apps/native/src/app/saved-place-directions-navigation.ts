export interface NativeSavedPlaceDirectionsIntent {
  readonly generation: number;
  readonly cardId: string;
  readonly consumed: boolean;
}
interface DirectionsContext {
  readonly principalEpoch: number | null;
  readonly foreground: boolean;
  readonly rootActive: boolean;
  readonly route: string;
}
/** Root-owned handoff remains live after the accepted detail's intentional close. */
export function createNativeSavedPlaceDirectionsNavigation(current: () => DirectionsContext) {
  let intent: NativeSavedPlaceDirectionsIntent | null = null;
  let generation = 0;
  let epoch: number | null = null;
  let admittedRoute: string | null = null;
  const listeners = new Set<() => void>();
  const publish = () => {
    for (const listener of listeners) listener();
  };
  const clear = () => {
    if (intent === null) return;
    intent = null;
    epoch = null;
    admittedRoute = null;
    publish();
  };
  const contextChanged = () => {
    if (intent === null) return;
    const context = current();
    if (
      !context.rootActive ||
      !context.foreground ||
      context.principalEpoch === null ||
      context.principalEpoch !== epoch
    ) {
      clear();
      return;
    }
    if (context.route === admittedRoute) return;
    if (!intent.consumed && context.route === 'map') {
      admittedRoute = 'map';
      return;
    }
    clear();
  };
  return {
    snapshot: () => intent,
    subscribe: (listener: () => void) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    admit: (cardId: string, expectedPrincipalEpoch: number) => {
      const context = current();
      if (
        !context.rootActive ||
        !context.foreground ||
        context.principalEpoch !== expectedPrincipalEpoch ||
        !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(cardId)
      )
        return null;
      if (!Number.isSafeInteger(generation + 1))
        throw new RangeError('Directions generation exhausted');
      epoch = expectedPrincipalEpoch;
      admittedRoute = context.route;
      intent = Object.freeze({ generation: ++generation, cardId, consumed: false });
      publish();
      return generation;
    },
    take: (expectedGeneration: number) => {
      contextChanged();
      if (
        intent === null ||
        intent.consumed ||
        intent.generation !== expectedGeneration ||
        current().route !== 'map'
      )
        return null;
      const cardId = intent.cardId;
      admittedRoute = 'map';
      intent = Object.freeze({ ...intent, consumed: true });
      publish();
      return cardId;
    },
    contextChanged,
    clear,
  };
}
