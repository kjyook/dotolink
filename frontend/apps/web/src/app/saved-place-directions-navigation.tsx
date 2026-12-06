'use client';

import {
  createContext,
  useContext,
  useEffect,
  useLayoutEffect,
  useState,
  type ReactNode,
} from 'react';
import { usePathname } from 'next/navigation';
import { useAuth } from '../features/auth';

export interface SavedPlaceDirectionsIntent {
  readonly generation: number;
  readonly cardId: string;
  readonly consumed: boolean;
}
interface NavigationContext {
  readonly principalEpoch: number | null;
  readonly foreground: boolean;
  readonly pathname: string;
}

/** App-owned memory. No router, location, storage or request side effects live here. */
export function createSavedPlaceDirectionsNavigation(current: () => NavigationContext) {
  let intent: SavedPlaceDirectionsIntent | null = null;
  let generation = 0;
  let principalEpoch: number | null = null;
  let admittedPathname: string | null = null;
  const listeners = new Set<() => void>();
  const publish = () => {
    for (const listener of listeners) listener();
  };
  const clear = () => {
    if (intent === null) return;
    intent = null;
    principalEpoch = null;
    admittedPathname = null;
    publish();
  };
  const contextChanged = () => {
    if (intent === null) return;
    const context = current();
    if (
      !context.foreground ||
      context.principalEpoch === null ||
      context.principalEpoch !== principalEpoch
    ) {
      clear();
      return;
    }
    if (context.pathname === admittedPathname) return;
    if (!intent.consumed && context.pathname === '/') {
      admittedPathname = '/'; // Intentional source-to-map transfer.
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
    admit: (cardId: string, expectedPrincipalEpoch: number | null, sourcePathname: string) => {
      const context = current();
      if (
        !context.foreground ||
        expectedPrincipalEpoch === null ||
        context.principalEpoch !== expectedPrincipalEpoch ||
        context.pathname !== sourcePathname ||
        !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(cardId)
      )
        return null;
      if (!Number.isSafeInteger(generation + 1))
        throw new RangeError('Directions generation exhausted');
      principalEpoch = expectedPrincipalEpoch;
      admittedPathname = sourcePathname;
      intent = Object.freeze({ generation: ++generation, cardId, consumed: false });
      publish();
      return generation;
    },
    take: (expectedGeneration: number) => {
      contextChanged();
      const context = current();
      if (
        intent === null ||
        intent.consumed ||
        intent.generation !== expectedGeneration ||
        context.pathname !== '/' ||
        !context.foreground ||
        context.principalEpoch !== principalEpoch
      )
        return null;
      const cardId = intent.cardId;
      admittedPathname = '/';
      intent = Object.freeze({ ...intent, consumed: true });
      publish(); // Consumption precedes requestRoute, including synchronous re-entry.
      return cardId;
    },
    contextChanged,
    clear,
  };
}
export type SavedPlaceDirectionsNavigation = ReturnType<
  typeof createSavedPlaceDirectionsNavigation
>;
const DirectionsContext = createContext<SavedPlaceDirectionsNavigation | null>(null);

export function SavedPlaceDirectionsNavigationProvider({
  children,
}: {
  readonly children: ReactNode;
}) {
  const auth = useAuth();
  const pathname = usePathname();
  const currentPrincipalEpoch = auth.currentAuthenticatedPrincipalEpoch;
  const registerCleanup = auth.registerPrivatePrincipalCleanup;
  const [lifetime] = useState(() => {
    let active = false;
    let mountEpoch = 0;
    return {
      active: () => active,
      mount: (onEnd: () => void) => {
        active = true;
        const epoch = ++mountEpoch;
        return () => {
          active = false;
          queueMicrotask(() => {
            if (epoch === mountEpoch) onEnd();
          });
        };
      },
    };
  });
  const [navigation] = useState(() =>
    createSavedPlaceDirectionsNavigation(() => ({
      principalEpoch: currentPrincipalEpoch(),
      foreground:
        lifetime.active() &&
        typeof document !== 'undefined' &&
        document.visibilityState !== 'hidden',
      pathname: typeof window === 'undefined' ? '' : window.location.pathname,
    })),
  );
  useLayoutEffect(() => lifetime.mount(navigation.clear), [lifetime, navigation]);
  useLayoutEffect(() => {
    navigation.contextChanged();
  }, [navigation, pathname, auth.state, auth.principalEpoch]);
  useEffect(() => registerCleanup(navigation, navigation.clear), [registerCleanup, navigation]);
  useEffect(() => {
    const visibility = () => navigation.contextChanged();
    const history = () => navigation.clear();
    document.addEventListener('visibilitychange', visibility);
    window.addEventListener('popstate', history);
    return () => {
      document.removeEventListener('visibilitychange', visibility);
      window.removeEventListener('popstate', history);
    };
  }, [navigation]);
  return <DirectionsContext.Provider value={navigation}>{children}</DirectionsContext.Provider>;
}

export function useSavedPlaceDirectionsNavigation() {
  const navigation = useContext(DirectionsContext);
  if (navigation === null) throw new Error('SavedPlaceDirectionsNavigationProvider is required');
  return navigation;
}
