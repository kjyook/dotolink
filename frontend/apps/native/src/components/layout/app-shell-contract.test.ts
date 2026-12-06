import { describe, expect, it } from 'vitest';
import { buttonFocusStyle } from '@pinpop/design-system/tokens';

import { APP_SURFACES, appSurfaceTopPadding, initialAppSurface } from '../../app/app-surface';
import postLoginRoutingSource from '../../app/post-login-tutorial-routing.ts?raw';
import { selectShareTutorialReviewSurface } from '../../app/share-tutorial-review-surface';
import { INITIAL_PRIMARY_ROUTE, PRIMARY_ROUTES, selectPrimaryRoute } from '../../app/primary-route';
import {
  BOUNDED_SHELL_MAX_WIDTH,
  MINIMUM_NAVIGATION_TARGET,
  PRIMARY_NAVIGATION_ITEMS,
  PRIMARY_NAVIGATION_LABEL,
  RAISED_NAVIGATION_ACTION_OFFSET,
} from './primary-navigation-items';
import rootSource from '../../../App.tsx?raw';
import boundarySource from '../../app/app-error-boundary.tsx?raw';
import navigationSource from './bottom-navigation.tsx?raw';
import featureHeaderSource from './feature-header.tsx?raw';
import navigationIconSource from './navigation-icon.tsx?raw';
import keyboardSource from './use-software-keyboard-visible.ts?raw';
import queueScreenSource from '../../features/execution-queue/execution-queue-screen.tsx?raw';
import queueIndexSource from '../../features/execution-queue/index.ts?raw';
import placeAppSource from '../../features/place-candidate-selection/place-candidate-selection-app.tsx?raw';
import placeScreenSource from '../../features/place-candidate-selection/place-candidate-selection-screen.tsx?raw';

