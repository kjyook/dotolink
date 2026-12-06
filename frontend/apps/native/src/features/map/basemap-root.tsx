import { useLayoutEffect, useState, type ComponentType } from 'react';

import { acquireMapTilerBootstrap } from './basemap-bootstrap';

/**
 * R34 root owner. `registerRootComponent` returns nothing to hang a teardown
 * on, so the root component itself owns the bootstrap transform: React Native
 * unmounts the whole tree when the native surface stops, which is what gives
 * the disposer a production caller.
 *
 * The factory is pure — creating the component registers nothing — because a
 * React render must stay free of native side effects. Ownership is acquired in
 * a layout effect, which runs synchronously at commit and whose cleanup runs
 * synchronously at unmount, keeping acquire and release symmetric.
 *
 * Children are gated behind that effect on purpose. Registering in an effect
 * while already rendering the app would let the MapLibre `Map` mount first on a
 * remount, since the transform is re-registered per root and `index.ts` is not
 * re-evaluated inside the same JS runtime. Gating costs one commit and applies
 * to every configuration, including the repository default, so the local canvas
 * mounts exactly as before.
 *
 * This does not make cleanup guaranteed: a force-stop, OOM kill or crash ends
 * the process without running JS cleanup at all. The disposer is a tidy
 * teardown for the reachable path, not a guarantee.
 */
export function createBasemapRoot(BaseApp: ComponentType): ComponentType {
  return function BasemapRoot() {
    const [transportOwned, setTransportOwned] = useState(false);

    useLayoutEffect(() => {
      const release = acquireMapTilerBootstrap();

      setTransportOwned(true);

      return release;
    }, []);

    return transportOwned ? <BaseApp /> : null;
  };
}
