import { nativeLightTokens } from '@pinpop/design-system/native';
import {
  buttonSizeMatrix,
  buttonTokenMatrix,
  lightTokens,
  type ButtonSize,
  type ButtonState,
  type ButtonVariant,
} from '@pinpop/design-system/tokens';
import { describe, expect, it } from 'vitest';

import {
  dispatchStatusAnnouncement,
  getScenarioButtonVariant,
  getStatusLiveRegion,
  shouldAnnounceTransition,
  shouldRestoreRetryFocus,
} from '../../features/map/map-validation-accessibility';
import { createNativeButtonStyle, createNativeSurfaceStyle, createNativeTextStyle } from './styles';
import buttonSource from './button.tsx?raw';
import localMapCanvasSource from '../../features/map/local-map-canvas.tsx?raw';
import mapValidationSource from '../../features/map/map-validation-screen.tsx?raw';

const BUTTON_STATES: readonly ButtonState[] = ['default', 'pressed', 'disabled'];

describe('Native design-system primitives', () => {
  it('keeps the canvas and type scale while applying the approved Native action palette', () => {
    expect(nativeLightTokens.color.canvas).toBe(lightTokens.color.canvas);
    expect(nativeLightTokens.color.surface).toBe(lightTokens.color.surface);
    expect(nativeLightTokens.typography).toEqual(lightTokens.typography);
    expect(nativeLightTokens.color.primary).toBe('#6B4632');
    expect(nativeLightTokens.color.primaryPressed).toBe('#513321');
    expect(nativeLightTokens.color.onPrimary).toBe('#FFFDF8');
  });

  it.each(Object.keys(buttonTokenMatrix) as ButtonVariant[])(
    'maps every %s Button state to the approved token matrix',
    (variant) => {
      for (const state of BUTTON_STATES) {
        const styles = createNativeButtonStyle(variant, 'md', state);
        const tokens = buttonTokenMatrix[variant][state];

        expect(styles.container.backgroundColor).toBe(nativeLightTokens.color[tokens.background]);
        expect(styles.container.borderColor).toBe(nativeLightTokens.color[tokens.border]);
        expect(styles.container.borderWidth).toBe(tokens.borderWidth);
        expect(styles.label.color).toBe(nativeLightTokens.color[tokens.foreground]);

        const pressedInset = buttonTokenMatrix[variant].pressed.pressedInset;

        if (state === 'pressed' && pressedInset != null) {
          expect(styles.inset).toMatchObject({
            borderColor: nativeLightTokens.color[pressedInset],
            borderWidth: 2,
            position: 'absolute',
          });
        } else {
          expect(styles.inset).toBeNull();
        }
      }
    },
  );

  it.each(Object.keys(buttonSizeMatrix) as ButtonSize[])(
    'maps the %s Button size without shrinking the outer target',
    (size) => {
      const styles = createNativeButtonStyle('primary', size, 'default');
      const dimensions = buttonSizeMatrix[size];

      expect(styles.container.minHeight).toBe(dimensions.minHeight);
      expect(styles.container.minWidth).toBe(44);
      expect(styles.container.minHeight).toBeGreaterThanOrEqual(44);
    },
  );

  it('maps text-role metrics before the shared Text primitive applies its final KakaoOTF family', () => {
    for (const role of ['title', 'body', 'label', 'caption'] as const) {
      const style = createNativeTextStyle(role, 'contentPrimary');
      const typography = nativeLightTokens.typography[role];

      expect(style).toEqual({
        color: nativeLightTokens.color.contentPrimary,
        fontSize: typography.fontSize,
        fontWeight: typography.fontWeight,
        lineHeight: typography.lineHeight,
      });
    }

    expect(createNativeSurfaceStyle('canvas').backgroundColor).toBe(nativeLightTokens.color.canvas);
    expect(createNativeSurfaceStyle('panel').backgroundColor).toBe(nativeLightTokens.color.surface);
  });

  it('exposes native button accessibility role and merged disabled state', () => {
    expect(buttonSource).toContain('accessibilityRole="button"');
    expect(buttonSource).toContain('accessibilityState={{ ...accessibilityState, disabled }}');
  });
});

