'use client';

import { createContext, useContext, useLayoutEffect, useRef } from 'react';

export const PrimaryNavigationPresentation = createContext<
  (owner: object, hidden: boolean) => void
>(() => undefined);

/** UI-only ownership; cleanup cannot release a different surface's reservation. */
export function usePrimaryNavigationHidden(hidden: boolean) {
  const update = useContext(PrimaryNavigationPresentation);
  const owner = useRef<object>({});
  useLayoutEffect(() => {
    const token = owner.current;
    update(token, hidden);
    return () => update(token, false);
  }, [hidden, update]);
}
