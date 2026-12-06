import { afterEach, describe, expect, it, vi } from 'vitest';
import { elements, hooks } from '../features/auth/place-images-lifecycle-test-support';

vi.mock('react', async (load) => ({
  ...(await load<typeof import('react')>()),
  useState: (initial: unknown) => hooks.useState(initial),
  useRef: (initial: unknown) => hooks.useRef(initial),
  useEffect: (effect: () => void, deps?: readonly unknown[]) => hooks.useEffect(effect, deps),
}));
vi.mock('react-native', () => ({
  Animated: { View: 'AnimatedView' },
  Image: 'Image',
  Platform: { OS: 'ios' },
  Pressable: 'Pressable',
  StyleSheet: {
    absoluteFill: {},
    create: (styles: unknown) => styles,
    flatten: (style: unknown) => (Array.isArray(style) ? Object.assign({}, ...style.filter(Boolean)) : style),
  },
  Text: 'Text',
  View: 'View',
  useWindowDimensions: () => ({ fontScale: 1, width: 393 }),
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 59, bottom: 34, left: 0, right: 0 }),
}));
vi.mock('../components/ui', async () => ({
  Text: (await import('../components/ui/text')).Text,
  Button: (await import('../components/ui/button')).Button,
  Surface: 'Surface',
}));
vi.mock('../components/layout/navigation-icon', () => ({ NavigationIcon: 'NavigationIcon' }));
vi.mock('../components/layout/app-overlay-layer', () => ({ AppOverlayPortal: 'AppOverlayPortal' }));
vi.mock('../components/ui/toast-icon', () => ({ ToastIcon: 'ToastIcon' }));
vi.mock('../components/ui/feedback-motion', () => ({
  useFeedbackPresence: () => ({ present: true, progress: { interpolate: () => 0 } }),
}));
vi.mock('../components/ui/loading-skeleton', () => ({
  SkeletonBlock: 'SkeletonBlock',
  useSkeletonMotion: () => 0,
}));

import { BottomNavigation } from '../components/layout/bottom-navigation';
import { FeatureHeader } from '../components/layout/feature-header';
import { Button } from '../components/ui/button';
import { ContentImage } from '../components/ui/content-image';
import { PillAction } from '../components/ui/pill-action';
import { Toast } from '../components/ui/toast';
import { AppErrorBoundary } from './app-error-boundary';
import {
  displayedStrings,
  expandTree,
  installEnglishMode,
  koreanStrings,
  restoreKoreanMode,
} from './english-mode.test-support';

const navigation = () =>
  hooks.render(() =>
    expandTree(BottomNavigation({ selectedRoute: 'map', onSelect: () => undefined, onHomeAction: () => undefined })),
  );
const errorFallback = () => {
  const boundary = new AppErrorBoundary({ children: null });
  boundary.state = { hasError: true };
  return hooks.render(() => expandTree(boundary.render()));
};
const toast = (props: Parameters<typeof Toast>[0]) => hooks.render(() => expandTree(Toast(props)));
const image = (props: Parameters<typeof ContentImage>[0]) => hooks.render(() => ContentImage(props));

afterEach(() => {
  hooks.reset();
  restoreKoreanMode();
});

