import { useCallback, useLayoutEffect, useRef, useState } from 'react';
import {
  MAP_BASEMAP_ATTEMPT_TIMEOUT_MS,
  type MapBasemapConfigResolution,
  type MapThemeCompatibilityReason,
  type MapVisualStyleDocument,
} from '@pinpop/shared';

import { readNativeMapTilerApiKey } from './basemap-env';
import type { NativeUserApprovedThemeAssetRegistryEntry } from './native-user-approved-theme-assets';
import { loadNativeMapVisualStyle, type NativeStyleFetch } from './native-style-resource';

export interface NativeProviderStyleResource {
  readonly providerRevision: number;
  readonly style: MapVisualStyleDocument;
  readonly activeAssets: readonly NativeUserApprovedThemeAssetRegistryEntry[];
}

interface UseNativeProviderStyleInput {
  readonly resolution: MapBasemapConfigResolution;
  readonly providerRevision: number;
  readonly onStyleReady: (providerRevision: number) => void;
  readonly onStyleFailure: (
    providerRevision: number,
    compatibilityReason?: MapThemeCompatibilityReason,
  ) => void;
  readonly onAttemptTimeout: (providerRevision: number) => void;
}

interface NativeProviderStyleController {
  readonly resource: NativeProviderStyleResource | null;
  /**
   * Terminal/retry cleanup entrypoint. Abort and async-generation invalidation
   * happen synchronously before React removes the current keyed canvas.
   */
  readonly terminateAttempt: () => void;
  /** Releases request-only ownership after matching renderer acknowledgement. */
  readonly completeAttempt: () => void;
}

export interface NativeProviderAttemptLease {
  readonly signal: AbortSignal;
  readonly isCurrent: () => boolean;
  readonly terminate: () => void;
  readonly complete: () => void;
}

export type NativeProviderAttemptScheduler = (callback: () => void, delayMs: number) => () => void;

interface StartNativeProviderStyleAttemptInput {
  readonly apiKey: string;
  readonly boundMs: number;
  readonly schedule: NativeProviderAttemptScheduler;
  readonly onStyleReady: (
    style: MapVisualStyleDocument,
    activeAssets: readonly NativeUserApprovedThemeAssetRegistryEntry[],
  ) => void;
  readonly onStyleFailure: (compatibilityReason?: MapThemeCompatibilityReason) => void;
  readonly onAttemptTimeout: () => void;
  readonly transport?: NativeStyleFetch;
}

export interface NativeProviderStyleAttempt {
  readonly signal: AbortSignal;
  readonly terminate: () => void;
  readonly complete: () => void;
}

/**
 * Pure attempt-ownership primitive shared by production and Node tests. Both
 * exits abort first and then invalidate the async generation; the hook decides
 * whether the current-canvas style is also released.
 */
export function createNativeProviderAttemptLease(
  controller = new AbortController(),
): NativeProviderAttemptLease {
  let current = true;

  const close = () => {
    if (!current) {
      return;
    }

    controller.abort();
    current = false;
  };

  return {
    signal: controller.signal,
    isCurrent: () => current && !controller.signal.aborted,
    terminate: close,
    complete: close,
  };
}

/**
 * Arms the one attempt bound before invoking the loader. Since the loader calls
 * its injected/default transport synchronously up to the first await, this
 * function makes `bound armed -> fetch starts` an executable ordering contract.
 */
export function startNativeProviderStyleAttempt({
  apiKey,
  boundMs,
  schedule,
  onStyleReady,
  onStyleFailure,
  onAttemptTimeout,
  transport,
}: StartNativeProviderStyleAttemptInput): NativeProviderStyleAttempt {
  const lease = createNativeProviderAttemptLease();
  let releaseBound: (() => void) | null = null;

  const releaseAttemptBound = () => {
    releaseBound?.();
    releaseBound = null;
  };

  const close = () => {
    lease.terminate();
    releaseAttemptBound();
  };

  releaseBound = schedule(() => {
    if (!lease.isCurrent()) {
      return;
    }

    close();
    onAttemptTimeout();
  }, boundMs);

  void loadNativeMapVisualStyle(apiKey, lease.signal, transport).then((result) => {
    if (!lease.isCurrent()) {
      return;
    }

    if (result.kind === 'failed') {
      close();
      onStyleFailure(result.compatibilityReason);
      return;
    }

    onStyleReady(result.style, result.activeAssets);
  });

  return {
    signal: lease.signal,
    terminate: close,
    complete: close,
  };
}

/**
 * Owns the application side of one exact Native provider attempt. The only
 * value retained in React state is the guard-approved object used by the
 * current keyed remote canvas.
 */
export function useNativeProviderStyle({
  resolution,
  providerRevision,
  onStyleReady,
  onStyleFailure,
  onAttemptTimeout,
}: UseNativeProviderStyleInput): NativeProviderStyleController {
  const [resource, setResource] = useState<NativeProviderStyleResource | null>(null);
  const attemptRef = useRef<NativeProviderStyleAttempt | null>(null);
  const onStyleReadyRef = useRef(onStyleReady);
  const onStyleFailureRef = useRef(onStyleFailure);
  const onAttemptTimeoutRef = useRef(onAttemptTimeout);

  onStyleReadyRef.current = onStyleReady;
  onStyleFailureRef.current = onStyleFailure;
  onAttemptTimeoutRef.current = onAttemptTimeout;

  const invalidateAttempt = useCallback((releaseStyle: boolean) => {
    attemptRef.current?.terminate();
    attemptRef.current = null;

    if (releaseStyle) {
      setResource(null);
    }
  }, []);

  const terminateAttempt = useCallback(() => {
    invalidateAttempt(true);
  }, [invalidateAttempt]);

  const completeAttempt = useCallback(() => {
    invalidateAttempt(false);
  }, [invalidateAttempt]);

  useLayoutEffect(() => {
    terminateAttempt();

    if (providerRevision <= 0 || resolution.kind !== 'provider') {
      return undefined;
    }

    const apiKey = readNativeMapTilerApiKey(resolution);

    if (apiKey == null) {
      onStyleFailureRef.current(providerRevision);
      return undefined;
    }

    const attempt = startNativeProviderStyleAttempt({
      apiKey,
      boundMs: MAP_BASEMAP_ATTEMPT_TIMEOUT_MS,
      schedule: (callback, delayMs) => {
        const timer = setTimeout(callback, delayMs);
        return () => clearTimeout(timer);
      },
      onStyleReady: (style, activeAssets) => {
        setResource({
          providerRevision,
          style,
          activeAssets,
        });
        onStyleReadyRef.current(providerRevision);
      },
      onStyleFailure: (compatibilityReason) => {
        attemptRef.current = null;
        setResource(null);
        onStyleFailureRef.current(providerRevision, compatibilityReason);
      },
      onAttemptTimeout: () => {
        attemptRef.current = null;
        setResource(null);
        onAttemptTimeoutRef.current(providerRevision);
      },
    });
    attemptRef.current = attempt;

    return () => {
      if (attemptRef.current === attempt) {
        attempt.terminate();
        attemptRef.current = null;
        setResource(null);
      }
    };
  }, [invalidateAttempt, providerRevision, resolution, terminateAttempt]);

  return {
    resource,
    terminateAttempt,
    completeAttempt,
  };
}
