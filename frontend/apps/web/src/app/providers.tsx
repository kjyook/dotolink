'use client';

import {
  useCallback,
  useEffect,
  useRef,
  useState,
  type MutableRefObject,
  type ReactNode,
} from 'react';
import { usePathname, useRouter } from 'next/navigation';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';

import {
  PlaceCandidateSelectionApp,
  usePlaceCandidateSelectionSession,
} from '../features/place-candidate-selection';
import {
  AuthProvider,
  ProductExperienceGate,
  takeInitialAuthCallbackOutcome,
} from '../features/auth';
import { SavedPlaceDirectionsNavigationProvider } from './saved-place-directions-navigation';
import { ShareTutorialProvider } from '../features/share-tutorial';
import { SupportSessionProvider, useSupportEntry } from '../features/support';
import { announcementEntryEnabled } from '../features/announcements';
import { MyInfoActionsProvider } from '../features/my-info';
import { SupportOperationsSessionProvider } from '../features/support-operations';

const PLACE_RESOLUTION_PATHNAME = '/place-candidate-selection';
const PLACE_MODAL_HISTORY_MARKER = '__pinpopPlaceUrlEntry';
const PRIMARY_PATHNAMES = new Set(['/', '/archive', '/queue', '/me']);

const initialAuthCallbackOutcome =
  typeof window === 'undefined' ? null : takeInitialAuthCallbackOutcome();

/**
 * 현재 history entry 위에 URL 입력 sheet용 marker entry를 push합니다. Back이 이
 * entry를 pop하면 popstate handler가 sheet만 닫고 화면 이동은 일어나지 않습니다.
 */
function pushModalMarkerHistoryEntry() {
  const currentState =
    window.history.state !== null && typeof window.history.state === 'object'
      ? window.history.state
      : {};
  window.history.pushState(
    { ...currentState, [PLACE_MODAL_HISTORY_MARKER]: true },
    '',
    window.location.href,
  );
}

function ensureModalMarkerHistoryEntry(modalMarkerActiveRef: MutableRefObject<boolean>) {
  if (window.history.state?.[PLACE_MODAL_HISTORY_MARKER] !== true) {
    pushModalMarkerHistoryEntry();
  }
  modalMarkerActiveRef.current = true;
}

function focusExtractionAction() {
  window.requestAnimationFrame(() => {
    window.requestAnimationFrame(() => {
      document.querySelector<HTMLButtonElement>('button[aria-label="정보 추출"]')?.focus();
    });
  });
}

function PlaceResolutionNavigationLifecycle({
  modalMarkerActiveRef,
  returnInProgressRef,
}: {
  readonly modalMarkerActiveRef: MutableRefObject<boolean>;
  readonly returnInProgressRef: MutableRefObject<boolean>;
}) {
  const pathname = usePathname();
  const router = useRouter();
  const session = usePlaceCandidateSelectionSession();
  const previousPathnameRef = useRef(pathname);

  useEffect(() => {
    const handlePopState = () => {
      if (!modalMarkerActiveRef.current) return;
      modalMarkerActiveRef.current = false;
      session.dismissUrlEntryFromHistory();
    };
    window.addEventListener('popstate', handlePopState);
    return () => window.removeEventListener('popstate', handlePopState);
  }, [modalMarkerActiveRef, session]);

  useEffect(() => {
    const previousPathname = previousPathnameRef.current;
    previousPathnameRef.current = pathname;

    // A very fast INPUT response can reopen the sheet before the requested
    // secondary-route replace commits. Keep Back dismissal valid whenever the
    // sheet is visible on an allowlisted primary route, regardless of that race.
    if (session.modalOpen && PRIMARY_PATHNAMES.has(pathname)) {
      ensureModalMarkerHistoryEntry(modalMarkerActiveRef);
    }

    if (
      pathname === PLACE_RESOLUTION_PATHNAME &&
      !session.hasActiveFlow &&
      !returnInProgressRef.current
    ) {
      router.replace('/');
      return;
    }
    if (previousPathname === PLACE_RESOLUTION_PATHNAME && pathname !== PLACE_RESOLUTION_PATHNAME) {
      const returningThroughOwnedAction = returnInProgressRef.current;
      returnInProgressRef.current = false;
      if (session.modalOpen) {
        // 서버 입력 문제로 sheet를 다시 연 채 origin으로 돌아온 경우. Back으로
        // sheet를 닫을 수 있도록 marker entry를 복원한다.
        ensureModalMarkerHistoryEntry(modalMarkerActiveRef);
      } else if (!returningThroughOwnedAction && session.mentorSelection.kind === 'candidate') {
        session.dismissMentorCandidateFromHistory();
      } else if (!returningThroughOwnedAction) {
        modalMarkerActiveRef.current = false;
        session.abortAndClear();
        focusExtractionAction();
      }
    }
  }, [modalMarkerActiveRef, pathname, returnInProgressRef, router, session]);

  return null;
}

/**
 * PP-108 R6. app mount 동안 안정적인 단일 Query client를 제공합니다. lazy state
 * initializer를 쓰는 이유는 render 본문에서 `new QueryClient()`를 만들면 rerender마다
 * cache가 버려지기 때문입니다. R7에 따라 global retry/stale/refetch 정책, persistence,
 * devtools와 dummy query는 두지 않습니다.
 */
