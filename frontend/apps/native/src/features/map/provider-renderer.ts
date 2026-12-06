import type { NativeProviderRendererFailure } from './provider-map-model';

export interface NativeProviderRendererHandlers {
  readonly onProviderReady: () => void;
  readonly onProviderFailure: (reason: NativeProviderRendererFailure) => void;
}

export interface NativeProviderRendererBinding {
  /**
   * The canvas calls this only after MapLibre loaded the provider style, the
   * collision probe proved every active V3 ID absent, bundled Images were
   * committed and MapLibre fully rendered the themed map with the PinPop
   * overlay. `onDidFinishLoadingStyle` is deliberately not a ready signal.
   */
  readonly onProviderRendererReady: () => void;
  /**
   * R25: the only renderer failure event MLRN 11.3.6 exposes. Its payload is
   * empty, so nothing is read from it and only the closed code leaves here.
   */
  readonly onDidFailLoadingMap: () => void;
  readonly dispose: () => void;
}

/**
 * Owns every provider-mode renderer decision for Native: that a session emits at
 * most one terminal outcome, that `ready` is reflected once per renderer
 * revision and suppressed once a failure won, and that callbacks arriving after
 * disposal are dropped. `LocalMapCanvas` binds these exact handlers to the
 * MapLibre `Map`, so the renderer double that drives them in tests exercises the
 * production path rather than a copy of it.
 */
export function createNativeProviderRenderer(
  handlers: NativeProviderRendererHandlers,
): NativeProviderRendererBinding {
  let terminal = false;
  let disposed = false;

  return {
    onProviderRendererReady: () => {
      if (disposed || terminal) {
        return;
      }

      // Ready is terminal for this revision. That collapses duplicate ready
      // signals (R33) and, unlike Web, also means a late `onDidFailLoadingMap`
      // after ready is ignored: R17/R25 scope the Native failure signal to the
      // initial load, and post-ready degradation has no detection path here.
      terminal = true;
      handlers.onProviderReady();
    },
    onDidFailLoadingMap: () => {
      if (disposed || terminal) {
        return;
      }

      terminal = true;
      handlers.onProviderFailure('STYLE_LOAD_FAILED');
    },
    dispose: () => {
      disposed = true;
    },
  };
}
