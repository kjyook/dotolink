import { readFileSync } from 'node:fs';

import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';

import { BottomNavigation } from './bottom-navigation';
import { DotoLinkLogo, FeatureHeader } from './feature-header';
import {
  NAVIGATION_ACTION_FOOTPRINT_REM,
  NAVIGATION_BAR_HEIGHT,
  NAVIGATION_BAR_HEIGHT_WITH_ACTION,
  NAVIGATION_BORDER_CLASS,
  NAVIGATION_BORDER_PX,
  NAVIGATION_RAISED_ACTION_OFFSET_PX,
  NAVIGATION_TARGET_CLASS,
  NAVIGATION_TARGET_REM,
  PRIMARY_NAVIGATION_ITEMS,
  getNavigationBarHeight,
  isCurrentNavigationItem,
  shouldShowPrimaryNavigation,
} from './primary-navigation-items';
import { isSoftwareKeyboardVisible } from './use-software-keyboard-visible';

vi.mock('next/link', () => ({
  default: ({
    children,
    href,
    ...rest
  }: {
    readonly children: React.ReactNode;
    readonly href: string;
  }) => (
    <a href={href} {...rest}>
      {children}
    </a>
  ),
}));

const providersSource = readFileSync(new URL('../../app/providers.tsx', import.meta.url), 'utf8');
const placeSelectionAppSource = readFileSync(
  new URL(
    '../../features/place-candidate-selection/place-candidate-selection-app.tsx',
    import.meta.url,
  ),
  'utf8',
);
const layoutSource = readFileSync(new URL('../../app/layout.tsx', import.meta.url), 'utf8');
const shellSource = readFileSync(new URL('./app-shell.tsx', import.meta.url), 'utf8');
const navigationSource = readFileSync(new URL('./bottom-navigation.tsx', import.meta.url), 'utf8');
const keyboardSource = readFileSync(
  new URL('./use-software-keyboard-visible.ts', import.meta.url),
  'utf8',
);
const queuePageSource = readFileSync(new URL('../../app/queue/page.tsx', import.meta.url), 'utf8');
const queueScreenSource = readFileSync(
  new URL('../../features/execution-queue/execution-queue-screen.tsx', import.meta.url),
  'utf8',
);

