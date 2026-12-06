import { useCallback, useEffect, useRef, useState, type ReactNode } from 'react';
import { AppState } from 'react-native';
import type { ViewState } from '@maplibre/maplibre-react-native';
import type { RegionalMode } from './recipe';
import { createArtHistory, type ArtHistory, type ArtStatus } from './raster-pack';
import { ART_REGIONS, artRegionCandidates, type ArtRegionId } from './regions';
import type { RegionalFailure, RegionalStatus } from './lifecycle';
import { createRegionalRetryBudget } from './lifecycle';

export interface RegionalPilotInput {
  readonly mode: RegionalMode;
  readonly retry: number;
  readonly retryBudget: ReturnType<typeof createRegionalRetryBudget>;
  readonly onStatus?: (status: RegionalStatus) => void;
  readonly onArtStatus?: (status: ArtStatus) => void;
  readonly cameraIntent?: {
    readonly id: number;
    readonly center: [number, number];
    readonly zoom: number;
  };
}
export interface RegionalFrame {
  readonly epoch: number;
  readonly artRevision: number;
  readonly mode: RegionalMode;
  readonly blocked: RegionalFailure | null;
  readonly artBlocked?: boolean;
  readonly activeArtRegion?: ArtRegionId | null;
  readonly artHistory?: ArtHistory;
  readonly onArtStatus?: (status: ArtStatus, region?: ArtRegionId) => void;
  readonly onArtFailure?: (region?: ArtRegionId) => void;
  readonly initialView?: ViewState;
  readonly cameraIntentId: number;
  readonly onCameraIntent: (id: number) => void;
  readonly attachView: (read: (() => Promise<ViewState>) | null) => void;
  readonly onIdle: (view: ViewState) => void;
  readonly onFailure: (reason: RegionalFailure) => void;
  readonly onStyleReload: () => void;
}
let nextEpoch = 1_000_000_000;

/** A fresh native instance gets fresh core AND optional registration gates.
 * Only the already guarded request-local style is reused. Private view state
 * lives in this component; it never enters diagnostics or persistence.
 */
