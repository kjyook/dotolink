import { createHash } from 'node:crypto';
import { readFileSync, readdirSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

import rootSource from '../../../App.tsx?raw';
import envExampleSource from '../../../.env.example?raw';
import reviewSelectorSource from '../../app/share-tutorial-review-surface.ts?raw';
import previewAdapterSource from '../place-candidate-selection/place-candidate-tutorial-preview.tsx?raw';
import savedLinkPreviewSource from '../place-candidate-selection/tutorial/saved-link-preview.tsx?raw';
import appIconAssetsSource from './share-tutorial-app-icon-assets.ts?raw';
import iconAssetsSource from './share-tutorial-icon-assets.ts?raw';
import indexSource from './index.ts?raw';
import modelSource from './share-tutorial-model.ts?raw';
import productionBackgroundSource from './share-tutorial-production-social-background.ts?raw';
import reviewHarnessSource from './share-tutorial-review-harness.tsx?raw';
import reviewModelSource from './share-tutorial-review-model.ts?raw';
import screenSource from './share-tutorial-screen.tsx?raw';
import socialBackgroundSource from './share-tutorial-social-background.tsx?raw';
import sharedModelSource from '../../../../../packages/shared/src/share-tutorial/model.ts?raw';

const productionTutorialSources = [
  appIconAssetsSource,
  iconAssetsSource,
  indexSource,
  modelSource,
  previewAdapterSource,
  savedLinkPreviewSource,
  productionBackgroundSource,
  reviewHarnessSource,
  reviewModelSource,
  screenSource,
  socialBackgroundSource,
  sharedModelSource,
];

function openingTagForTestId(source: string, testId: string): string {
  const markerIndex = source.indexOf(`testID="${testId}"`);
  expect(markerIndex).toBeGreaterThan(0);
  const openingIndex = source.lastIndexOf('<', markerIndex);
  const closingIndex = source.indexOf('>', markerIndex);
  expect(openingIndex).toBeGreaterThanOrEqual(0);
  expect(closingIndex).toBeGreaterThan(markerIndex);
  return source.slice(openingIndex, closingIndex + 1);
}

function functionSource(source: string, name: string, nextName: string): string {
  const start = source.indexOf(`function ${name}(`);
  const end = source.indexOf(`function ${nextName}(`, start + 1);
  expect(start).toBeGreaterThanOrEqual(0);
  expect(end).toBeGreaterThan(start);
  return source.slice(start, end);
}

function sha256(contents: Uint8Array): string {
  return createHash('sha256').update(contents).digest('hex');
}

function uint16(contents: Uint8Array, offset: number): number {
  return (contents[offset]! << 8) + contents[offset + 1]!;
}

function uint32(contents: Uint8Array, offset: number): number {
  return (
    contents[offset]! * 0x1000000 +
    contents[offset + 1]! * 0x10000 +
    contents[offset + 2]! * 0x100 +
    contents[offset + 3]!
  );
}

function imageDimensions(contents: Uint8Array, extension: string) {
  if (extension === 'png') {
    expect(String.fromCharCode(...contents.subarray(1, 4))).toBe('PNG');
    return { height: uint32(contents, 20), width: uint32(contents, 16) };
  }

  expect([...contents.subarray(0, 2)]).toEqual([0xff, 0xd8]);
  let offset = 2;
  const startOfFrameMarkers = new Set([0xc0, 0xc1, 0xc2, 0xc3, 0xc5, 0xc6, 0xc7, 0xc9, 0xca, 0xcb]);
  while (offset < contents.length - 9) {
    if (contents[offset] !== 0xff) {
      offset += 1;
      continue;
    }
    while (contents[offset] === 0xff) offset += 1;
    const marker = contents[offset]!;
    offset += 1;
    if (marker === 0xd8 || marker === 0xd9) continue;
    const segmentLength = uint16(contents, offset);
    if (startOfFrameMarkers.has(marker)) {
      return { height: uint16(contents, offset + 3), width: uint16(contents, offset + 5) };
    }
    offset += segmentLength;
  }
  throw new Error('JPEG dimensions were not found');
}

describe('share tutorial standalone boundary', () => {
  it('keeps the tutorial offline, memory-only, and free of product side effects', () => {
    for (const source of productionTutorialSources) {
      expect(source).not.toMatch(
        /\bfetch\s*\(|XMLHttpRequest|axios|@react-native-async-storage|AsyncStorage|expo-secure-store|SecureStore|expo-sharing|Clipboard|\bLinking\b|useQuery|QueryClient|analytics|telemetry|localStorage|sessionStorage/,
      );
    }
    expect(screenSource).not.toMatch(/features\/place-candidate-selection/);
    expect(previewAdapterSource).not.toMatch(/features\/share-tutorial|\.\.\/share-tutorial/);
    expect(savedLinkPreviewSource).not.toMatch(/features\/share-tutorial|\.\.\/share-tutorial/);
    expect(appIconAssetsSource).not.toMatch(/https?:\/\/|\{\s*uri\s*:/);
    expect(productionBackgroundSource).not.toMatch(/https?:\/\/|\{\s*uri\s*:/);
  });

  it('preserves the existing six-stage reducer and current-action-only progression', () => {
    for (const action of [
      'START_PRACTICE',
      'PRESS_SOCIAL_SHARE',
      'OPEN_SIMULATED_CHOOSER',
      'SELECT_PINPOP_TARGET',
      'PRESS_TUTORIAL_SHARE',
      'REPEAT_PRACTICE',
    ]) {
      expect(sharedModelSource).toContain(`"${action}"`);
    }
    expect(sharedModelSource).toContain('state.stage === "PRACTICE_COMPLETE"');
    expect(modelSource).toContain("from '@pinpop/shared'");
    expect(screenSource).toContain('useReducer(reduceShareTutorial, INITIAL_SHARE_TUTORIAL_STATE)');
    expect(screenSource).toContain("BackHandler.addEventListener('hardwareBackPress'");
    expect(screenSource).toContain(
      "RESULT_PREVIEW: '연습용 정보 추출 결과에서 공유 연습 완료하기 버튼을 눌러 보세요.'",
    );
    expect(screenSource).not.toContain('정보 추출 결과에서 공유하기 버튼');
  });

  it('uses full-bleed media or poster behind Stage 1 through Stage 4 with exit-only chrome', () => {
    const topBarSource = functionSource(screenSource, 'TutorialTopBar', 'TutorialReelBackdrop');
    const backdropSource = functionSource(
      screenSource,
      'TutorialReelBackdrop',
      'TutorialSheetViewport',
    );

    expect(topBarSource).toContain('나가기');
    expect(topBarSource).not.toContain('step');
    expect(screenSource).not.toMatch(/<TutorialTopBar[^>]*\bstep=/);
    expect(screenSource.match(/<TutorialTopBar\b/g)?.length).toBeGreaterThanOrEqual(3);
    expect(screenSource).toContain('style={styles.cinematicBackdrop}');
    expect(screenSource).toContain('socialBackground={socialBackground}');
    expect(backdropSource).toContain('resolveStaticTutorialBackground(socialBackground)');
    expect(screenSource).toContain('topOffset={0}');
    expect(backdropSource).toContain('accessibilityElementsHidden');
    expect(backdropSource).toContain('pointerEvents="none"');
  });

  it('renders Stage 3 as a realistic, locally illustrated practice share sheet', () => {
    expect(screenSource).toContain('사람 또는 그룹 검색');
    expect(screenSource).toContain('최근 공유');
    expect(screenSource).toContain('스토리에 추가');
    expect(screenSource).toContain('메시지');
    expect(screenSource).toContain('연습용 소셜 공유 메뉴');
    expect(screenSource).not.toContain('DotoLink 연습</Text>');
    expect(screenSource).not.toContain('연습용 공유시트');
    expect(screenSource).toContain("from './assets/recipients/");
    expect(appIconAssetsSource).toContain("from './assets/app-icons/figma-");
    expect(openingTagForTestId(screenSource, 'share-tutorial-source-share-action')).toMatch(
      /accessibilityLabel=\{translateText\('[^']+'\)\}/,
    );
  });

  it('keeps Stage 4 focused on the approved local C1 DotoLink destination', () => {
    expect(appIconAssetsSource).toContain("from '../../../assets/branding/app-logo.png'");
    expect(screenSource).toContain('연습 공유 대상 DotoLink 선택');
    expect(screenSource).toContain('instagram.com · 연습용 콘텐츠');
    expect(openingTagForTestId(screenSource, 'share-tutorial-pinpop-target')).toMatch(
      /accessibilityRole="button"/,
    );
  });

  it('keeps rehearsal selection outside the production selection and save boundary', () => {
    expect(previewAdapterSource).toContain('PlaceCandidateReadOnlyCard');
    expect(previewAdapterSource).not.toMatch(
      /onToggle=|onOpenProviderLink=|onRetry=|onCommit=|onSaveAction=/,
    );
    expect(previewAdapterSource).not.toMatch(
      /from ['"]\.\/(?:selection-state|saved-place-save-controller)['"]/,
    );
    // Actual choice/count/empty-selection behavior is exercised by the preview component tests.
    expect(previewAdapterSource).toContain('실제 장소는 저장되지 않아요.');
  });

  it('repeats completion motion only while active and cleans up every lifecycle handle', () => {
    const confettiSource = functionSource(screenSource, 'CompletionConfettiBurst', 'TutorialIcon');

    expect(confettiSource).toContain('AccessibilityInfo.isReduceMotionEnabled()');
    expect(confettiSource).toContain(
      "AccessibilityInfo.addEventListener(\n      'reduceMotionChanged'",
    );
    expect(confettiSource).toContain("AppState.addEventListener('change'");
    expect(confettiSource).toContain("appState !== 'active'");
    expect(confettiSource).toContain('Animated.timing(celebration');
    expect(confettiSource).toContain('restartTimer = setTimeout(runCycle');
    expect(confettiSource).toContain('clearTimeout(restartTimer)');
    expect(confettiSource).toContain('celebration.stopAnimation()');
    expect(screenSource).toContain("state.stage === 'PRACTICE_COMPLETE'");
    expect(screenSource).toContain('<CompletionFeedback');
    expect(openingTagForTestId(screenSource, 'share-tutorial-completion-confetti')).toContain(
      'pointerEvents="none"',
    );
  });

  it('keeps every core action, exit, and repeat named for assistive technology', () => {
    for (const testId of [
      'share-tutorial-start-action',
      'share-tutorial-social-share-action',
      'share-tutorial-source-share-action',
      'share-tutorial-pinpop-target',
      'share-tutorial-complete',
      'share-tutorial-repeat-action',
      'share-tutorial-exit',
    ]) {
      expect(openingTagForTestId(screenSource, testId)).toMatch(
        /accessibilityLabel=(?:"[^"]+"|\{[^}]+\})/,
      );
    }
    expect(
      openingTagForTestId(previewAdapterSource, 'place-candidate-tutorial-share-action'),
    ).toMatch(/accessibilityLabel=\{translateText\('[^']+'\)\}/);
    expect(screenSource).toContain('SHARE_TUTORIAL_MINIMUM_TOUCH_TARGET = 44');
    expect(screenSource).not.toContain('allowFontScaling={false}');
  });

  it('keeps review and app composition on public entries with the production background', () => {
    expect(indexSource).toContain("from './share-tutorial-screen';");
    expect(indexSource).toContain("from './share-tutorial-review-harness';");
    expect(rootSource).toContain("from './src/features/share-tutorial';");
    expect(rootSource).toContain("from './src/features/place-candidate-selection';");
    expect(rootSource).not.toMatch(/from ['"]\.\/src\/features\/share-tutorial\//);
    expect(rootSource).not.toMatch(/from ['"]\.\/src\/features\/place-candidate-selection\//);
    expect(reviewHarnessSource).toContain('SHARE_TUTORIAL_PRODUCTION_SOCIAL_BACKGROUND');
    expect(reviewHarnessSource).toContain(
      'socialBackground={SHARE_TUTORIAL_PRODUCTION_SOCIAL_BACKGROUND}',
    );
    expect(envExampleSource).toContain('EXPO_PUBLIC_PINPOP_SHARE_TUTORIAL_REVIEW=0');
    expect(reviewSelectorSource).toContain("rawFlag === '1'");
    expect(reviewSelectorSource).toContain('isDevelopment');
  });

  it('audits every introduced local bitmap against its owning provenance manifest', () => {
    const groups = [
      {
        directory: new URL('./assets/app-icons/', import.meta.url),
        include: (name: string) => name.startsWith('figma-') && name.endsWith('.png'),
      },
      {
        directory: new URL('./assets/recipients/', import.meta.url),
        include: (name: string) => name.endsWith('.jpg'),
      },
      {
        directory: new URL('../place-candidate-selection/tutorial/assets/', import.meta.url),
        include: (name: string) => name.endsWith('.jpg'),
      },
    ];

    for (const group of groups) {
      const provenance = readFileSync(new URL('ASSET_PROVENANCE.md', group.directory), 'utf8');
      const assets = readdirSync(group.directory).filter(group.include);
      expect(assets.length).toBeGreaterThan(0);
      for (const name of assets) {
        const bytes = readFileSync(new URL(name, group.directory));
        const extension = name.split('.').at(-1)!;
        const { height, width } = imageDimensions(bytes, extension);
        expect(provenance).toContain(name);
        expect(provenance).toContain(`${width}x${height}`);
        expect(provenance).toContain(sha256(bytes));
      }
      expect(provenance).toMatch(/owner|PinPop-owned/i);
      expect(provenance).toMatch(/approved|authorized/i);
      expect(provenance).toMatch(/tutorial|share/i);
    }
  });
});
