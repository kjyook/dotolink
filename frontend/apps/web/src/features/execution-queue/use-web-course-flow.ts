import { useEffect, useMemo, useState, useSyncExternalStore } from 'react';
import { projectAuthProblemAction } from '@pinpop/shared/auth';
import { useAuth, requestCoursePlaceLibrary } from '../auth';
import { WebCourseController, emptyWebCourseState, type WebCourseState } from './course-controller';

type Auth = ReturnType<typeof useAuth>;
type FlowRecord = {
  controller: WebCourseController;
  updateAuth: (auth: Auth) => void;
  setContext: (owner: number, available: boolean, visible: boolean, refresh: boolean) => void;
};
const records = new WeakMap<Auth['currentPrincipalEpoch'], FlowRecord>();

/** A policy surface temporarily unmounts /queue. Auth cleanup, not that unmount, owns private draft lifetime. */
function recordFor(auth: Auth): FlowRecord {
  const record = records.get(auth.currentPrincipalEpoch);
  if (record !== undefined) {
    record.updateAuth(auth);
    return record;
  }
  const current = { auth, visible: false };
  const available = () =>
    current.auth.currentAuthenticatedPrincipalEpoch() === current.auth.currentPrincipalEpoch() &&
    current.auth.state.kind === 'authenticated' &&
    !current.auth.state.account.policyAcceptanceRequired;
  const controller = new WebCourseController({
    ownerGeneration: () => current.auth.currentPrincipalEpoch(),
    isAvailable: () => current.visible && available(),
    now: Date.now,
    read: (request, signal) => current.auth.requestSavedPlaceCourse(request, signal),
    mutate: (snapshot, signal, dispatched) =>
      current.auth.mutateSavedPlaceCourse(snapshot, signal, dispatched),
    key: () => current.auth.createCourseMutationKey(),
    library: async (query, signal) => {
      const owner = current.auth.currentPrincipalEpoch();
      const owns = () =>
        !signal.aborted &&
        current.visible &&
        available() &&
        current.auth.currentPrincipalEpoch() === owner;
      const stale = { kind: 'transport', outcomeUnknown: false } as const;
      if (!owns()) return stale;
      let result = await requestCoursePlaceLibrary(query, signal);
      if (!owns()) return stale;
      if (result.kind === 'auth') {
        const action = projectAuthProblemAction(result.problem.code, 'web');
        if (action.next === 'refresh-once') {
          const recovered = await current.auth.recoverSavedPlaceLibraryAuth('refresh', owner);
          if (!owns()) return stale;
          if (recovered) result = await requestCoursePlaceLibrary(query, signal);
          if (!owns()) return stale;
        }
        if (result.kind === 'auth') current.auth.handleSavedPlaceCourseAuth(result.problem);
      }
      return result;
    },
  });
  auth.registerPrivatePrincipalCleanup(current, () => {
    current.visible = false;
    controller.dispose();
    records.delete(auth.currentPrincipalEpoch);
  });
  const created: FlowRecord = {
    controller,
    updateAuth: (nextAuth) => {
      current.auth = nextAuth;
    },
    setContext: (owner, enabled, visible, refresh) => {
      current.visible = visible;
      controller.setContext(owner, enabled, visible, refresh);
    },
  };
  records.set(auth.currentPrincipalEpoch, created);
  return created;
}

export type WebCourseFlow = Readonly<{
  controller: WebCourseController;
  state: WebCourseState;
  available: boolean;
}>;
export function useWebCourseFlow(): WebCourseFlow {
  const auth = useAuth();
  const record = recordFor(auth);
  const [initialNow] = useState(() => Date.now());
  const controller = record.controller;
  const owner = auth.currentPrincipalEpoch();
  const available =
    auth.state.kind === 'authenticated' && !auth.state.account.policyAcceptanceRequired;
  const state = useSyncExternalStore(
    controller.subscribe,
    controller.getSnapshot,
    controller.getSnapshot,
  );
  const empty = useMemo(() => emptyWebCourseState(owner, initialNow), [owner, initialNow]);
  useEffect(() => {
    const context = () => {
      record.setContext(owner, available, document.visibilityState !== 'hidden', true);
    };
    context();
    const focus = () => {
      context();
      if (document.visibilityState !== 'hidden' && available) void controller.refresh();
    };
    window.addEventListener('focus', focus);
    document.addEventListener('visibilitychange', context);
    return () => {
      window.removeEventListener('focus', focus);
      document.removeEventListener('visibilitychange', context);
      record.setContext(owner, available, false, false);
    };
  }, [record, controller, owner, available]);
  useEffect(() => {
    const leaving = (event: BeforeUnloadEvent) => {
      if (
        controller.hasUnsavedChanges() ||
        ['preparing', 'pending', 'unknown'].includes(controller.getSnapshot().operation.phase)
      ) {
        event.preventDefault();
        event.returnValue = '';
      }
    };
    window.addEventListener('beforeunload', leaving);
    return () => window.removeEventListener('beforeunload', leaving);
  }, [controller]);
  return { controller, state: state.ownerGeneration === owner ? state : empty, available };
}