export function RegionalSession({
  pilot,
  children,
}: {
  readonly pilot: RegionalPilotInput;
  readonly children: (frame: RegionalFrame) => ReactNode;
}) {
  const reader = useRef<(() => Promise<ViewState>) | null>(null);
  const lastView = useRef<ViewState | undefined>(undefined);
  const appliedIntent = useRef(0);
  const idleIntent = useRef(0);
  const blocked = useRef<RegionalFailure | null>(null);
  const sequence = useRef(0);
  const artBlocked = useRef(false);
  const activeRegion = useRef<ArtRegionId | null>('seongsu');
  const artHistory = useRef(createArtHistory());
  const handledRetry = useRef(pilot.retry);
  const requestedRegion = useRef<ArtRegionId | null>(null);
  const requestedRetry = useRef(pilot.retry);
  const [foreground, setForeground] = useState(AppState.currentState === 'active');
  const foregroundRef = useRef(foreground);
  foregroundRef.current = foreground;
  const [appStateRevision, setAppStateRevision] = useState(0);
  const [frame, setFrame] = useState(() => ({
    cameraIntentId: 0,
    epoch: nextEpoch++,
    artRevision: 0,
    mode: (foreground ? pilot.mode : (pilot.mode === 'geometry' || pilot.mode === 'illustrated' ? 'geometry' : 'baseline')) as RegionalMode,
    blocked: null as RegionalFailure | null,
    artBlocked: false,
    activeArtRegion: activeRegion.current,
    initialView: undefined as ViewState | undefined,
  }));
  const activeEpoch = useRef(frame.epoch);
  activeEpoch.current = frame.epoch;
  const activeArtRevision = useRef(frame.artRevision);
  activeArtRevision.current = frame.artRevision;
  const previousInput = useRef({
    mode: pilot.mode,
    foreground,
    appStateRevision,
  });
  const pilotMode = useRef(pilot.mode);
  pilotMode.current = pilot.mode;
  const desired = useRef(pilot.mode);
  desired.current = foreground ? pilot.mode : (pilot.mode === 'geometry' || pilot.mode === 'illustrated' ? 'geometry' : 'baseline');
  const replace = useCallback(async (cameraSource: 'current' | 'idle' = 'current') => {
    const token = ++sequence.current;
    const capturedIntentId = appliedIntent.current;
    let cameraIntentId = idleIntent.current;
    let view = lastView.current;
    let timeout: ReturnType<typeof setTimeout> | undefined;
    try {
      // A failed or reloading native map may already have lost its camera.
      // Android cannot turn that getter's null dereference into a JS rejection.
      const capturedView = cameraSource === 'current' && !blocked.current && foregroundRef.current
        ? await Promise.race([
            reader.current?.() ?? Promise.resolve(undefined),
            new Promise<undefined>((resolve) => {
              timeout = setTimeout(() => resolve(undefined), 250);
            }),
          ])
        : undefined;
      if (capturedView !== undefined) {
        view = capturedView;
        cameraIntentId = capturedIntentId;
      }
    } catch {
      /* Retain last idle camera. */
    } finally {
      if (timeout) clearTimeout(timeout);
    }
    if (token !== sequence.current) return;
    setFrame((current) => ({
      cameraIntentId: view === undefined ? current.cameraIntentId : cameraIntentId,
      epoch: nextEpoch++,
      artRevision: current.artRevision + 1,
      mode: desired.current,
      blocked: blocked.current,
      artBlocked: artBlocked.current,
      activeArtRegion: activeRegion.current,
      initialView: view ?? current.initialView,
    }));
  }, []);
  useEffect(() => {
    const previous = previousInput.current;
    if (
      previous.mode === pilot.mode &&
      previous.foreground === foreground &&
      previous.appStateRevision === appStateRevision
    )
      return;
    previousInput.current = { mode: pilot.mode, foreground, appStateRevision };
    // Geometry and artwork share the exact provider style. Only the optional
    // decoration changes; camera, native instance and core gates stay mounted.
    if (
      !frame.blocked &&
      [previous.mode, pilot.mode, frame.mode].every(
        (mode) => mode === 'geometry' || mode === 'illustrated',
      )
    ) {
      setFrame((current) => ({
        ...current,
        mode: foreground ? pilot.mode : 'geometry',
        artBlocked: artBlocked.current,
        artRevision: current.artRevision + (previous.mode !== pilot.mode ? 1 : 0),
      }));
      return;
    }
    void replace();
  }, [pilot.mode, foreground, appStateRevision, replace]);
  useEffect(() => {
    if (handledRetry.current === pilot.retry) return;
    const history = artHistory.current;
    if (requestedRetry.current !== pilot.retry) {
      requestedRetry.current = pilot.retry; requestedRegion.current = activeRegion.current;
    }
    let retired = false;
    const resume = () => {
      if (retired || handledRetry.current === pilot.retry) return;
      if (!foreground || !foregroundRef.current || activeEpoch.current < 0) return;
      // Keep the user's sole request pending while the uncancellable native
      // probe owns its slot. Only its actual callback can make retry safe.
      if (artBlocked.current && history.probe.id !== null) return;
      if (artBlocked.current && !blocked.current && desired.current !== 'illustrated') return;
      if (!blocked.current && requestedRegion.current !== activeRegion.current) return;
      handledRetry.current = pilot.retry;
      history.probe.listeners.delete(resume);
      const replaceProvider = blocked.current !== null;
      if (!(replaceProvider || artBlocked.current) || !pilot.retryBudget.consume()) return;
      blocked.current = null;
      artBlocked.current = false;
      const region = activeRegion.current;
      const candidates = lastView.current ? artRegionCandidates(lastView.current.bounds) : [];
      const retryRegions = candidates.some((r) => r.id === region)
        ? candidates.map((r) => r.id) : region ? [region] : [];
      for (const id of retryRegions) {
        history.ready.delete(id); history.failed.delete(id); history.packs.delete(id); history.reasons.delete(id);
      }
      // Retired local-page consumers retain their test compatibility, without
      // clearing any ready pack or failure belonging to another CDN region.
      for (const key of [...history.failed]) {
        if (!ART_REGIONS.some((r) => r.id === key)) history.failed.delete(key);
      }
      if (replaceProvider) void replace('idle');
      else setFrame((current) => ({
        ...current, artBlocked: false, artRevision: current.artRevision + 1,
      }));
    };
    history.probe.listeners.add(resume);
    resume();
    // Mode/background changes detach the listener, but the unhandled request
    // survives and resumes when artwork is enabled in the foreground again.
    return () => {
      retired = true;
      history.probe.listeners.delete(resume);
    };
  }, [pilot.retry, pilot.retryBudget, pilot.mode, foreground, appStateRevision, frame.activeArtRegion, replace]);
  useEffect(() => {
    const changed = (state: typeof AppState.currentState) => {
      foregroundRef.current = state === 'active';
      if (state !== 'active') {
        // Immediately invalidate async camera/registration work.
        sequence.current++;
        const presentation = pilotMode.current === 'geometry' || pilotMode.current === 'illustrated';
        desired.current = presentation ? 'geometry' : 'baseline';
        setFrame((current) => ({
          ...current,
          epoch: presentation ? current.epoch : nextEpoch++,
          artRevision: current.artRevision + 1,
          mode: presentation ? 'geometry' : 'baseline',
          cameraIntentId: idleIntent.current,
          initialView: lastView.current ?? current.initialView,
        }));
      }
      setForeground(state === 'active');
      // A batched inactive→active pair can leave the boolean unchanged while
      // the synchronous background cleanup has already selected baseline.
      setAppStateRevision((revision) => revision + 1);
    };
    const subscription = AppState.addEventListener('change', changed);
    // RN updates currentState independently; reconcile the render→effect gap.
    if ((AppState.currentState === 'active') !== foreground) changed(AppState.currentState);
    return () => {
      sequence.current++;
      activeEpoch.current = -1;
      subscription.remove();
    };
  }, []);
  const onFailure = useCallback(
    (reason: RegionalFailure) => {
      if (blocked.current) return;
      blocked.current = reason;
      void replace('idle');
    },
    [replace],
  );
  useEffect(() => {
    if (frame.mode === 'baseline') pilot.onStatus?.({ phase: 'OFF', reason: null });
    else if (frame.blocked) pilot.onStatus?.({ phase: 'FALLBACK', reason: frame.blocked });
    else if (frame.mode === 'geometry' || frame.mode === 'illustrated')
      pilot.onStatus?.({ phase: 'ACTIVE', reason: null });
  }, [frame.mode, frame.blocked, pilot.onStatus]);
  return children({
    ...frame,
    artHistory: artHistory.current,
    attachView: (read) => {
      if (frame.epoch === activeEpoch.current) reader.current = read;
    },
    onIdle: (view) => {
      if (frame.epoch === activeEpoch.current) {
        lastView.current = view;
        idleIntent.current = appliedIntent.current;
        const candidates = artRegionCandidates(view.bounds);
        const usable = candidates.filter((r) => !artHistory.current.failed.has(r.id));
        const region = (usable.find((r) => artHistory.current.ready.has(r.id) &&
          artHistory.current.packs.has(r.id)) ?? usable[0] ?? candidates[0])?.id ?? null;
        const failed = candidates.length > 0 && usable.length === 0;
        if (region !== activeRegion.current || failed !== artBlocked.current) {
          activeRegion.current = region;
          artBlocked.current = failed;
          setFrame((current) => ({ ...current, activeArtRegion: region, artBlocked: artBlocked.current }));
        }
      }
    },
    onCameraIntent: (id) => {
      if (frame.epoch === activeEpoch.current) appliedIntent.current = id;
    },
    onFailure: (reason) => {
      if (frame.epoch === activeEpoch.current) onFailure(reason);
    },
    onArtStatus: (status, region) => {
      if (frame.epoch !== activeEpoch.current || frame.artRevision !== activeArtRevision.current ||
          frame.mode !== 'illustrated' || status === 'preparing') return;
      const history = artHistory.current;
      const candidates = lastView.current ? artRegionCandidates(lastView.current.bounds) : [];
      if (region && lastView.current && !candidates.some((r) => r.id === region)) return;
      if (status === 'mounted' && (!region || history.failed.has(region))) return;
      if (status === 'fallback' && candidates.some((r) => !history.failed.has(r.id) &&
          history.ready.has(r.id) && history.packs.has(r.id))) return;
      const next = status === 'off' ? null : region ?? activeRegion.current;
      const failed = status === 'fallback';
      if (failed && next) history.failed.add(next);
      if (next === activeRegion.current && failed === artBlocked.current) return;
      activeRegion.current = next;
      artBlocked.current = failed;
      setFrame((current) => ({ ...current, activeArtRegion: next, artBlocked: failed }));
    },
    onArtFailure: (region = activeRegion.current ?? undefined) => {
      if (
        frame.epoch !== activeEpoch.current ||
        frame.artRevision !== activeArtRevision.current ||
        frame.mode !== 'illustrated' || artBlocked.current ||
        (region !== undefined && region !== activeRegion.current)
      ) return;
      artBlocked.current = true;
      if (region) artHistory.current.failed.add(region);
      setFrame((current) => ({ ...current, artBlocked: true }));
    },
    onStyleReload: () => {
      if (frame.epoch === activeEpoch.current) void replace('idle');
    },
  });
}
