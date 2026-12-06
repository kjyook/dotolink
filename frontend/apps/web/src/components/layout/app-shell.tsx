'use client';

import { usePathname } from 'next/navigation';
import { useCallback, useState, type CSSProperties, type ReactNode } from 'react';

import { usePlaceCandidateSelectionSession } from '../../features/place-candidate-selection';

import { BottomNavigation } from './bottom-navigation';
import { getNavigationBarHeight, shouldShowPrimaryNavigation } from './primary-navigation-items';
import { useSoftwareKeyboardVisible } from './use-software-keyboard-visible';
import { PrimaryNavigationPresentation } from './primary-navigation-presentation';

/**
 * PP-108 R8, R10, R14, R15. 모든 route를 `width: 100%`, exact `max-width: 480px`, 수평
 * 중앙 정렬과 최소 viewport 높이의 mobile shell에 둡니다. 480px 이하에서는 사용 가능한 폭
 * 전체를 씁니다.
 *
 * navigation이 보이는 동안에는 실제 bar 높이와 bottom safe-area inset만큼 content 공간을
 * 확보해 content, Map action/status와 attribution을 가리지 않습니다. software keyboard가
 * 표시되는 동안에는 navigation과 그 reservation을 함께 제거하고, keyboard가 닫히면 같은
 * route로 복원합니다. route state는 pathname이 소유하므로 복원에 별도 저장이 필요 없습니다.
 */
export function AppShell({ children }: { readonly children: ReactNode }) {
  const pathname = usePathname();
  if (pathname === '/announcements')
    return (
      <div className="mx-auto flex min-h-screen w-full max-w-[480px] flex-col bg-[var(--pp-color-canvas)]">
        {children}
      </div>
    );
  return <PrivateAppShell>{children}</PrivateAppShell>;
}

function PrivateAppShell({ children }: { readonly children: ReactNode }) {
  const pathname = usePathname();
  const keyboardVisible = useSoftwareKeyboardVisible();
  const placeSelectionSession = usePlaceCandidateSelectionSession();
  const [hiddenOwners, setHiddenOwners] = useState<ReadonlySet<object>>(() => new Set());
  const updateNavigationPresentation = useCallback((owner: object, hidden: boolean) => {
    setHiddenOwners((current) => {
      if (current.has(owner) === hidden) return current;
      const next = new Set(current);
      if (hidden) next.add(owner);
      else next.delete(owner);
      return next;
    });
  }, []);
  const navigationVisible =
    shouldShowPrimaryNavigation(pathname) && !keyboardVisible && hiddenOwners.size === 0;
  const navigationReservation = `calc(${getNavigationBarHeight(true)} + env(safe-area-inset-bottom))`;
  const contentStyle =
    navigationVisible && pathname !== '/'
      ? ({
          paddingBottom: navigationReservation,
          '--pp-navigation-reservation': navigationReservation,
        } as CSSProperties)
      : undefined;

  return (
    <PrimaryNavigationPresentation.Provider value={updateNavigationPresentation}>
      <div
        className="mx-auto flex min-h-screen w-full max-w-[480px] flex-col bg-[var(--pp-color-canvas)]"
        style={
          navigationVisible
            ? ({ '--pp-navigation-reservation': navigationReservation } as CSSProperties)
            : undefined
        }
      >
        <div className="flex flex-1 flex-col" style={contentStyle}>
          {children}
        </div>
        {navigationVisible ? (
          <BottomNavigation
            pathname={pathname}
            onExtractionAction={placeSelectionSession.openUrlEntry}
          />
        ) : null}
      </div>
    </PrimaryNavigationPresentation.Provider>
  );
}