describe('shell in English mode', () => {
  it('shows the bottom navigation in English', () => {
    installEnglishMode();
    const tree = navigation();
    expect(koreanStrings(tree)).toEqual([]);
    expect(elements(tree, (node) => node.props.accessibilityRole === 'tablist')[0]!.props.accessibilityLabel).toBe(
      'Main menu',
    );
    expect(
      elements(tree, (node) => node.props.accessibilityRole === 'tab').map((node) => node.props.accessibilityLabel),
    ).toEqual(['Saved', 'Plans', 'Village', 'My Room']);
    expect(displayedStrings(tree)).toEqual(
      expect.arrayContaining(['Saved', 'Plans', 'Village', 'My Room', 'Map home']),
    );
  });

  it('shows the error fallback in English', () => {
    installEnglishMode();
    const tree = errorFallback();
    expect(koreanStrings(tree)).toEqual([]);
    expect(displayedStrings(tree)).toEqual([
      "Couldn't show this screen",
      'Please try again in a moment.',
      'Try again',
    ]);
  });

  it('translates a toast before trimming its final period', () => {
    installEnglishMode();
    const tree = toast({ message: '잠시 후 다시 시도해 주세요.', accessibilityHint: '다시 시도' });
    expect(koreanStrings(tree)).toEqual([]);
    expect(displayedStrings(tree)).toEqual([
      'Please try again in a moment',
      'Try again',
      'Please try again in a moment',
    ]);
  });

  it('keeps an unregistered toast message as written', () => {
    installEnglishMode();
    expect(displayedStrings(toast({ message: '성수 다락을 저장했어요.' }))).toEqual([
      '성수 다락을 저장했어요',
      '성수 다락을 저장했어요',
    ]);
  });

  it('announces image states in English', () => {
    installEnglishMode();
    const label = (tree: unknown) =>
      elements(tree, (node) => node.props.accessibilityRole === 'image')[0]!.props.accessibilityLabel;
    expect(label(image({ uri: null, pending: true }))).toBe('Loading image');
    hooks.reset();
    expect(label(image({ uri: null }))).toBe('No image');
    hooks.reset();
    const retry = image({ uri: null, fallbackAllowed: false });
    expect(label(retry)).toBe("Couldn't load the image. Please refresh.");
    expect(koreanStrings(retry)).toEqual([]);
    expect(displayedStrings(retry)).toContain('Please refresh');
  });

  it('does not look a translated toast up again', () => {
    installEnglishMode();
    // `Remove 연무장길 닫기`가 `{0} 닫기`에 다시 맞아 `Close Remove 연무장길`이 되면 안 된다.
    expect(displayedStrings(toast({ message: '연무장길 닫기 빼기' }))).toEqual([
      'Remove 연무장길 닫기',
      'Remove 연무장길 닫기',
    ]);
  });

  // 공통 사전에 있는 `카페`가 장소 이름 같은 콘텐츠로 들어온 경우다.
  it.each([
    ['Button', (translate?: boolean) => Button({ label: '카페', translate })],
    ['PillAction', (translate?: boolean) => PillAction({ label: '카페', translate })],
    ['FeatureHeader', (translate?: boolean) => FeatureHeader({ title: '카페', translate })],
    [
      'Toast',
      (translate?: boolean) =>
        Toast({ message: '카페', accessibilityLabel: '카페', accessibilityHint: '카페', translate }),
    ],
  ] as const)('%s translates a UI phrase and keeps content when translation is turned off', (_name, render) => {
    installEnglishMode();
    const shown = (translate?: boolean) => {
      hooks.reset();
      return [...new Set(displayedStrings(hooks.render(() => expandTree(render(translate)))))];
    };
    expect(shown()).toEqual(['Cafe']);
    expect(shown(true)).toEqual(['Cafe']);
    expect(shown(false)).toEqual(['카페']);
  });

  it('ContentImage translates its labels and keeps content when translation is turned off', () => {
    installEnglishMode();
    const labels = (translate?: boolean) => {
      hooks.reset();
      const props = { uri: 'https://example.com/a.jpg', fallbackUri: 'https://example.com/b.jpg', label: '카페', fallbackLabel: '전시', translate };
      const sources = elements(image(props), (node) => node.type === 'Image');
      const inner = sources.map((node) => node.props.accessibilityLabel);
      // 대표 이미지가 불러와지면 frame이 label을 읽는다.
      hooks.replayEffects();
      sources.at(-1)!.props.onLoad();
      const frame = elements(image(props), (node) => node.props.accessibilityRole === 'image')[0]!;
      return [...inner, frame.props.accessibilityLabel];
    };
    expect(labels()).toEqual(['Exhibition', 'Cafe', 'Cafe']);
    expect(labels(false)).toEqual(['전시', '카페', '카페']);
  });

  it('ContentImage always translates its default labels', () => {
    installEnglishMode();
    // 호출부가 콘텐츠 label만 주고 번역을 꺼도 기본 fallback 문구는 UI 문구라서 영어다.
    const sources = elements(
      image({ uri: 'https://example.com/a.jpg', fallbackUri: 'https://example.com/b.jpg', label: '카페', translate: false }),
      (node) => node.type === 'Image',
    );
    expect(sources.map((node) => node.props.accessibilityLabel)).toEqual(['Post thumbnail', '카페']);
    hooks.reset();
    const defaults = elements(
      image({ uri: 'https://example.com/a.jpg', fallbackUri: 'https://example.com/b.jpg', translate: false }),
      (node) => node.type === 'Image',
    );
    expect(defaults.map((node) => node.props.accessibilityLabel)).toEqual(['Post thumbnail', 'Place photo']);
  });
});

describe('shell in Korean mode', () => {
  it('keeps every shell phrase as written', () => {
    const tabs = navigation();
    expect(elements(tabs, (node) => node.props.accessibilityRole === 'tablist')[0]!.props.accessibilityLabel).toBe(
      '주요 메뉴',
    );
    expect(
      elements(tabs, (node) => node.props.accessibilityRole === 'tab').map((node) => node.props.accessibilityLabel),
    ).toEqual(['보관함', '일정', '마을', '마이룸']);
    expect(displayedStrings(tabs)).toContain('지도 홈');
    expect(displayedStrings(errorFallback())).toEqual([
      '화면을 표시하지 못했습니다',
      '잠시 후 다시 시도해 주세요.',
      '다시 시도',
    ]);
    hooks.reset();
    expect(displayedStrings(toast({ message: '잠시 후 다시 시도해 주세요.' }))).toEqual([
      '잠시 후 다시 시도해 주세요',
      '잠시 후 다시 시도해 주세요',
    ]);
    hooks.reset();
    const retry = image({ uri: null, fallbackAllowed: false });
    expect(displayedStrings(retry)).toEqual([
      '이미지를 확인하지 못했어요. 새로고침해 주세요.',
      '새로고침해 주세요',
    ]);
  });
});
