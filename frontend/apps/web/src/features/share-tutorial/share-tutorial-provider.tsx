'use client';

import { createContext, useCallback, useContext, useRef, useState, type ReactNode } from 'react';
import { useRouter } from 'next/navigation';
import { ShareTutorialScreen, type ShareTutorialOrigin } from './share-tutorial-screen';

interface TutorialContextValue {
  readonly openTutorial: (origin: Exclude<ShareTutorialOrigin, 'POST_LOGIN'>) => void;
}
const TutorialContext = createContext<TutorialContextValue | null>(null);
const target = (origin: ShareTutorialOrigin) =>
  origin === 'MANUAL_MY_PAGE' ? '/me' : origin === 'MANUAL_ARCHIVE' ? '/archive' : '/';

export function ShareTutorialProvider({ children }: { readonly children: ReactNode }) {
  const router = useRouter();
  const [origin, setOrigin] = useState<Exclude<ShareTutorialOrigin, 'POST_LOGIN'> | null>(null);
  const restoreFocusRef = useRef<HTMLElement | null>(null);
  const openTutorial = useCallback((next: Exclude<ShareTutorialOrigin, 'POST_LOGIN'>) => {
    restoreFocusRef.current =
      document.activeElement instanceof HTMLElement ? document.activeElement : null;
    setOrigin(next);
  }, []);
  const close = useCallback(() => {
    if (origin === null) return;
    const destination = target(origin);
    const restoreFocus = restoreFocusRef.current;
    const restoreSelector = `[data-share-tutorial-entry="${origin}"]`;
    restoreFocusRef.current = null;
    setOrigin(null);
    router.replace(destination);
    window.requestAnimationFrame(() => {
      const fallback = document.querySelector<HTMLElement>(restoreSelector);
      if (restoreFocus?.isConnected) restoreFocus.focus();
      else fallback?.focus();
    });
  }, [origin, router]);
  return (
    <TutorialContext.Provider value={{ openTutorial }}>
      {origin ? <ShareTutorialScreen origin={origin} onExit={close} /> : children}
    </TutorialContext.Provider>
  );
}

export function useShareTutorial() {
  const value = useContext(TutorialContext);
  if (!value) throw new Error('ShareTutorialProvider is required');
  return value;
}
export const tutorialReturnPath = target;
