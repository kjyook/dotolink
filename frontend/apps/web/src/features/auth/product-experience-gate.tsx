'use client';

import { useCallback, useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { usePathname, useRouter } from 'next/navigation';
import { useQueryClient } from '@tanstack/react-query';
import { ShareTutorialScreen } from '../share-tutorial';
import { AuthSurface } from './auth-surface';
import { useAuth } from './auth-provider';

type Presentation = Readonly<{ kind: 'public' | 'blocked' | 'ready'; content: ReactNode }>;
export function ProductExperienceGate({
  children,
}: {
  readonly children: ReactNode | ((presentation: Presentation) => ReactNode);
}) {
  const auth = useAuth();
  const activate = auth.activate;
  const router = useRouter();
  const pathname = usePathname();
  const queryClient = useQueryClient();
  const closeAccountManagement = auth.closeAccountManagement;
  const registerCleanup = auth.registerPrivatePrincipalCleanup;
  const [queryCleanupOwner] = useState<object>(() => ({}));
  useLayoutEffect(
    () => registerCleanup(queryCleanupOwner, () => queryClient.clear()),
    [auth.principalEpoch, queryCleanupOwner, queryClient, registerCleanup],
  );
  useLayoutEffect(() => closeAccountManagement(), [closeAccountManagement, pathname]);
  useEffect(() => {
    window.addEventListener('popstate', closeAccountManagement);
    return () => window.removeEventListener('popstate', closeAccountManagement);
  }, [closeAccountManagement]);
  const accountManagementLease = pathname === '/me' ? auth.accountManagementLease : null;
  const [surface] = useState<object>(() => ({}));
  const activationRelease = useRef<(() => void) | null>(null);
  useEffect(() => {
    // Exact public cold entry performs no Auth activation. Once acquired, the
    // root lease survives CSR trips to public content until the root unmounts.
    if (pathname !== '/announcements' && activationRelease.current === null)
      activationRelease.current = activate(surface);
  }, [activate, pathname, surface]);
  useEffect(
    () => () => {
      const release = activationRelease.current;
      activationRelease.current = null;
      release?.();
    },
    [],
  );
  const finishTutorial = useCallback(() => {
    auth.consumeLoginTutorial();
    router.replace('/');
  }, [auth, router]);
  const present = (kind: Presentation['kind'], content: ReactNode) =>
    typeof children === 'function' ? children({ kind, content }) : content;

  if (pathname === '/announcements')
    return present('public', typeof children === 'function' ? null : children);
  if (
    accountManagementLease !== null ||
    auth.state.kind !== 'authenticated' ||
    auth.state.account.policyAcceptanceRequired
  ) {
    return present(
      'blocked',
      <main
        id="main-content"
        className="mx-auto flex min-h-[100dvh] w-full max-w-[480px] flex-1 flex-col bg-[#f7f3ec]"
      >
        <div className="mx-auto flex w-full max-w-[390px] flex-1 flex-col">
          {accountManagementLease !== null ? (
            <header className="flex h-16 shrink-0 items-center px-5 text-[#1e1b18]">
              <button
                aria-label="마이페이지로 돌아가기"
                className="grid size-11 place-items-center"
                onClick={closeAccountManagement}
                type="button"
              >
                <span aria-hidden="true">←</span>
              </button>
              <h1 className="text-xl font-bold">계정 관리</h1>
            </header>
          ) : null}
          <AuthSurface key={accountManagementLease ?? 'auth-gate'} ownsActivation={false} />
        </div>
      </main>,
    );
  }
  if (auth.pendingLoginTutorial)
    return present('blocked', <ShareTutorialScreen origin="POST_LOGIN" onExit={finishTutorial} />);
  return present('ready', typeof children === 'function' ? null : children);
}
