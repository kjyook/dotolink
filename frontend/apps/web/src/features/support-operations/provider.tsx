'use client';
import {
  createContext,
  useContext,
  useEffect,
  useLayoutEffect,
  useState,
  useSyncExternalStore,
  type ReactNode,
} from 'react';
import { useAuth } from '../auth';
import { WebOperatorSession } from './session';
type Session = ReturnType<WebOperatorSession['snapshot']> & Readonly<{ retry(): void }>;
const Context = createContext<Session | null>(null);
export function SupportOperationsSessionProvider({
  children,
  visible,
}: {
  readonly children: ReactNode;
  readonly visible: boolean;
}) {
  const auth = useAuth();
  const port = auth.communication;
  const ready =
    auth.state.kind === 'authenticated' &&
    !auth.state.account.policyAcceptanceRequired &&
    !auth.pendingLoginTutorial;
  const [session] = useState(() => new WebOperatorSession());
  const state = useSyncExternalStore(session.subscribe, session.snapshot, session.snapshot);
  const [cleanupOwner] = useState<object>(() => ({}));
  useEffect(() => () => session.clear(), [session]);
  useLayoutEffect(
    () => port?.registerCleanup(cleanupOwner, session.clear),
    [cleanupOwner, port, session],
  );
  useLayoutEffect(() => {
    session.setContext(port ?? null, ready, visible, document.visibilityState === 'visible');
  }, [auth.principalEpoch, port, ready, session, visible]);
  useEffect(() => {
    const synchronize = () => {
      session.setContext(port ?? null, ready, visible, document.visibilityState === 'visible');
      session.refresh();
    };
    const beforeUnload = (event: BeforeUnloadEvent) => {
      if (session.shouldWarn()) {
        event.preventDefault();
        event.returnValue = '';
      }
    };
    window.addEventListener('focus', synchronize);
    document.addEventListener('visibilitychange', synchronize);
    window.addEventListener('beforeunload', beforeUnload);
    return () => {
      window.removeEventListener('focus', synchronize);
      document.removeEventListener('visibilitychange', synchronize);
      window.removeEventListener('beforeunload', beforeUnload);
    };
  }, [port, ready, session, visible]);
  return <Context.Provider value={{ ...state, retry: session.retry }}>{children}</Context.Provider>;
}
export function useSupportOperationsSession() {
  const session = useContext(Context);
  if (!session) throw new Error('Operator session is not composed');
  return session;
}