describe('Native Bottom Navigation contract (R24 / AC15 / AC17 / AC24)', () => {
  it('exposes four destinations around the reserved center action slot', () => {
    expect(
      PRIMARY_NAVIGATION_ITEMS.map((item) => [item.label, item.route, item.visualSlot, item.icon]),
    ).toEqual([
      ['보관함', 'archive', 1, 'archive'],
      ['일정', 'queue', 2, 'flag'],
      ['마을', 'community', 4, 'users'],
      ['마이룸', 'me', 5, 'user'],
    ]);
    expect(PRIMARY_ROUTES).toEqual(['map', 'archive', 'queue', 'community', 'me']);
    expect(INITIAL_PRIMARY_ROUTE).toBe('map');
  });

  it('names the navigation 주요 메뉴 and marks exactly one selected tab', () => {
    expect(PRIMARY_NAVIGATION_LABEL).toBe('주요 메뉴');
    expect(navigationSource).toContain('accessibilityLabel={translateText(PRIMARY_NAVIGATION_LABEL)}');
    expect(navigationSource).toContain('accessibilityRole="tablist"');
    expect(navigationSource).toContain('accessibilityRole="tab"');
    expect(navigationSource).toContain('accessibilityState={{ selected }}');
    expect(navigationSource).toContain(
      'const selected = !secondaryActive && item.route === selectedRoute;',
    );
    expect(navigationSource).toContain('secondaryActive = false');
  });

  it('keeps the optional map-home action outside the destination tablist', () => {
    const tablistIndex = navigationSource.indexOf('accessibilityRole="tablist"');
    const actionIndex = navigationSource.indexOf("accessibilityLabel={translateText('지도 홈')}");

    expect(navigationSource).toContain('readonly onHomeAction?: () => void;');
    expect(navigationSource).toContain('onHomeAction == null ? null');
    expect(navigationSource).toContain('accessibilityRole="button"');
    expect(actionIndex).toBeGreaterThan(0);
    expect(actionIndex).toBeGreaterThan(tablistIndex);
    expect(navigationSource).toContain('height: 72');
    expect(navigationSource).toContain('width: 72');
    expect(navigationSource).toContain('top: -RAISED_NAVIGATION_ACTION_OFFSET');
    expect(navigationSource).toContain('minHeight: 73');
    expect(navigationSource).toContain("width: '20%'");
    expect(navigationSource).toContain("marginLeft: '20%'");
    expect(navigationSource).toContain("left: '50%'");
    expect(navigationSource).toContain('shadowColor: nativeLightTokens.color.navigationShadow');
    expect(navigationSource).not.toMatch(/accessibilityState=\{\{ selected: extraction/);
  });

  it('keeps every target at least 44dp and distinguishes selection with existing tokens', () => {
    expect(MINIMUM_NAVIGATION_TARGET).toBe(44);
    expect(navigationSource).toContain('minHeight: MINIMUM_NAVIGATION_TARGET');
    expect(navigationSource).toContain('minWidth: MINIMUM_NAVIGATION_TARGET');
    expect(navigationSource).toContain(
      "color={selected ? 'navigationSelected' : 'navigationLabel'}",
    );
    expect(navigationSource).toContain('nativeLightTokens.color.navigationContent');
    expect(navigationSource).toContain('nativeLightTokens.color.navigationSelected');
    expect(navigationSource).not.toMatch(/#[0-9a-fA-F]{3,8}/);
  });

  it('distinguishes keyboard focus with the existing focusRing token and no layout shift', () => {
    // R12: 선택·비선택과 별개로 keyboard focus 상태도 기존 token으로 구분합니다.
    expect(navigationSource).toContain('onFocus={() => setFocusedRoute(item.route)}');
    expect(navigationSource).toContain('onBlur={() =>');
    expect(navigationSource).toContain('const focused = item.route === focusedRoute;');
    expect(navigationSource).toContain('focused ? styles.itemFocused : null');
    expect(navigationSource).toContain('borderColor: nativeLightTokens.color.focusRing');
    expect(navigationSource).toContain('borderColor: nativeLightTokens.color.transparent');
    // focus 여부와 무관하게 같은 두께를 유지해야 focus 시 레이아웃이 밀리지 않습니다.
    expect(navigationSource).toContain('borderWidth: buttonFocusStyle.width');
    expect(buttonFocusStyle.ring).toBe('focusRing');
    expect(buttonFocusStyle.width).toBe(2);
  });

  it('clears the focused route only when the focused tab itself blurs', () => {
    expect(navigationSource).toContain(
      'setFocusedRoute((current) => (current === item.route ? null : current))',
    );
  });

  it('reserves the bottom safe-area inset and bounds the whole navigation container', () => {
    expect(navigationSource).toContain('const insets = useSafeAreaInsets();');
    expect(navigationSource).toContain('paddingBottom: insets.bottom');
    expect(BOUNDED_SHELL_MAX_WIDTH).toBe(480);
    // R9: surface 배경, safe-area padding과 accessibility container를 포함한 바깥
    // container가 bounded여야 합니다. 안쪽 row만 묶으면 full-width strip이 남습니다.
    expect(navigationSource).toMatch(
      /root: \{\s*alignSelf: 'center',\s*backgroundColor: nativeLightTokens\.color\.navigationSurface,\s*maxWidth: BOUNDED_SHELL_MAX_WIDTH,\s*width: '100%',/,
    );
    expect(navigationSource).not.toMatch(/bar: \{[^}]*maxWidth/);
  });

  it('keeps the raised home button without reserving a strip above the bar', () => {
    expect(RAISED_NAVIGATION_ACTION_OFFSET).toBe(19);
    expect(navigationSource).not.toContain('paddingTop: onHomeAction');
    expect(rootSource).not.toContain('contentWithRaisedNavigation');
    expect(rootSource).not.toContain('marginBottom: RAISED_NAVIGATION_ACTION_OFFSET');
    expect(navigationSource).toContain('top: -RAISED_NAVIGATION_ACTION_OFFSET');
    expect(rootSource).toContain(
      "navigationPresentation: {\n    overflow: 'visible',\n    zIndex: 30,",
    );
    expect(rootSource).toContain(
      "onHomeAction={homeActionVisible ? () => selectPrimary('map') : undefined}",
    );
  });

  it('uses the exact Figma Feather geometry without text glyph icons', () => {
    expect(navigationSource).toContain("from './navigation-icon'");
    expect(navigationSource).toContain('<NavigationIcon');
    expect(navigationSource).not.toContain('＋');
    expect(navigationIconSource).toContain("from 'react-native-svg'");
    expect(navigationIconSource).toContain("flag: 'M4 15s1-1 4-1");
    expect(navigationIconSource).toContain("user: 'M20 21v-2a4 4");
    expect(navigationIconSource).toContain('strokeWidth={2}');
    expect(navigationSource).not.toMatch(/require\(|\.png|\.svg|react-native-vector-icons|expo-/);
  });
});

describe('Native FeatureHeader foundation (PP-151 AC15)', () => {
  it('provides the 56dp centered-title primitive and local DotoLink logo contract', () => {
    expect(featureHeaderSource).toContain('height: 56');
    expect(featureHeaderSource).toContain('paddingHorizontal: 20');
    expect(featureHeaderSource).toContain("position: 'absolute'");
    expect(featureHeaderSource).toContain('fontSize: 22');
    expect(featureHeaderSource).toContain('lineHeight: 24');
    expect(featureHeaderSource).toContain("fontWeight: '700'");
    expect(featureHeaderSource).toContain('height: 21');
    expect(featureHeaderSource).toContain('width: 50');
    expect(featureHeaderSource).toContain("require('../../../assets/app-launch/wordmark.png')");
    expect(featureHeaderSource).toContain("require('../../../assets/branding/dotolink-logo.png')");
    expect(featureHeaderSource).toContain('accessibilityElementsHidden={trailing == null}');
    expect(featureHeaderSource).not.toMatch(/가져오기|bell|알림/);
  });

  it('does not compose archive chrome into the app root', () => {
    expect(rootSource).not.toMatch(/FeatureHeader|DotoLinkLogo/);
  });
});

describe('Native bounded shell and navigation visibility (R9 / R10 / R14 / R22 / AC3)', () => {
  it('centers primary content and navigation at exact 480dp on wider screens', () => {
    expect(rootSource).toContain('maxWidth: BOUNDED_SHELL_MAX_WIDTH');
    expect(rootSource).toContain("alignSelf: 'center'");
    expect(rootSource).toContain("width: '100%'");
  });

  it('hides the navigation on the URL Preview secondary flow and while the keyboard shows', () => {
    expect(rootSource).toMatch(
      /surface === 'PRIMARY' &&\s*mode === 'MAP' &&\s*!keyboardVisible &&\s*!mapPlaceSheetOpen &&\s*archiveCardDetailIntent === null/,
    );
    expect(rootSource).toContain('const rootNavigation = rootNavigationMounted ? (');
    expect(rootSource).toContain("pointerEvents={navigationVisible ? 'auto' : 'none'}");
    expect(rootSource).toContain('accessibilityElementsHidden={!navigationVisible}');
    expect(rootSource).toContain(
      'retainMapFooterLayout && !navigationVisible ? { opacity: 0 } : null',
    );
    expect(rootSource).toMatch(
      /retainMapFooterLayout \|\| \(!keyboardVisible && !mapPlaceSheetOpen && !mapSearchDetailOpen\)/,
    );
    expect(rootSource).toContain(
      'navigationFooter={embeddedNavigation ? rootNavigation : undefined}',
    );
    expect(rootSource).toContain('<BottomNavigation');
    expect(rootSource).toContain('selectedRoute={primaryRoute}');
  });

  it('keeps the primary route separate from the secondary validation mode', () => {
    expect(rootSource).toContain('useState<PrimaryRoute>(INITIAL_PRIMARY_ROUTE)');
    expect(rootSource).toContain('DEV_VALIDATION_SURFACE ?? INITIAL_URL_PREVIEW_VALIDATION_MODE');
    expect(rootSource).toContain('useValidationMap={DEV_VALIDATION_SURFACE != null}');
    expect(selectPrimaryRoute('archive')).toBe('archive');
    expect(selectPrimaryRoute('queue')).toBe('queue');
  });
});

describe('Native course schedule and independent notification inbox', () => {
  it('keeps extraction work in the inbox, not the execution-queue tab', () => {
    expect(queueIndexSource).toContain(
      "export { ExecutionQueueScreen } from './execution-queue-screen';",
    );
    expect(rootSource).toContain("from './src/features/execution-queue'");
    expect(rootSource).toContain("if (route === 'queue') {");
    expect(rootSource).toContain('<ExecutionQueueScreen');
    expect(rootSource).toMatch(
      /visible=\{\s*route === 'queue'\s*&&\s*primaryContentVisible\s*&&\s*!notificationsOpen\s*&&\s*!settingsOpen\s*\}/,
    );
    expect(rootSource).toContain("selected={route === 'queue'}");
    // Check the navigation itself: a guard on only the home FAB leaves the footer visible.
    const navigationVisibility = rootSource.match(/const navigationVisible =([\s\S]*?);/)?.[1];
    expect(navigationVisibility).toContain("primaryRoute !== 'queue' || courseHomePresentation");
    expect(rootSource).toContain('onOpenAuth={onOpenAuth}');
    expect(rootSource).toContain('queue={extractionQueue}');
    expect(rootSource).toContain('<ExtractionNotificationScreen');
    expect(queueScreenSource).toContain('<FeatureHeader');
    expect(queueScreenSource).toContain('일정 만들기');
    expect(queueScreenSource).toContain("[['calendar', '내 일정'], ['courses', '내 코스']]");
    expect(queueScreenSource).not.toContain('extraction-jobs');
  });

  it('keeps network and polling state outside the presentation screen', () => {
    expect(queueScreenSource).not.toMatch(/fetch\(|AsyncStorage|SecureStore|authorization|cookie/i);
    expect(rootSource).toContain('useExtractionQueue({');
    expect(rootSource).toContain('requestExtractionNotificationSummary');
  });

  it('does not expose notification settings when the push capability is disabled', () => {
    expect(rootSource).toMatch(
      /EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED === '1' &&\s*process\.env\.EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED === '1'/,
    );
    expect(rootSource).toContain('{extractionEnabled && extractionPushEnabled ? (');
  });
});

describe('Native software keyboard behavior (R15 / R17 / AC5)', () => {
  it('observes platform Keyboard show and hide events', () => {
    expect(keyboardSource).toContain("Keyboard.addListener('keyboardDidShow'");
    expect(keyboardSource).toContain("Keyboard.addListener('keyboardDidHide'");
    expect(keyboardSource).toContain('setVisible(true)');
    expect(keyboardSource).toContain('setVisible(false)');
  });

  it('removes every listener it registers', () => {
    expect(keyboardSource).toContain('showSubscription.remove();');
    expect(keyboardSource).toContain('hideSubscription.remove();');
  });

  it('never dismisses the keyboard or moves focus programmatically', () => {
    for (const source of [keyboardSource, navigationSource, rootSource]) {
      expect(source).not.toMatch(/Keyboard\.dismiss|\.blur\(\)|\.focus\(\)|autoFocus/);
    }
  });

  it('restores the same primary route because navigation visibility never resets it', () => {
    // R15 한정 계약입니다. keyboard visibility 토글이 route를 되돌리지 않는지만 봅니다.
    // R23의 close/MAP -> primary map 복귀는 별개 요구이고 후속 work item이 구현하므로
    // route reset 자체를 금지하지 않고 keyboard 경로에만 한정합니다.
    expect(rootSource).toContain('setPrimaryRoute(selectPrimaryRoute(nextRoute));');
    expect(rootSource).not.toMatch(/keyboardVisible[^\n]*setPrimaryRoute/);
    expect(rootSource).toContain('archiveCardDetailIntent === null');
    expect(rootSource).toContain("primaryContentMounted || surface === 'PLACE_RESOLUTION'");
  });
});

describe('Native place resolution surface composition (R23 / R25 / AC15 / AC26)', () => {
  it('mounts one route-neutral place session and owns the app surfaces at the root', () => {
    expect(APP_SURFACES).toEqual([
      'PRIMARY',
      'AUTH',
      'DEV_VALIDATION',
      'PLACE_RESOLUTION',
      'SHARE_TUTORIAL',
      'SHARE_TUTORIAL_REVIEW',
    ]);
    expect(initialAppSurface(null)).toBe('PRIMARY');
    expect(initialAppSurface('MAP')).toBe('PRIMARY');
    expect(initialAppSurface('URL_PREVIEW')).toBe('DEV_VALIDATION');
    expect(rootSource.match(/<PlaceCandidateSelectionApp/g) ?? []).toHaveLength(1);
    expect(rootSource).toContain("active={surface === 'PLACE_RESOLUTION'}");
    expect(placeAppSource).not.toMatch(/BottomNavigation|PrimaryRoute|setSurface|setPrimaryRoute/);
  });

  it('keeps home routing separate from the existing extraction session', () => {
    expect(rootSource).toContain(
      "onHomeAction={homeActionVisible ? () => selectPrimary('map') : undefined}",
    );
    expect(rootSource).toContain('placeSessionRef.current?.openUrlEntry();');
    expect(rootSource).toContain('findNodeHandle(event.currentTarget');
    expect(rootSource).toContain('AccessibilityInfo.setAccessibilityFocus');
    expect(rootSource).toContain('onModalDismissed={restoreExtractionActionFocus}');
    expect(rootSource).toContain('onRequestStarted={() => {');
    expect(rootSource).toContain('setExtractionModalOpen(false);');
    expect(rootSource).toContain('setExtractionFocusPending(false);');
    expect(rootSource).toContain("setSurface('PLACE_RESOLUTION');");
    expect(rootSource).toContain('archiveCardDetailIntent === null');
  });

  it('keeps the origin primary route and clears transient state on Back, share and close', () => {
    expect(rootSource).toContain("BackHandler.addEventListener('hardwareBackPress'");
    expect(rootSource).toContain('placeSessionRef.current?.abortAndClear();');
    expect(rootSource).toContain("setSurface('PRIMARY');");
    expect(rootSource).toContain("setSurface('DEV_VALIDATION');");
    expect(rootSource).not.toMatch(/onRequestStarted[^]*setPrimaryRoute/);
  });

  it('keeps the extraction action mounted without layout or accessibility exposure and restores it', () => {
    expect(rootSource).toContain('const navigationMounted =');
    expect(rootSource).toContain('extractionModalOpen ||');
    expect(rootSource).toContain('extractionFocusPending ||');
    expect(rootSource).toContain("surface === 'PLACE_RESOLUTION')");
    expect(rootSource).toContain("display: 'none'");
    expect(rootSource).toContain('accessibilityElementsHidden={!navigationVisible}');
    expect(rootSource).toContain(
      "importantForAccessibility={navigationVisible ? 'auto' : 'no-hide-descendants'}",
    );
    expect(rootSource).toContain('InteractionManager.runAfterInteractions');
    expect(rootSource).toContain('if (!extractionFocusPending || !navigationVisible)');
    expect(rootSource).toContain('AccessibilityInfo.setAccessibilityFocus');
    expect(rootSource.match(/restoreExtractionActionFocus\(\);/g) ?? []).toHaveLength(2);
    expect(rootSource).toContain('onModalDismissed={restoreExtractionActionFocus}');
    expect(rootSource).toContain('onInputProblem={showPlaceResolutionInputProblem}');
    expect(rootSource).not.toContain('onInputProblem={returnFromPlaceResolution}');
  });

  it('keeps presentation free of request, app navigation and persistence dependencies', () => {
    expect(placeScreenSource).not.toMatch(
      /resolution-request|BottomNavigation|PrimaryRoute|fetch\(|AsyncStorage|SecureStore|useQuery/,
    );
    expect(placeScreenSource).toContain('testID="place-selection-confirmation-bar"');
    expect(placeScreenSource).toContain('presentation.counts.selectable > 0');
    expect(placeScreenSource).toContain('paddingBottom: contentBottom');
  });
});

describe('Native saved-place save orchestration (PP-150 AC9 / AC10 / AC12)', () => {
  it('keeps auth transport private and composes only public auth and selection entries', () => {
    expect(placeAppSource).toContain("import { useNativeAuth } from '../auth';");
    expect(placeAppSource).not.toMatch(/\.\.\/auth\/(?:auth-|authenticated-resource-request)/);
    expect(rootSource).toContain('<PlaceCandidateSelectionApp');
    expect(rootSource).not.toMatch(/saveProof|idempotencyKey|Authorization|Bearer/);
  });

  it('preserves a warm selection return without auto-save and clears the lease on interruptions', () => {
    expect(rootSource).toContain("if (origin === 'PLACE_RESOLUTION') {");
    expect(rootSource).toContain("setSurface('PLACE_RESOLUTION');");
    expect(rootSource).toContain('placeAuthReturnPendingRef.current = false;');
    expect(rootSource).toContain('onAuthLoginRequested={() => {');
    expect(rootSource).toContain('onAuthPolicyRequested={() => {');
    expect(placeAppSource).toContain('void auth.login(loginReturnTarget);');
    expect(placeAppSource).toContain('saveController.start(response, presentation.commitment);');
    const selectPrimaryBlock = rootSource.slice(
      rootSource.indexOf('const selectPrimary = useCallback'),
      rootSource.indexOf('const openShareTutorial'),
    );
    expect(selectPrimaryBlock).toContain('placeAuthReturnPendingRef.current = false;');
    expect(selectPrimaryBlock).toContain('placeSessionRef.current?.abortAndClear();');
    expect(placeAppSource).toContain('active &&');
    expect(placeAppSource).toContain('}, [active, phase]);');
  });

  it('invalidates save attempts for background, principal, share and route interruption', () => {
    expect(placeAppSource).toContain('saveController.invalidatePrincipal();');
    expect(placeAppSource).toMatch(
      /if \(!active \|\| !auth\.savedPlaceRuntimeActive\) \{[^]*saveController\.cancel\(\);/,
    );
    expect(rootSource).toContain('placeSessionRef.current?.abortAndClear();');
    expect(placeAppSource).not.toMatch(
      /AsyncStorage|SecureStore|expo-notifications|from ['"].*\/notifications|localStorage/,
    );
  });
});

describe('Native standalone auth surface composition (PP-123 AC2 / AC3 / AC5)', () => {
  it('owns one provider, one auth surface and the exact memory-only origins at the root', () => {
    expect(postLoginRoutingSource).toContain(
      "type AuthPresentationOrigin = 'NONE' | 'MY_PAGE' | 'ARCHIVE' | 'PLACE_RESOLUTION';",
    );
    expect(rootSource.match(/<NativeAuthProvider/g) ?? []).toHaveLength(1);
    expect(rootSource.match(/<NativeAuthSurface/g) ?? []).toHaveLength(1);
    expect(rootSource).toContain("surface === 'AUTH'");
    expect(rootSource).toContain("openAuth('MY_PAGE')");
    expect(rootSource).toContain("openAuth('ARCHIVE')");
    expect(rootSource.match(/openAuth\('PLACE_RESOLUTION'\)/g) ?? []).toHaveLength(2);
    expect(rootSource).toMatch(/authOrigin === 'ARCHIVE'\s*\|\|\s*authOrigin === 'MY_PAGE'/);
  });

  it('correlates My Page success to one active generation and preserves dismiss focus', () => {
    expect(rootSource).toContain('openAuthPresentation(postLoginRoutingRef.current, origin)');
    expect(rootSource).toContain('routeNativeAuthReturn(postLoginRoutingRef.current, event)');
    expect(rootSource).toContain("decision.kind === 'open-post-login-tutorial'");
    expect(rootSource).toContain('closeAuthPresentation(postLoginRoutingRef.current)');
    expect(rootSource).toContain("if (origin === 'MY_PAGE') setAuthEntryFocusPending(true);");
    expect(rootSource).toContain('findNodeHandle(authEntryRef.current)');
    expect(rootSource).toContain('AccessibilityInfo.setAccessibilityFocus(target)');
  });

  it('uses cancel-first dismissal and consumes destructive in-flight phases', () => {
    expect(rootSource).toContain('phaseRef.current = auth.state.phase');
    expect(rootSource).toContain('const phase = phaseRef.current;');
    expect(rootSource).toContain("auth.state.phase === 'preparing-withdrawal'");
    expect(rootSource).toContain("auth.state.phase === 'withdrawing'");
    expect(rootSource).toContain('!auth.cancelWithdrawalConfirmation()');
    expect(rootSource).toContain("BackHandler.addEventListener('hardwareBackPress'");
  });
});

describe('Native share tutorial review composition (PP-143 R8 / R11 / AC5 / AC6)', () => {
  it('cold-starts the standalone harness only after exact development-only selection', () => {
    expect(selectShareTutorialReviewSurface('1', true, null)).toBe(true);
    expect(initialAppSurface(null, true)).toBe('SHARE_TUTORIAL_REVIEW');
    expect(initialAppSurface(null, false)).toBe('PRIMARY');
    expect(appSurfaceTopPadding('SHARE_TUTORIAL', 47)).toBe(0);
    expect(appSurfaceTopPadding('SHARE_TUTORIAL_REVIEW', 47)).toBe(0);
    expect(appSurfaceTopPadding('PRIMARY', 47)).toBe(47);
    expect(rootSource).toContain('<ShareTutorialReviewHarness');
    expect(rootSource).toContain('renderResultPreview={renderShareTutorialResultPreview}');
    expect(rootSource).toContain("from './src/features/share-tutorial';");
  });

  it('keeps existing validation selectors ahead of the tutorial review flag', () => {
    expect(selectShareTutorialReviewSurface('1', true, 'MAP')).toBe(false);
    expect(selectShareTutorialReviewSurface('1', true, 'URL_PREVIEW')).toBe(false);
    expect(initialAppSurface('MAP', true)).toBe('PRIMARY');
    expect(initialAppSurface('URL_PREVIEW', true)).toBe('DEV_VALIDATION');
  });

  it('does not compose the incoming-share lifecycle while tutorial review owns the root', () => {
    expect(rootSource).toMatch(
      /if \(SHARE_TUTORIAL_REVIEW_ENABLED\) \{\s*shareController\.dispose\(\);\s*return undefined;\s*\}\s*shareController\.activate\(\);/,
    );
    expect(rootSource).toContain("setSurface('DEV_VALIDATION');");
    expect(rootSource).toContain("setMode('URL_PREVIEW');");
  });

  it('keeps the tutorial outside product navigation while preserving root provider ownership', () => {
    expect(rootSource).toContain('archiveCardDetailIntent === null');
    expect(rootSource).toContain('renderResultPreview={renderShareTutorialResultPreview}');
    expect(rootSource).toContain('<PlaceCandidateTutorialPreview onTutorialShare={onShare} />');
    expect(rootSource.match(/<NativeAuthProvider/g) ?? []).toHaveLength(1);
    expect(rootSource.match(/<SafeAreaProvider>/g) ?? []).toHaveLength(1);
    expect(rootSource.match(/<QueryClientProvider/g) ?? []).toHaveLength(1);
    expect(rootSource.match(/<AppErrorBoundary>/g) ?? []).toHaveLength(1);
  });
});

describe('Native My Page share tutorial composition (AC4 / AC5 / AC6 / AC7)', () => {
  it('composes only public feature entries at the app root', () => {
    expect(rootSource).toContain("from './src/features/my-info';");
    expect(rootSource).toContain("from './src/features/share-tutorial';");
    expect(rootSource).not.toMatch(/from ['"]\.\/src\/features\/(?:my-info|share-tutorial)\//);
    expect(rootSource).toContain('<ShareTutorialScreen');
    expect(rootSource).toMatch(
      /onOpenShareTutorial=\{createManualShareTutorialEntry\(\s*onOpenShareTutorial,\s*'MANUAL_MY_PAGE',\s*\)\}/,
    );
  });

  it('keeps manual My Page exit focus while post-login exit is selected by origin', () => {
    expect(rootSource).toContain("setSurface('SHARE_TUTORIAL');");
    expect(rootSource).toContain(
      'const decision = exitShareTutorial(postLoginRoutingRef.current);',
    );
    expect(rootSource).toContain('setPrimaryRoute(decision.route);');
    expect(rootSource).toContain('setShareTutorialFocusTarget(');
    expect(rootSource).toContain('decision.restoreManualEntryFocus &&');
    expect(rootSource).toMatch(
      /primaryRoute === 'map' && homeSubpageOpen\s*\? 'map'\s*: decision.route/,
    );
    expect(postLoginRoutingSource).toContain(
      "route: postLogin ? 'map' : archive ? 'archive' : 'me'",
    );
    expect(rootSource).toContain("shareTutorialFocusTarget === 'archive'");
    expect(rootSource).toContain('? archiveTutorialEntryRef.current');
    expect(rootSource).toContain(': shareTutorialEntryRef.current');
    expect(rootSource).toContain('AccessibilityInfo.setAccessibilityFocus(target);');
  });

  it('keeps persistence and feature-owned side effects out of the new composition', () => {
    expect(rootSource).not.toMatch(
      /tutorial[^\n]*(?:AsyncStorage|SecureStore|fetch\(|Linking\.openURL|Clipboard|analytics)/i,
    );
  });
});

describe('Native root composition (R6 / R7 / R24 / AC2 / AC11)', () => {
  it('creates one stable Query client through a lazy initializer', () => {
    expect(rootSource).toContain('const [queryClient] = useState(() => new QueryClient());');
    expect(rootSource).not.toMatch(/^\s*const queryClient = new QueryClient\(\);/m);
    expect(rootSource.match(/<QueryClientProvider/g) ?? []).toHaveLength(1);
    expect(rootSource.match(/<SafeAreaProvider>/g) ?? []).toHaveLength(1);
  });

  it('adds no global policy, persistence, devtools or dummy query', () => {
    expect(rootSource).not.toMatch(
      /defaultOptions|persistQueryClient|ReactQueryDevtools|useQuery\(|queryKey|staleTime|retry:/,
    );
  });

  it('owns the error boundary and StatusBar at the root', () => {
    expect(rootSource).toContain('<StatusBar barStyle="dark-content" />');
    expect(rootSource).toContain('<AppErrorBoundary>');
    expect(rootSource.match(/<AppErrorBoundary>/g) ?? []).toHaveLength(1);
  });

  it('shows a safe Korean fallback with a retry action and no raw error', () => {
    expect(boundarySource).toContain("const FALLBACK_TITLE = '화면을 표시하지 못했습니다';");
    expect(boundarySource).toContain("const FALLBACK_DESCRIPTION = '잠시 후 다시 시도해 주세요.';");
    expect(boundarySource).toContain("const RETRY_LABEL = '다시 시도';");
    expect(boundarySource).toContain('accessibilityRole="alert"');
    expect(boundarySource).toContain('this.setState({ hasError: false });');
  });

  it('never renders or forwards raw error message, stack or digest', () => {
    expect(boundarySource).not.toMatch(
      /error\.message|error\.stack|error\.digest|\{error\}|console\.|JSON\.stringify/,
    );
    expect(boundarySource).toContain('componentDidCatch(_error: Error, _info: ErrorInfo): void');
  });
});