describe('Native map chrome accessibility contract', () => {
  it('maps normal statuses to a polite live region and errors to assertive', () => {
    for (const status of ['ready', 'loading', 'empty', 'fallback'] as const) {
      expect(getStatusLiveRegion(status)).toBe('polite');
    }

    expect(getStatusLiveRegion('error')).toBe('assertive');
  });

  it('announces once per scenario/status/message transition', () => {
    const first = { message: 'm', scenario: 'ready', status: 'ready' } as const;

    expect(shouldAnnounceTransition(null, first)).toBe(true);
    expect(shouldAnnounceTransition(first, { ...first })).toBe(false);
    expect(shouldAnnounceTransition(first, { ...first, message: 'changed' })).toBe(true);
    expect(shouldAnnounceTransition(first, { ...first, status: 'error' })).toBe(true);
    expect(shouldAnnounceTransition(first, { ...first, scenario: 'empty' })).toBe(true);
  });

  it('dispatches the initial iOS announcement only after the renderer becomes terminal', () => {
    const messages: string[] = [];
    const current = {
      message: 'Synthetic POI 건물 3개를 표시 중입니다.',
      scenario: 'ready',
      status: 'ready',
    } as const;

    let previous = dispatchStatusAnnouncement({
      announce: (message) => messages.push(message),
      current,
      platform: 'ios',
      previous: null,
      rendererStatus: 'initializing',
    });

    expect(previous).toBeNull();
    expect(messages).toEqual([]);

    previous = dispatchStatusAnnouncement({
      announce: (message) => messages.push(message),
      current,
      platform: 'ios',
      previous,
      rendererStatus: 'ready',
    });

    expect(previous).toEqual(current);
    expect(messages).toEqual([current.message]);
  });

  it('replaces intermediate initializing tuples and emits only the latest terminal tuple', () => {
    const messages: string[] = [];
    const loading = {
      message: '첫 번째 초기화 상태',
      scenario: 'loading',
      status: 'loading',
    } as const;
    const empty = {
      message: '최신 빈 상태',
      scenario: 'empty',
      status: 'empty',
    } as const;

    let previous = dispatchStatusAnnouncement({
      announce: (message) => messages.push(message),
      current: loading,
      platform: 'ios',
      previous: null,
      rendererStatus: 'initializing',
    });

    expect(previous).toBeNull();
    expect(messages).toEqual([]);

    previous = dispatchStatusAnnouncement({
      announce: (message) => messages.push(message),
      current: empty,
      platform: 'ios',
      previous,
      rendererStatus: 'initializing',
    });

    expect(previous).toBeNull();
    expect(messages).toEqual([]);

    previous = dispatchStatusAnnouncement({
      announce: (message) => messages.push(message),
      current: empty,
      platform: 'ios',
      previous,
      rendererStatus: 'ready',
    });

    expect(previous).toEqual(empty);
    expect(messages).toEqual([empty.message]);
  });

  it('dedupes terminal rerenders and immediately emits a distinct terminal scenario', () => {
    const messages: string[] = [];
    const ready = { message: '준비 완료', scenario: 'ready', status: 'ready' } as const;
    const empty = { message: '빈 상태', scenario: 'empty', status: 'empty' } as const;

    let previous = dispatchStatusAnnouncement({
      announce: (message) => messages.push(message),
      current: ready,
      platform: 'ios',
      previous: null,
      rendererStatus: 'ready',
    });

    expect(previous).toEqual(ready);
    expect(messages).toEqual([ready.message]);

    previous = dispatchStatusAnnouncement({
      announce: (message) => messages.push(message),
      current: { ...ready },
      platform: 'ios',
      previous,
      rendererStatus: 'ready',
    });

    expect(previous).toEqual(ready);
    expect(messages).toEqual([ready.message]);

    previous = dispatchStatusAnnouncement({
      announce: (message) => messages.push(message),
      current: empty,
      platform: 'ios',
      previous,
      rendererStatus: 'ready',
    });

    expect(previous).toEqual(empty);
    expect(messages).toEqual([ready.message, empty.message]);
  });

  it('resets retry dedupe and emits the first matching terminal tuple after retry', () => {
    const messages: string[] = [];
    const ready = { message: '준비 완료', scenario: 'ready', status: 'ready' } as const;

    let previous = dispatchStatusAnnouncement({
      announce: (message) => messages.push(message),
      current: ready,
      platform: 'ios',
      previous: null,
      rendererStatus: 'ready',
    });

    expect(previous).toEqual(ready);
    expect(messages).toEqual([ready.message]);

    previous = null;
    previous = dispatchStatusAnnouncement({
      announce: (message) => messages.push(message),
      current: ready,
      platform: 'ios',
      previous,
      rendererStatus: 'initializing',
    });

    expect(previous).toBeNull();
    expect(messages).toEqual([ready.message]);

    previous = dispatchStatusAnnouncement({
      announce: (message) => messages.push(message),
      current: ready,
      platform: 'ios',
      previous,
      rendererStatus: 'ready',
    });

    expect(previous).toEqual(ready);
    expect(messages).toEqual([ready.message, ready.message]);
  });

  it('emits a terminal renderer error without leaking a stale ready announcement', () => {
    const messages: string[] = [];
    const staleReady = { message: '오래된 준비 상태', scenario: 'ready', status: 'ready' } as const;
    const rendererError = {
      message: '렌더러 초기화에 실패했습니다.',
      scenario: 'ready',
      status: 'error',
    } as const;

    let previous = dispatchStatusAnnouncement({
      announce: (message) => messages.push(message),
      current: staleReady,
      platform: 'ios',
      previous: null,
      rendererStatus: 'initializing',
    });
    previous = dispatchStatusAnnouncement({
      announce: (message) => messages.push(message),
      current: rendererError,
      platform: 'ios',
      previous,
      rendererStatus: 'error',
    });

    expect(previous).toEqual(rendererError);
    expect(messages).toEqual([rendererError.message]);
  });

  it('emits the same terminal iOS error once again after retry resets dedupe', () => {
    const messages: string[] = [];
    const rendererError = {
      message: '렌더러 초기화에 실패했습니다.',
      scenario: 'ready',
      status: 'error',
    } as const;

    let previous = dispatchStatusAnnouncement({
      announce: (message) => messages.push(message),
      current: rendererError,
      platform: 'ios',
      previous: null,
      rendererStatus: 'error',
    });

    expect(previous).toEqual(rendererError);
    expect(messages).toEqual([rendererError.message]);

    previous = dispatchStatusAnnouncement({
      announce: (message) => messages.push(message),
      current: rendererError,
      platform: 'ios',
      previous,
      rendererStatus: 'error',
    });

    expect(previous).toEqual(rendererError);
    expect(messages).toEqual([rendererError.message]);

    previous = null;
    previous = dispatchStatusAnnouncement({
      announce: (message) => messages.push(message),
      current: rendererError,
      platform: 'ios',
      previous,
      rendererStatus: 'initializing',
    });

    expect(previous).toBeNull();
    expect(messages).toEqual([rendererError.message]);

    previous = dispatchStatusAnnouncement({
      announce: (message) => messages.push(message),
      current: rendererError,
      platform: 'ios',
      previous,
      rendererStatus: 'error',
    });

    expect(previous).toEqual(rendererError);
    expect(messages).toEqual([rendererError.message, rendererError.message]);
  });

  it('never invokes the manual announcement sink on Android', () => {
    const messages: string[] = [];
    const rendererError = {
      message: '렌더러 초기화에 실패했습니다.',
      scenario: 'ready',
      status: 'error',
    } as const;

    const previous = dispatchStatusAnnouncement({
      announce: (message) => messages.push(message),
      current: rendererError,
      platform: 'android',
      previous: null,
      rendererStatus: 'error',
    });

    expect(previous).toBeNull();
    expect(messages).toEqual([]);
  });

  it('restores accessibility focus only after a requested retry reaches a terminal state', () => {
    expect(shouldRestoreRetryFocus(false, 'ready')).toBe(false);
    expect(shouldRestoreRetryFocus(true, 'initializing')).toBe(false);
    expect(shouldRestoreRetryFocus(true, 'ready')).toBe(true);
    expect(shouldRestoreRetryFocus(true, 'error')).toBe(true);
  });

  it('maps selected and retry scenarios to primary and other scenarios to secondary', () => {
    expect(getScenarioButtonVariant(false, true)).toBe('primary');
    expect(getScenarioButtonVariant(true, false)).toBe('primary');
    expect(getScenarioButtonVariant(false, false)).toBe('secondary');
  });

  it('wires the persistent summary, deduped announcements and retry focus into the composite', () => {
    expect(mapValidationSource).toContain(
      'accessibilityLiveRegion={getStatusLiveRegion(presentation.status)}',
    );
    expect(mapValidationSource).toContain('dispatchStatusAnnouncement({');
    expect(mapValidationSource).toContain(
      'announce: (message) => AccessibilityInfo.announceForAccessibility(message)',
    );
    expect(mapValidationSource).toContain('previous: lastAnnouncementRef.current');
    // PP-44 feeds the same PP-40 terminal gate a provider-aware status so the
    // iOS announcement is not suppressed for the whole provider session; the
    // dedupe and gating semantics are unchanged.
    expect(mapValidationSource).toContain('rendererStatus: announcementRendererStatus,');
    expect(mapValidationSource).toMatch(
      /const retryRenderer = useCallback\(\(\) => \{\s*retryFocusPendingRef\.current = true;\s*lastAnnouncementRef\.current = null;/,
    );
    expect(mapValidationSource).toContain(
      'shouldRestoreRetryFocus(retryFocusPendingRef.current, rendererStatus)',
    );
    expect(mapValidationSource).toContain(
      "AccessibilityInfo.sendAccessibilityEvent(statusNode, 'focus')",
    );
    expect(mapValidationSource).toContain(
      '<Button label="렌더러 다시 시작" onPress={retryRenderer} />',
    );
  });

  it('cancels a pending retry focus restore when a non-retry scenario is chosen', () => {
    // PP-44 R18 routes the `retry` control through the provider budget while a
    // provider session exists, so the local branch is now guarded. Either
    // pending focus path is cancelled before a non-retry scenario transition.
    expect(mapValidationSource).toMatch(
      /if \(option\.id === 'retry'\) \{\s*retryRenderer\(\);\s*return;\s*\}\s*retryFocusPendingRef\.current = false;\s*providerRetryFocusPendingRef\.current = false;/,
    );
    expect(mapValidationSource).toMatch(
      /retryFocusPendingRef\.current = false;\s*providerRetryFocusPendingRef\.current = false;[\s\S]{0,640}?setScenarioState\(\(current\) => transitionNativeMapScenario\(current, option\.id\)\)/,
    );
  });

  it('exposes each scenario description through the Button accessibility contract', () => {
    expect(mapValidationSource).toContain('accessibilityHint={option.description}');
    expect(buttonSource).toContain('...props');
    expect(buttonSource).toContain('<Pressable');
  });

  it('requests one focus restoration for every retry path per R17', () => {
    expect(mapValidationSource).toMatch(
      /const retryRenderer = useCallback\(\(\) => \{\s*retryFocusPendingRef\.current = true;/,
    );
  });
});

describe('Native map chrome token consumption', () => {
  it('keeps the migrated chrome free of hard-coded colors', () => {
    expect(mapValidationSource).not.toMatch(/#[0-9a-f]{3,8}/i);
    expect(localMapCanvasSource).not.toMatch(/#[0-9a-f]{3,8}/i);
    expect(localMapCanvasSource).not.toContain('border-white');
    expect(localMapCanvasSource).not.toContain('text-white');
    expect(localMapCanvasSource).toContain('style={NATIVE_MAP_MARKER_STYLES.badge}');
    expect(localMapCanvasSource).toContain('NATIVE_MAP_MARKER_STYLES.content,');
    expect(localMapCanvasSource).toContain('fontFamily: resolveNativeKakaoOtfFamily');
    expect(localMapCanvasSource).toContain('style={NATIVE_MAP_MARKER_STYLES.pointer}');
  });

  it('paints the safe-area container with the canvas token and keeps enlarged chrome scrollable', () => {
    expect(mapValidationSource).toMatch(
      /safeArea: \{\s*backgroundColor: nativeLightTokens\.color\.canvas,/,
    );
    expect(mapValidationSource).toContain(
      '<ScrollView contentContainerStyle={styles.scrollContent} style={styles.scroll}>',
    );
    expect(mapValidationSource).toMatch(/scrollContent: \{\s*flexGrow: 1,\s*\}/);
    expect(mapValidationSource).toMatch(/mapFrame: \{\s*flex: 1,\s*minHeight: 400,/);
    // PP-108 R24: SafeArea owner는 app root 하나뿐입니다. 이 화면은 provider를 만들지 않고
    // root가 제공하는 inset만 소비합니다. Vertical inset은 root의 mode switch와 Bottom
    // Navigation이 소유하므로 이 화면이 다시 적용하면 지도가 두 번 밀립니다. Horizontal
    // inset은 attribution이 계속 소비합니다. canvas 토큰 컨테이너 계약은 유지합니다.
    expect(mapValidationSource).toContain('<View style={styles.safeAreaProvider}>');
    expect(mapValidationSource).not.toContain('<SafeAreaProvider');
    expect(mapValidationSource).toContain('const insets = useSafeAreaInsets();');
    expect(mapValidationSource).not.toContain('paddingBottom: insets.bottom');
    expect(mapValidationSource).not.toContain('paddingTop: insets.top');
    expect(mapValidationSource).toContain('left: insets.left, right: insets.right');
    expect(mapValidationSource).toMatch(
      /safeAreaProvider: \{\s*backgroundColor: nativeLightTokens\.color\.canvas,/,
    );
    expect(mapValidationSource).not.toContain('SafeAreaView');
    expect(mapValidationSource).not.toContain('StatusBar.currentHeight');
  });

  it('keeps the renderer boundary untouched by consuming the canvas through unchanged props', () => {
    // PP-44 feeds the canvas the arbitrated overlay so the renderer draws the
    // same footprints the status surface reports; the local renderer callbacks
    // and revision prop are unchanged.
    expect(mapValidationSource).toContain('presentation={canvasPresentation}');
    expect(mapValidationSource).toContain('rendererRevision={scenarioState.rendererRevision}');
    expect(mapValidationSource).toContain('onReady={handleReady}');
    expect(mapValidationSource).toContain('onRendererError={handleRendererError}');
  });
});