describe('Web Bottom Navigation contract (R24 / AC15 / AC17 / AC24)', () => {
  it('exposes four destinations around the reserved center action slot', () => {
    expect(
      PRIMARY_NAVIGATION_ITEMS.map((item) => [item.label, item.href, item.visualSlot, item.icon]),
    ).toEqual([
      ['지도', '/', 1, 'map'],
      ['보관함', '/archive', 2, 'archive'],
      ['일정', '/queue', 4, 'flag'],
      ['내 정보', '/me', 5, 'user'],
    ]);
  });

  it('marks exactly one current destination per route', () => {
    for (const pathname of ['/', '/archive', '/queue', '/me', '/archive/detail', '/queue/detail']) {
      const current = PRIMARY_NAVIGATION_ITEMS.filter((item) =>
        isCurrentNavigationItem(item, pathname),
      );
      expect(current).toHaveLength(1);
    }
    expect(isCurrentNavigationItem(PRIMARY_NAVIGATION_ITEMS[0]!, '/archive')).toBe(false);
  });

  it('renders a labelled nav with real links, one aria-current, minimum-size targets and focus tokens', () => {
    const markup = renderToStaticMarkup(<BottomNavigation pathname="/archive" />);

    expect(markup).toContain('<nav aria-label="주요 메뉴"');
    expect(markup).toContain('href="/"');
    expect(markup).toContain('href="/archive"');
    expect(markup).toContain('href="/queue"');
    expect(markup).toContain('href="/me"');
    expect(markup.match(/aria-current="page"/g) ?? []).toHaveLength(1);
    expect(markup).toContain('min-h-18');
    expect(markup).toContain('min-w-11');
    expect(markup).toContain('focus-visible:outline-[var(--pp-color-focus-ring)]');
    expect(markup).toContain('text-[var(--pp-color-navigation-selected)]');
    expect(markup).toContain('text-[var(--pp-color-navigation-label)]');
    expect(markup.match(/<svg/g) ?? []).toHaveLength(4);
    expect(markup).toContain('h-7 w-12');
  });

  it('renders the optional extraction button outside the destination collection only when provided', () => {
    const withoutAction = renderToStaticMarkup(<BottomNavigation pathname="/" />);
    const withAction = renderToStaticMarkup(
      <BottomNavigation pathname="/" onExtractionAction={() => undefined} />,
    );
    const listStart = withAction.indexOf('<ul');
    const listEnd = withAction.indexOf('</ul>');
    const actionIndex = withAction.indexOf('aria-label="정보 추출"');

    expect(withoutAction).not.toContain('aria-label="정보 추출"');
    expect(actionIndex).toBeGreaterThan(0);
    expect(actionIndex < listStart || actionIndex > listEnd).toBe(true);
    expect(withAction).toContain('grid-cols-5');
    expect(withAction).toContain('px-3 pt-2');
    expect(withAction).not.toContain('min-[390px]:px-3');
    expect(withAction).toContain('col-start-1');
    expect(withAction).toContain('col-start-2');
    expect(withAction).toContain('col-start-4');
    expect(withAction).toContain('col-start-5');
    expect(withAction).toContain('top-[-19px] left-1/2');
    expect(withAction).toContain('type="button"');
    expect(withAction).toContain('h-[72px] w-[72px]');
    expect(withAction).toContain('viewBox="0 0 28 28"');
    expect(withAction).not.toContain('＋');
    expect(withAction.match(/aria-current="page"/g) ?? []).toHaveLength(1);
    expect(navigationSource).not.toMatch(/#[0-9a-fA-F]{3,8}/);
  });

  it('reserves bottom safe-area space and keeps the bar inside the bounded shell', () => {
    const markup = renderToStaticMarkup(<BottomNavigation pathname="/" />);

    expect(markup).toContain('pb-[env(safe-area-inset-bottom)]');
    expect(markup).toContain('max-w-[480px]');
    expect(markup).toContain('z-10');
  });

  it('keeps the rendered bar height classes in sync with the reservation constants', () => {
    // 예약값은 Tailwind class를 미러링한 상수에서 나옵니다. class가 바뀌면 예약이 조용히
    // 어긋나므로 렌더된 markup에서 두 class의 실재를 함께 고정합니다.
    const markup = renderToStaticMarkup(<BottomNavigation pathname="/" />);

    expect(markup).toContain(NAVIGATION_TARGET_CLASS);
    expect(markup).toContain(NAVIGATION_BORDER_CLASS);
    expect(NAVIGATION_TARGET_CLASS).toBe('min-h-18');
    expect(NAVIGATION_TARGET_REM).toBe(4.5);
    expect(NAVIGATION_BORDER_PX).toBe(1);
    expect(NAVIGATION_ACTION_FOOTPRINT_REM).toBe(4.5);
    expect(NAVIGATION_RAISED_ACTION_OFFSET_PX).toBe(19);
    expect(getNavigationBarHeight(false)).toBe(NAVIGATION_BAR_HEIGHT);
    expect(getNavigationBarHeight(true)).toBe(NAVIGATION_BAR_HEIGHT_WITH_ACTION);
  });
});

describe('Web FeatureHeader foundation (PP-151 AC15)', () => {
  it('keeps the title geometrically centered and omits a null trailing action', () => {
    const markup = renderToStaticMarkup(
      <FeatureHeader leading={<DotoLinkLogo />} title="보관함" />,
    );

    expect(markup).toContain('<header');
    expect(markup).toContain('h-14');
    expect(markup).toContain('px-5');
    expect(markup).toContain('absolute inset-0');
    expect(markup).toContain('text-[22px] leading-6 font-bold');
    expect(markup).toContain('src="/branding/dotolink-logo.png"');
    expect(markup).toContain('height="27"');
    expect(markup).toContain('width="80"');
    expect(markup).toContain('보관함');
    expect(markup).toContain('aria-hidden="true"');
    expect(markup).not.toMatch(/가져오기|bell|알림/);
    expect(markup).not.toMatch(/<button/);
  });

  it('keeps a nonempty map heading available without changing the logo-only header', () => {
    const markup = renderToStaticMarkup(
      <FeatureHeader leading={<DotoLinkLogo />} title="지도" titleVisuallyHidden />,
    );

    expect(markup).toContain('<h1 class="sr-only"><span class="truncate">지도</span></h1>');
    expect(markup).toContain('src="/branding/dotolink-logo.png"');
  });

  it('does not compose an archive header into the global AppShell', () => {
    expect(shellSource).not.toMatch(/FeatureHeader|DotoLinkLogo|보관함.*header/i);
  });
});

describe('Web bounded shell and navigation visibility (R8 / R10 / R14 / AC3)', () => {
  it('hides the navigation and its reservation on secondary flows and card detail', () => {
    expect(shouldShowPrimaryNavigation('/')).toBe(true);
    expect(shouldShowPrimaryNavigation('/archive')).toBe(true);
    expect(shouldShowPrimaryNavigation('/archive/10000000-0000-4000-8000-000000000001')).toBe(
      false,
    );
    expect(shouldShowPrimaryNavigation('/queue')).toBe(true);
    expect(shouldShowPrimaryNavigation('/me')).toBe(true);
    expect(shouldShowPrimaryNavigation('/url-preview')).toBe(false);
    expect(shouldShowPrimaryNavigation('/place-candidate-selection')).toBe(false);
  });

  it('bounds every route at exact 480px with horizontal centering and minimum viewport height', () => {
    expect(shellSource).toContain('max-w-[480px]');
    expect(shellSource).toContain('mx-auto');
    expect(shellSource).toContain('min-h-screen');
    expect(shellSource).toContain('w-full');
    expect(layoutSource).toContain('<AppShell>{children}</AppShell>');
  });

  it('reserves content space only while the navigation is rendered', () => {
    expect(shellSource).toContain('paddingBottom: navigationReservation');
    expect(shellSource).toContain("'--pp-navigation-reservation': navigationReservation");
    expect(shellSource).toContain('style={contentStyle}');
    expect(shellSource).toContain("navigationVisible && pathname !== '/'");
    expect(shellSource).toContain('env(safe-area-inset-bottom)');
    // R10: 예약값은 실제 bar와 같은 단위여야 합니다. 절대 px로 굳히면 사용자가 브라우저
    // 글꼴을 키웠을 때 rem 기반 bar만 커져 content 하단이 가려집니다.
    expect(shellSource).toContain('${getNavigationBarHeight(true)} + env(safe-area-inset-bottom)');
    expect(NAVIGATION_BAR_HEIGHT_WITH_ACTION).toBe('4.5rem + 20px');
    expect(NAVIGATION_BAR_HEIGHT_WITH_ACTION).toContain('rem');
    expect(NAVIGATION_BAR_HEIGHT_WITH_ACTION).not.toMatch(/^\d+px/);
    expect(shellSource).toMatch(/navigationVisible \? \(\s*<BottomNavigation/);
    expect(shellSource).toContain('onExtractionAction={placeSelectionSession.openUrlEntry}');
  });
});

describe('Web place resolution navigation bridge (R23 / R27 / AC19 / AC21)', () => {
  it('mounts one feature session at the app root and shares it with shell and route', () => {
    expect(providersSource.match(/<PlaceCandidateSelectionApp/g) ?? []).toHaveLength(1);
    expect(providersSource.indexOf('<AuthProvider initialCallbackOutcome=')).toBeLessThan(
      providersSource.indexOf('<PlaceCandidateSelectionApp'),
    );
    expect(placeSelectionAppSource).toContain('request: saveRuntime.request');
    expect(placeSelectionAppSource).not.toContain('developmentPlaceSelectionLoggingSink');
    expect(placeSelectionAppSource).toContain(
      'const saveAuthEntry = classifySavedPlaceSaveAuthEntry(auth.state)',
    );
    expect(placeSelectionAppSource).toMatch(
      /if \(saveAuthEntry === 'blocked'\)[\s\S]*?return;[\s\S]*?if \(saveAuthEntry === 'login'\)[\s\S]*?auth\.login\(\);[\s\S]*?return;[\s\S]*?saveController\.start/,
    );
    expect(placeSelectionAppSource).toMatch(
      /const restartUrlEntryFromSaveFailure[\s\S]*?coordinator\.invalidate\(\);[\s\S]*?saveController\.cancel\(\);[\s\S]*?modalOpenedWithResultRef\.current = false;[\s\S]*?setResponse\(null\);[\s\S]*?setSelections\(\{\}\);[\s\S]*?setModalOpen\(true\);/,
    );
    expect(placeSelectionAppSource).toMatch(
      /savePresentation\.action === 'recheck'[\s\S]*?restartUrlEntryFromSaveFailure\(\)/,
    );
    expect(placeSelectionAppSource).toMatch(
      /savePresentation\.action === 'reload'[\s\S]*?beginRequiredAuthStep\('reload-session-once'\)[\s\S]*?reloadSavedPlaceSession\(lease\.principalEpoch\)[\s\S]*?result === 'reloaded'[\s\S]*?completeRequiredAuthStep\(lease\)[\s\S]*?result === 'not-started'[\s\S]*?cancelRequiredAuthStep\(lease\)[\s\S]*?exhaustRequiredAuthStep\(lease\)/,
    );
    expect(placeSelectionAppSource).toContain('auth.currentPrincipalEpoch');
    expect(placeSelectionAppSource).not.toContain('auth.retry().then');
    expect(placeSelectionAppSource).toMatch(
      /const toggleCandidate[\s\S]*?savePresentation\.phase === 'terminal-failed'[\s\S]*?return;[\s\S]*?saveController\.cancel\(\)/,
    );
    expect(placeSelectionAppSource).toMatch(
      /const commit[\s\S]*?savePresentation\.phase !== 'idle'[\s\S]*?return;[\s\S]*?saveController\.start/,
    );
    expect(placeSelectionAppSource).not.toMatch(/useEffect\([\s\S]{0,240}saveController\.start/);
    expect(providersSource).toContain('<PlaceResolutionNavigationLifecycle');
    expect(shellSource).toContain("from '../../features/place-candidate-selection'");
    expect(shellSource).not.toContain('resolution-request');
  });

  it('uses a URL-free same-route marker and owns router transitions outside the feature', () => {
    expect(providersSource).toContain("const PLACE_MODAL_HISTORY_MARKER = '__pinpopPlaceUrlEntry'");
    expect(providersSource).toContain('window.history.pushState(');
    expect(providersSource).toContain('window.location.href');
    expect(providersSource).toContain('router.replace(PLACE_RESOLUTION_PATHNAME)');
    expect(providersSource).toContain('router.replace(originPathnameRef.current)');
    expect(providersSource).not.toMatch(/normalizedUrl|submittedUrl|draft.*history|history.*draft/);
  });

  it('recovers orphan secondary routes without creating request state', () => {
    expect(providersSource).toContain('pathname === PLACE_RESOLUTION_PATHNAME');
    expect(providersSource).toContain('!session.hasActiveFlow');
    expect(providersSource).toContain('!returnInProgressRef.current');
    expect(providersSource).toContain("router.replace('/')");
  });

  it('does not let orphan recovery override an intentional return to the captured origin', () => {
    expect(providersSource).toContain('returnInProgressRef.current = true');
    expect(providersSource).toContain('router.replace(originPathnameRef.current)');
    expect(providersSource).toContain('returnInProgressRef.current = false');
  });

  it('restores modal history for input problems and consumes only the resubmit marker', () => {
    expect(providersSource).toContain('session.modalOpen && PRIMARY_PATHNAMES.has(pathname)');
    expect(providersSource).toContain('ensureModalMarkerHistoryEntry(modalMarkerActiveRef)');
    expect(providersSource).toContain('const resubmitFromResolution =');
    expect(providersSource).toContain('if (resubmitFromResolution)');
    expect(providersSource).toContain('window.history.back()');
    expect(providersSource).toContain('if (session.modalOpen)');
    expect(providersSource).toContain('pushModalMarkerHistoryEntry()');
  });

  it('returns a canceled discarded recheck to its captured origin and extraction focus', () => {
    expect(placeSelectionAppSource).toContain('discardedRecheckModalRef.current = true');
    expect(placeSelectionAppSource).toContain('onDiscardedRecheckDismissed()');
    expect(providersSource).toContain('const handleDiscardedRecheckDismissed = useCallback');
    expect(providersSource).toContain(
      "window.addEventListener('popstate', returnToCapturedOrigin, { once: true })",
    );
    expect(providersSource).toContain('router.replace(originPathnameRef.current)');
    expect(providersSource).toContain('focusExtractionAction()');
  });

  it('keeps result heading focus pending until the secondary route mounts', () => {
    expect(placeSelectionAppSource).toContain('const pendingResultFocusRef = useRef(false)');
    expect(placeSelectionAppSource).toContain('pendingResultFocusRef.current = true');
    expect(placeSelectionAppSource).toContain('const attachResultHeading = useCallback');
    expect(placeSelectionAppSource).toContain('headingRef={attachResultHeading}');
  });
});

describe('Web manual-course schedule destination', () => {
  it('keeps the direct /queue route and composes the feature public entry', () => {
    expect(queuePageSource).toContain("from '@/features/execution-queue'");
    expect(queuePageSource).toContain('<ExecutionQueueScreen />');
    expect(queueScreenSource).toContain('useWebCourseFlow');
    expect(PRIMARY_NAVIGATION_ITEMS.find((item) => item.href === '/queue')).toMatchObject({
      label: '일정',
      visualSlot: 4,
      icon: 'flag',
    });
  });
});

describe('Web software keyboard detection (R15 / R16 / AC5)', () => {
  const LAYOUT_HEIGHT = 800;

  it('keeps the navigation when only an editable control is focused', () => {
    expect(isSoftwareKeyboardVisible(true, LAYOUT_HEIGHT, LAYOUT_HEIGHT)).toBe(false);
  });

  it('keeps the navigation when the viewport shrinks without editable focus', () => {
    expect(isSoftwareKeyboardVisible(false, 400, LAYOUT_HEIGHT)).toBe(false);
  });

  it('keeps the navigation when visualViewport is unavailable', () => {
    expect(keyboardSource).toContain('const viewport = window.visualViewport;');
    expect(keyboardSource).toContain('if (!viewport) {');
    expect(keyboardSource).toContain('return;');
  });

  it('hides the navigation only when editable focus and a meaningful reduction happen together', () => {
    expect(isSoftwareKeyboardVisible(true, 400, LAYOUT_HEIGHT)).toBe(true);
    expect(isSoftwareKeyboardVisible(true, 780, LAYOUT_HEIGHT)).toBe(false);
  });

  it('restores the navigation when the keyboard closes', () => {
    expect(isSoftwareKeyboardVisible(true, 400, LAYOUT_HEIGHT)).toBe(true);
    expect(isSoftwareKeyboardVisible(false, LAYOUT_HEIGHT, LAYOUT_HEIGHT)).toBe(false);
  });

  it('never dismisses the keyboard or moves focus programmatically', () => {
    for (const source of [keyboardSource, shellSource]) {
      expect(source).not.toMatch(/\.blur\(\)|\.focus\(\)|scrollIntoView|preventDefault/);
    }
    expect(providersSource).not.toMatch(/\.blur\(\)|scrollIntoView|preventDefault/);
    expect(providersSource).toContain('button[aria-label="정보 추출"]\')?.focus()');
  });

  it('cleans up every listener it registers', () => {
    const added = keyboardSource.match(/addEventListener\('([a-z]+)'/g) ?? [];
    const removed = keyboardSource.match(/removeEventListener\('([a-z]+)'/g) ?? [];
    expect(added).toHaveLength(3);
    expect(removed).toHaveLength(3);
  });
});

describe('Web root Query provider (R6 / R7 / AC2)', () => {
  it('creates the client through a lazy initializer instead of the render body', () => {
    expect(providersSource).toContain('useState(() => new QueryClient())');
    expect(providersSource).not.toMatch(/^\s*const queryClient = new QueryClient\(\);/m);
    expect(providersSource).toContain('<QueryClientProvider client={queryClient}>');
  });

  it('keeps the client in one stable state slot instead of recreating it in render', () => {
    expect(providersSource.match(/useState\(\(\) => new QueryClient\(\)\)/g) ?? []).toHaveLength(1);
    expect(providersSource).not.toMatch(/const queryClient = new QueryClient\(\)/);
  });

  it('adds no global policy, persistence, devtools or dummy query', () => {
    expect(providersSource).not.toMatch(
      /defaultOptions|persistQueryClient|ReactQueryDevtools|useQuery|queryKey|staleTime|retry:/,
    );
  });
});

describe('Web app root composition (AC2 / AC8)', () => {
  it('mounts exactly one provider and one shell at the root layout', () => {
    expect(layoutSource.match(/<Providers>/g) ?? []).toHaveLength(1);
    expect(layoutSource.match(/<AppShell>/g) ?? []).toHaveLength(1);
    expect(layoutSource).toContain("import { Providers } from './providers';");
  });
});