function CommunicationEntryComposition({ children }: { readonly children: ReactNode }) {
  const router = useRouter();
  const openSupport = useSupportEntry();
  return (
    <MyInfoActionsProvider
      onAnnouncements={announcementEntryEnabled ? () => router.push('/announcements') : undefined}
      onSupport={openSupport}
    >
      {children}
    </MyInfoActionsProvider>
  );
}

export function Providers({ children }: { readonly children: ReactNode }) {
  const [queryClient] = useState(() => new QueryClient());
  const pathname = usePathname();
  const router = useRouter();
  const modalMarkerActiveRef = useRef(false);
  const originPathnameRef = useRef('/');
  const returnInProgressRef = useRef(false);

  const handleModalOpened = useCallback(() => {
    if (PRIMARY_PATHNAMES.has(pathname)) originPathnameRef.current = pathname;
    ensureModalMarkerHistoryEntry(modalMarkerActiveRef);
  }, [pathname]);

  const handleModalDismissed = useCallback(() => {
    if (
      modalMarkerActiveRef.current &&
      window.history.state?.[PLACE_MODAL_HISTORY_MARKER] === true
    ) {
      modalMarkerActiveRef.current = false;
      window.history.back();
    }
  }, []);

  const handleDiscardedRecheckDismissed = useCallback(() => {
    returnInProgressRef.current = true;
    const returnToCapturedOrigin = () => {
      router.replace(originPathnameRef.current);
      focusExtractionAction();
    };
    if (
      modalMarkerActiveRef.current &&
      window.history.state?.[PLACE_MODAL_HISTORY_MARKER] === true
    ) {
      modalMarkerActiveRef.current = false;
      window.addEventListener('popstate', returnToCapturedOrigin, { once: true });
      window.history.back();
      return;
    }
    returnToCapturedOrigin();
  }, [router]);

  const handleRequestStarted = useCallback(() => {
    const resubmitFromResolution =
      modalMarkerActiveRef.current && pathname === PLACE_RESOLUTION_PATHNAME;
    modalMarkerActiveRef.current = false;
    returnInProgressRef.current = false;
    if (resubmitFromResolution) {
      // 결과/실패 화면에서의 재제출. route는 이미 결과 경로이므로 marker entry만
      // 소비해 origin 위에 결과 entry 하나만 남긴다. replace로 겹쳐 쌓으면 loading
      // 중 Back이 pathname 변화 없이 소진되어 abort/clear가 동작하지 않는다.
      window.history.back();
      return;
    }
    router.replace(PLACE_RESOLUTION_PATHNAME);
  }, [pathname, router]);

  const handleInputProblem = useCallback(() => {
    modalMarkerActiveRef.current = false;
    if (pathname === PLACE_RESOLUTION_PATHNAME) {
      // 서버 입력 문제로 sheet를 다시 연다. replace 대신 결과 entry를 pop해 origin
      // entry로 복귀하고, lifecycle의 pathname exit 분기가 marker entry를 다시
      // push해 Back-닫기 동작을 복원한다.
      window.history.back();
      return;
    }
    router.replace(originPathnameRef.current);
  }, [pathname, router]);

  const returnToOrigin = useCallback(() => {
    modalMarkerActiveRef.current = false;
    returnInProgressRef.current = true;
    router.replace(originPathnameRef.current);
    focusExtractionAction();
  }, [router]);

  const returnMentorCandidateToMap = useCallback(() => {
    modalMarkerActiveRef.current = false;
    returnInProgressRef.current = true;
    router.replace('/');
  }, [router]);

  const handleSaveCompleted = useCallback(() => {
    modalMarkerActiveRef.current = false;
    returnInProgressRef.current = true;
    router.replace('/archive');
  }, [router]);

  return (
    <QueryClientProvider client={queryClient}>
      <AuthProvider initialCallbackOutcome={initialAuthCallbackOutcome}>
        <SupportOperationsSessionProvider visible={pathname === '/ops/support'}>
          <SupportSessionProvider visible={pathname === '/me'}>
            <CommunicationEntryComposition>
              <ProductExperienceGate>
                {(presentation) =>
                  presentation.kind === 'public' ? (
                    children
                  ) : (
                    <SavedPlaceDirectionsNavigationProvider>
                      {presentation.kind === 'blocked' ? (
                        presentation.content
                      ) : (
                        <ShareTutorialProvider>
                          <PlaceCandidateSelectionApp
                            resolutionVisible={pathname === PLACE_RESOLUTION_PATHNAME}
                            onCancelRequest={returnToOrigin}
                            onDiscardedRecheckDismissed={handleDiscardedRecheckDismissed}
                            onInputProblem={handleInputProblem}
                            onModalDismissed={handleModalDismissed}
                            onModalOpened={handleModalOpened}
                            onRequestStarted={handleRequestStarted}
                            onMentorMapReturn={returnMentorCandidateToMap}
                            onReturnToPrimary={returnToOrigin}
                            onSaveCompleted={handleSaveCompleted}
                          >
                            <PlaceResolutionNavigationLifecycle
                              modalMarkerActiveRef={modalMarkerActiveRef}
                              returnInProgressRef={returnInProgressRef}
                            />
                            {children}
                          </PlaceCandidateSelectionApp>
                        </ShareTutorialProvider>
                      )}
                    </SavedPlaceDirectionsNavigationProvider>
                  )
                }
              </ProductExperienceGate>
            </CommunicationEntryComposition>
          </SupportSessionProvider>
        </SupportOperationsSessionProvider>
      </AuthProvider>
    </QueryClientProvider>
  );
}
