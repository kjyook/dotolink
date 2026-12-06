import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { BackHandler } from 'react-native';
import {
  NativeAuthSurface, NativeAuthLoadingScreen, useNativeAuth,
  type NativeAuthPresentationGeneration,
} from '../features/auth';

/** Keep root/share intake alive; a signed-out session never inherits an earlier entry grant. */
export function NativeAuthEntry({
  enabled, presentationGeneration, onAuthenticationRequired, onSessionReady, children,
}: {
  readonly enabled: boolean;
  readonly presentationGeneration: NativeAuthPresentationGeneration | null;
  readonly onAuthenticationRequired: () => void;
  readonly onSessionReady: () => void;
  readonly children: ReactNode;
}) {
  const auth = useNativeAuth();
  const [complete, setComplete] = useState(false);
  const requested = useRef(false);
  const boundGeneration = useRef(presentationGeneration);
  const recoveringHandoff = useRef(false);
  const resumingHandoff = recoveringHandoff.current || auth.state.phase === 'login-recovery';
  const ready = auth.state.phase === 'authenticated' && auth.residualRecovery == null;
  const restoring = auth.state.phase === 'bootstrapping' || auth.state.phase === 'refreshing';
  const denied = auth.residualRecovery != null || [
    'anonymous', 'policy-required', 'signup-policy-required', 'deletion-pending',
    'terminal-error', 'storage-unavailable',
  ].includes(auth.state.phase);
  const blocking = enabled && (!complete || denied);

  useLayoutEffect(() => {
    if (!enabled) return;
    if (ready) {
      if (!complete) onSessionReady();
      setComplete(true);
      requested.current = false;
      recoveringHandoff.current = false;
      boundGeneration.current = presentationGeneration;
      return;
    }
    if (!blocking) return; // A warm refresh or account operation retains its current owner.
    if (complete) setComplete(false);
    if (auth.state.phase === 'login-recovery') recoveringHandoff.current = true;
    else if (auth.state.phase === 'anonymous') recoveringHandoff.current = false;
    // A new incoming share can replace a pending presentation. Bind its current continuation.
    if (boundGeneration.current !== null && presentationGeneration === null)
      requested.current = false;
    boundGeneration.current = presentationGeneration;
    if (!restoring && !recoveringHandoff.current && !requested.current) {
      requested.current = true;
      onAuthenticationRequired();
    }
  }, [enabled, ready, complete, blocking, restoring, auth.state.phase, presentationGeneration,
      onAuthenticationRequired, onSessionReady]);

  useEffect(() => {
    if (!blocking) return;
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => true);
    return () => subscription.remove();
  }, [blocking]);

  if (!blocking) return children;
  if (ready || (!restoring && !resumingHandoff && presentationGeneration === null))
    return <NativeAuthLoadingScreen />;
  return <NativeAuthSurface presentationGeneration={presentationGeneration} closeDisabled />;
}
