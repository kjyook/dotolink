import { describe, expect, it } from 'vitest';

import {
  INITIAL_URL_PREVIEW_VALIDATION_MODE,
  resetUrlPreviewValidationMode,
  selectUrlPreviewValidationMode,
} from './validation-mode';
import { selectDevValidationSurface } from '../../app/dev-validation-surface';
import indexSource from '../../../index.ts?raw';
import requestSource from './preview-request.ts?raw';
import screenSource from './url-preview-screen.tsx?raw';
import rootSource from '../../../App.tsx?raw';
import modeSource from './validation-mode.ts?raw';
import packageSource from '../../../package.json?raw';
import portSource from '../share-intent/expo-sharing-port.ts?raw';
import entrySource from '../share-intent/share-entry.ts?raw';
import intakeSource from '../share-intent/share-intake.ts?raw';
import controllerSource from '../share-intent/share-preview-controller.ts?raw';
import archiveSource from '../archive/archive-screen.tsx?raw';
import myInfoSource from '../my-info/my-info-screen.tsx?raw';

describe('Native app root composition', () => {
  it('uses the product Map home by default and retains the validation map behind the dev selector', () => {
    expect(INITIAL_URL_PREVIEW_VALIDATION_MODE).toBe('MAP');
    expect(resetUrlPreviewValidationMode()).toBe('MAP');
    expect(selectUrlPreviewValidationMode('URL_PREVIEW')).toBe('URL_PREVIEW');
    expect(selectUrlPreviewValidationMode('MAP')).toBe('MAP');
    expect(rootSource).toContain(
      "import { MapHomeScreen, MapValidationScreen } from './src/features/map'",
    );
    expect(rootSource).toContain("mode === 'URL_PREVIEW' ? (");
    // R19/R32: map은 archive/me/queue를 모두 분기한 뒤의 fallback입니다.
    expect(rootSource).toContain("if (route === 'archive') {");
    expect(rootSource).toContain("if (route === 'me') {");
    expect(rootSource).toContain("if (route === 'queue') {");
    expect(rootSource).toContain('<ExecutionQueueScreen');
    // fallback 구조를 문자열이 아니라 분기 순서로 고정합니다. destination 분기 뒤에 조건
    // 없는 map return이 와야 map route에서 제품/validation map이 선택됩니다.
    expect(rootSource).toContain('{useValidationMap ? (');
    expect(rootSource).toContain('<MapValidationScreen');
    expect(rootSource).toContain('<MapHomeScreen');
  });

  it('fails the Native validation cold-start selector closed outside exact development values', () => {
    expect(selectDevValidationSurface('MAP', true)).toBe('MAP');
    expect(selectDevValidationSurface('URL_PREVIEW', true)).toBe('URL_PREVIEW');
    expect(selectDevValidationSurface(undefined, true)).toBeNull();
    expect(selectDevValidationSurface('', true)).toBeNull();
    expect(selectDevValidationSurface('map', true)).toBeNull();
    expect(selectDevValidationSurface('MAP ', true)).toBeNull();
    expect(selectDevValidationSurface('MAP', false)).toBeNull();
    expect(selectDevValidationSurface('URL_PREVIEW', false)).toBeNull();
    expect(rootSource).toContain('DEV_VALIDATION_SURFACE != null');
  });

  it('keeps archive and my-info content regions without false container a11y claims', () => {
    // R20. RN에는 Web region landmark에 대응하는 role이 없고 컨테이너에 `accessible`을 주면
    // iOS가 자식을 흡수합니다. 노출되지 않는 label을 달아 계약이 충족된 것처럼 보이게 하지
    // 않고, heading만 실제 semantics를 갖고 region은 구조적 container로 둡니다.
    const archiveContainer = archiveSource.match(/<Surface[^>]*style=\{styles\.root\}[^>]*>/)?.[0];
    const myInfoContainer = myInfoSource.match(
      /<ScrollView[^>]*contentContainerStyle=\{styles\.content\}[^>]*>/,
    )?.[0];
    for (const container of [archiveContainer, myInfoContainer]) {
      expect(container).toBeDefined();
      expect(container).not.toMatch(/\baccessible(?:\s|=)|accessibility(?:Label|Role)=/);
    }
    expect(archiveSource).not.toContain('<FeatureHeader');
    expect(archiveSource).toContain('장소명, 주소, 키워드 검색');
    expect(myInfoSource).toContain(
      '<FeatureHeader appearance="my-room" leading={<DotoLinkLogo />} title="내 정보" />',
    );
  });

  it('provides an always-available accessible My Page tutorial action without side effects', () => {
    const accessibleName = myInfoSource.match(/accessibilityLabel=\{translateText\('([^']+)'\)\}/)?.[1];

    expect(accessibleName?.trim().length).toBeGreaterThan(0);
    expect(myInfoSource).toContain('accessibilityRole="button"');
    expect(myInfoSource).toContain('minHeight: 44');
    expect(myInfoSource).toContain('onPress={onOpenShareTutorial}');
    expect(myInfoSource).toContain('{children}');
    expect(myInfoSource).not.toMatch(
      /from ['"][^'"]*share-tutorial|AsyncStorage|SecureStore|fetch\(|Linking|Clipboard|analytics/i,
    );
  });

  it('keeps shell insets and delegates edge-to-edge map and enabled MyHome backgrounds', () => {
    // R22로 validation switch가 archive/me에서 숨겨지므로 switch가 top inset을 들고 있으면
    // 일반 화면은 shell inset을 사용하고 map/MyHome은 header와 하위 화면에 inset을 전달합니다.
    expect(rootSource).toMatch(/appSurfaceTopPadding\(\s*surface,\s*insets\.top,/);
    expect(rootSource).toMatch(
      /primaryRoute === 'me' &&\s*myHomeEnabled\(process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED\)/,
    );
    expect(rootSource).toContain('topInset={primaryTopInset}');
    expect(rootSource).not.toMatch(/styles\.switch, \{ paddingTop: insets\.top/);
  });

  it('registers the app root through the existing basemap owner in every build', () => {
    expect(indexSource).toContain("import App from './App'");
    expect(indexSource).toContain('const Root = createBasemapRoot(App);');
    expect(indexSource).toContain('registerRootComponent(Root);');
    expect(indexSource).not.toMatch(/AppRegistry\.(registerComponent|registerRunnable)\s*\(/);
  });

  it('keeps the app root as the only cross-feature composition point (R3a)', () => {
    const featureSources = `${screenSource}\n${requestSource}\n${modeSource}`;
    expect(featureSources).not.toContain('share-intent');
    expect(controllerSource).toContain("from '../url-preview'");
    expect(controllerSource).not.toContain("from '../url-preview/preview-request'");
    expect(rootSource).toContain("from './src/features/share-intent'");
    expect(rootSource).toContain("from './src/features/url-preview'");
  });

  it('provides an accessible MAP and URL_PREVIEW switch only inside the dev harness', () => {
    expect(modeSource).toContain("URL_PREVIEW_VALIDATION_MODES = ['MAP', 'URL_PREVIEW']");
    expect(rootSource).toContain('<SafeAreaProvider>');
    expect(rootSource).not.toContain('SafeAreaProvider style=');
    expect(rootSource).not.toContain('switchSafeArea');
    expect(rootSource).toContain('accessibilityLabel="MAP 지도 모드"');
    expect(rootSource).toContain('accessibilityLabel="URL_PREVIEW URL Preview 모드"');
    expect(rootSource).toContain('accessibilityRole="toolbar"');
    expect(rootSource).toContain("selected: mode === 'MAP'");
    expect(rootSource).toContain("selected: mode === 'URL_PREVIEW'");
  });

  it('does not add persistence, analytics, query keys or client logging', () => {
    const source = `${rootSource}\n${screenSource}\n${requestSource}\n${portSource}\n${entrySource}\n${intakeSource}\n${controllerSource}`;
    expect(source).not.toMatch(
      /localStorage|sessionStorage|indexedDB|AsyncStorage|SecureStore|useQuery|queryKey|console\.|analytics|sendBeacon|crashReporter/,
    );
  });

  it('pins the raw Expo sharing adapter without resolved or network-capable helpers', () => {
    expect(packageSource).toContain('"expo-sharing": "~57.0.8"');
    expect(portSource).toContain(
      "import { clearSharedPayloads, getSharedPayloads } from 'expo-sharing'",
    );
    expect(`${rootSource}\n${portSource}\n${entrySource}\n${intakeSource}`).not.toMatch(
      /getResolvedSharedPayloadsAsync|useIncomingShare|resolvedSharedPayloads/,
    );
  });

  it('keeps request ownership, share generations and keyed snapshots in the root', () => {
    expect(rootSource).toContain('createSharePreviewController(createPreviewRequestCoordinator())');
    expect(rootSource).toContain('key={screenSnapshot.revision}');
    expect(rootSource).toContain('requestCoordinator={shareController.requestCoordinator}');
    expect(rootSource).toContain('shareController.releaseShareSnapshot()');
    expect(rootSource).toContain('onManualInteraction={handleManualInteraction}');
    expect(screenSource).not.toContain('createPreviewRequestCoordinator');
    expect(screenSource).toContain('requestCoordinator.begin()');
    expect(screenSource).toContain("useState<'live' | NativeDevFixtureId>('live')");
  });

  it('hands one completed candidate save to a fresh Archive root state', () => {
    const callbackStart = rootSource.indexOf('const completePlaceResolutionSave = useCallback');
    const callbackEnd = rootSource.indexOf('const showPlaceResolutionInputProblem', callbackStart);
    const callback = rootSource.slice(callbackStart, callbackEnd);
    const requiredInOrder = [
      'placeAuthReturnPendingRef.current = false;',
      'placeSessionRef.current?.abortAndClear();',
      'authReturnSuppressedRef.current = true;',
      'setAuthPresentationGeneration(null);',
      "updateAuthOrigin('NONE');",
      'setArchiveCardDetailIntent(null);',
      'setExtractionModalOpen(false);',
      'setExtractionFocusPending(false);',
      'setArchiveInvalidationGeneration((generation) => generation + 1);',
      "setPrimaryRoute('archive');",
      "setSurface('PRIMARY');",
    ];
    let position = -1;
    for (const statement of requiredInOrder) {
      const next = callback.indexOf(statement);
      expect(next).toBeGreaterThan(position);
      position = next;
    }
    expect(rootSource).toContain('onSaveCompleted={completePlaceResolutionSave}');
    expect(rootSource).toContain('archiveInvalidationGeneration={archiveInvalidationGeneration}');
    expect(rootSource).toContain('archiveController.invalidate();');
  });

  it('keeps fixture UI and data behind the native development gate', () => {
    expect(screenSource).toContain("typeof __DEV__ !== 'undefined' && __DEV__");
    expect(screenSource).toContain("await import('./dev-fixtures')");
    expect(screenSource).toContain('IS_NATIVE_DEVELOPMENT && !isShareDerivedFlow ? (');
    expect(screenSource).toContain(
      "IS_NATIVE_DEVELOPMENT && !isShareDerivedFlow && fixtureId !== 'live'",
    );
    expect(screenSource).not.toContain("{ id: 'ready-ten'");
  });

  it('renders caption and evidence as selectable text without HTML or Web APIs', () => {
    expect(screenSource).not.toContain('dangerouslySetInnerHTML');
    expect(screenSource).not.toContain('window.');
    expect(screenSource).toContain('{caption.text}');
    expect(screenSource).toContain('{field.evidence.quote}');
    expect(screenSource).toContain('response?.input.normalizedUrl');
    expect(screenSource).toContain('await Linking.openURL(sourceUrl)');
    expect(screenSource).toContain('setSourceLinkError(true)');
  });

  it('keeps URL editing and a new submit reachable while a request is loading', () => {
    expect(screenSource).not.toContain('editable={!isLoading}');
    expect(screenSource).not.toContain('disabled={isLoading || rawUrl.length === 0}');
    expect(screenSource).toContain(
      'disabled={rawUrl.trim().length === 0 || livePreviewUnavailable}',
    );
    expect(screenSource).toContain("isLoading ? '새 URL로 다시 요청'");
  });

  it('renders a typed disabled state instead of crashing when the native API base is unavailable', () => {
    expect(requestSource).toContain('string | null');
    expect(requestSource).toContain('return null;');
    expect(screenSource).toContain('NATIVE_PREVIEW_ENDPOINT === null');
    expect(screenSource).toContain("setTransportErrorKey('MISSING_CONFIGURATION')");
    expect(screenSource).toContain('livePreviewUnavailable');
  });

  it('retains failed input for explicit retry and clears it only after success', () => {
    expect(screenSource).toContain("setRawUrl('');");
    expect(screenSource).toContain('response?.input.normalizedUrl ?? rawUrl');
    expect(screenSource).toContain('error.retryable : true');
    expect(screenSource).toContain('async (submittedUrl: string)');
  });
});
