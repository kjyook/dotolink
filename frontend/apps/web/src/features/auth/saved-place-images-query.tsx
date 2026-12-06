'use client';
import { useOptionalAuthForPlaceImages } from './auth-provider';
import { useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import {
  PlaceImagesBatchPlan,
  placeImagesDisplayConfig,
  type PlaceImagesProjection,
  type PlaceImagesReadResult,
  type PlaceImagesDispatch,
} from '@pinpop/shared/place-images';

export interface PlaceImagesClientPort {
  readonly ownerEpoch: number | null;
  readonly ready: boolean;
  readonly currentOwner: () => number | null;
  readonly request?: (
    cardIds: readonly string[],
    signal: AbortSignal,
  ) => Promise<PlaceImagesReadResult>;
}
interface Props {
  readonly cardIds: readonly string[];
  readonly generation: unknown;
  readonly ownerEpoch?: number;
  readonly active?: boolean;
  readonly port?: PlaceImagesClientPort;
  readonly children: (images: PlaceImagesProjection) => ReactNode;
}
const EMPTY: PlaceImagesProjection = Object.freeze({});

export function SavedPlaceImagesQuery({
  cardIds,
  generation,
  ownerEpoch,
  active = true,
  port: supplied,
  children,
}: Props) {
  const auth = useImageAuth();
  const port = supplied ?? auth;
  const config = displayConfig();
  const epoch = ownerEpoch ?? port?.ownerEpoch ?? null;
  const [foreground, setForeground] = useState(isForeground);
  useEffect(() => subscribeForeground(setForeground), []);
  const scope = useMemo(
    () => ({ plan: new PlaceImagesBatchPlan(), epoch, generation, origin: config.origin }),
    [epoch, generation, config.origin],
  );
  const live = useRef({ scope, port, active, enabled: config.enabled, origin: config.origin });
  useLayoutEffect(() => {
    live.current = { scope, port, active, enabled: config.enabled, origin: config.origin };
  }, [scope, port, active, config.enabled, config.origin]);
  const ids = useRef(cardIds);
  useLayoutEffect(() => {
    ids.current = cardIds;
  }, [cardIds]);
  const [shown, setShown] = useState<{ scope: typeof scope; images: PlaceImagesProjection } | null>(
    null,
  );
  const engine = useRef<{ scope: typeof scope; wake: () => void } | null>(null);
  const ready =
    config.enabled &&
    config.origin !== null &&
    active &&
    foreground &&
    port?.ready === true &&
    epoch !== null &&
    port.ownerEpoch === epoch;

  useEffect(() => {
    if (!ready) return;
    let ended = false,
      running = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    let flight: { controller: AbortController; dispatch: PlaceImagesDispatch } | null = null;
    const current = () =>
      !ended &&
      live.current.scope === scope &&
      live.current.active &&
      live.current.enabled &&
      live.current.origin !== null &&
      isForeground() &&
      live.current.port?.ready === true &&
      live.current.port.currentOwner() === scope.epoch;
    const publish = () => {
      if (current()) setShown({ scope, images: scope.plan.snapshot() });
    };
    const pump = async () => {
      if (!current() || running) return;
      clearTimeout(timer);
      const dispatch = scope.plan.take(Date.now());
      if (dispatch === null) {
        const delay = scope.plan.delay(Date.now());
        if (delay !== null) timer = setTimeout(() => void pump(), delay);
        return;
      }
      running = true;
      const controller = new AbortController();
      flight = { controller, dispatch };
      let finish!: (result: PlaceImagesReadResult) => void;
      const deadline = new Promise<PlaceImagesReadResult>((resolve) => {
        finish = resolve;
      });
      const expire = () => {
        controller.abort();
        finish({ kind: 'unavailable' });
      };
      const timeout = setTimeout(expire, dispatch.deadlineMs);
      const cancel = () => finish({ kind: 'unavailable' });
      controller.signal.addEventListener('abort', cancel, { once: true });
      try {
        const request = live.current.port?.request;
        const result = await Promise.race([
          Promise.resolve()
            .then(() =>
              current() && !controller.signal.aborted && request !== undefined
                ? request(dispatch.cardIds, controller.signal)
                : ({ kind: 'unavailable' } as const),
            )
            .catch(() => ({ kind: 'unavailable' }) as const),
          deadline,
        ]);
        if (current()) {
          scope.plan.settle(dispatch, result, Date.now());
          publish();
        } else scope.plan.cancel(dispatch, Date.now());
      } finally {
        clearTimeout(timeout);
        controller.signal.removeEventListener('abort', cancel);
        controller.abort();
        flight = null;
        running = false;
        if (current()) void pump();
      }
    };
    engine.current = { scope, wake: () => void pump() };
    try {
      scope.plan.add(ids.current);
    } catch {
      /* Invalid local identity stays on fallback. */
    }
    publish();
    void pump();
    return () => {
      ended = true;
      clearTimeout(timer);
      if (flight !== null) {
        scope.plan.cancel(flight.dispatch, Date.now());
        flight.controller.abort();
      }
      if (engine.current?.scope === scope) engine.current = null;
    };
  }, [scope, ready]);

  const cardKey = cardIds.join(',');
  useEffect(() => {
    try {
      scope.plan.add(ids.current);
    } catch {
      return;
    }
    if (engine.current?.scope === scope) engine.current.wake();
  }, [cardKey, scope]);
  const visible =
    ready && isForeground() && port?.currentOwner() === epoch && shown?.scope === scope;
  return children(visible ? shown.images : EMPTY);
}

const displayConfig = () =>
  placeImagesDisplayConfig(
    process.env.NEXT_PUBLIC_PINPOP_PLACE_IMAGES_ENABLED,
    process.env.NEXT_PUBLIC_PINPOP_PLACE_IMAGES_PUBLIC_ORIGIN,
  );
const isForeground = () => typeof document === 'undefined' || document.visibilityState !== 'hidden';
function subscribeForeground(update: (active: boolean) => void) {
  const changed = () => update(isForeground());
  document.addEventListener('visibilitychange', changed);
  return () => document.removeEventListener('visibilitychange', changed);
}
function useImageAuth(): PlaceImagesClientPort | null {
  const auth = useOptionalAuthForPlaceImages();
  return auth === null
    ? null
    : {
        ownerEpoch: auth.principalEpoch,
        ready: auth.state.kind === 'authenticated' && !auth.state.account.policyAcceptanceRequired,
        currentOwner: auth.currentAuthenticatedPrincipalEpoch,
        request: auth.requestSavedPlaceImages,
      };
}
