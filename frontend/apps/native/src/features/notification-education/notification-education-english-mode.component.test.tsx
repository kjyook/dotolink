import { afterEach, describe, expect, it, vi } from 'vitest';
import type { EducationSnapshot } from './education-controller';

const environment = vi.hoisted(() => ({ width: 390, height: 844, fontScale: 1 }));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  // 측정이 끝난 상태로 그려 실제 안내 내용이 트리에 들어오게 한다.
  useState: () => [{ ...environment, height: 540 }, () => undefined],
  useRef: (value: unknown) => ({ current: value }),
  useEffect: () => undefined,
}));
vi.mock('react-native', () => ({
  AccessibilityInfo: { setAccessibilityFocus: () => undefined },
  Image: 'Image',
  Modal: 'Modal',
  Platform: { OS: 'ios' },
  Pressable: 'Pressable',
  ScrollView: 'ScrollView',
  StyleSheet: {
    absoluteFill: {},
    create: (value: unknown) => value,
    flatten: (style: unknown) => (Array.isArray(style) ? Object.assign({}, ...style.filter(Boolean)) : style),
  },
  Text: 'NativeText',
  View: 'View',
  findNodeHandle: (value: number) => value,
  useWindowDimensions: () => environment,
}));
vi.mock('./education-video', () => ({ EducationVideo: 'EducationVideo' }));
vi.mock('./education-modal', () => ({ EducationModal: 'Modal' }));
vi.mock('react-native-svg', () => ({
  default: 'Svg',
  Defs: 'Defs',
  LinearGradient: 'LinearGradient',
  Rect: 'Rect',
  Stop: 'Stop',
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ left: 0, right: 0, top: 47, bottom: 34 }),
}));
vi.mock('../../components/ui', async () => ({
  Text: (await import('../../components/ui/text')).Text,
  PillAction: (await import('../../components/ui/pill-action')).PillAction,
}));

import {
  displayedStrings,
  expandTree,
  installEnglishMode,
  koreanStrings,
  restoreKoreanMode,
} from '../../app/english-mode.test-support';
import { englishCopy } from './copy.en';
import { NotificationEducationSheet } from './notification-education-sheet';

function sheet(patch: Partial<EducationSnapshot>) {
  return expandTree(
    NotificationEducationSheet({
      snapshot: {
        presentation: 1,
        visible: true,
        example: 'processing',
        step: 'notification',
        sharePhase: 'idle',
        shareError: false,
        permission: 'not-determined',
        registration: 'not-determined',
        busy: false,
        actionError: false,
        ...patch,
      } as EducationSnapshot,
      androidShareGuide: false,
      shareSheetHeight: 470,
      onSharePreviewReady: () => undefined,
      onShare: () => undefined,
      onDismiss: () => undefined,
      onModalDismissed: () => undefined,
      onEnable: () => undefined,
      onOpenSettings: () => undefined,
      onRetryPermission: () => undefined,
    }),
  );
}

afterEach(() => restoreKoreanMode());

describe('share setup and notification guide in English mode', () => {
  it('shows the share setup guide without Korean', () => {
    installEnglishMode([englishCopy]);
    const tree = sheet({ step: 'share' });

    expect(koreanStrings(tree)).toEqual([]);
    expect(displayedStrings(tree)).toEqual(
      expect.arrayContaining([
        'Save even faster',
        'Add Dotolink to your share menu to save faster.',
        'Swipe the share menu left, then tap More, Edit, the add button next to Dotolink, and Done.',
        'Set up',
        'Maybe later',
        'Skip share setup guide',
      ]),
    );
  });

  it('reports a share menu failure in English', () => {
    installEnglishMode([englishCopy]);
    const tree = sheet({ step: 'share', shareError: true });

    expect(koreanStrings(tree)).toEqual([]);
    expect(displayedStrings(tree)).toContain("Couldn't open the share menu. Please try again.");
  });

  it.each<[string, Partial<EducationSnapshot>, readonly string[]]>([
    ['first ask', {}, ["We'll let you know\nas soon as we find the places", 'Turn on notifications', 'Close']],
    ['processing preview', { example: 'processing' }, ['Preview example, not a real notification. Extracting places.']],
    ['completed preview', { example: 'completed' }, ['Preview example, not a real notification. Extraction is done. We found place candidates.']],
    ['denied', { permission: 'denied' }, ['Open device settings', 'Allow notifications in your device settings, then come back.']],
    ['unavailable', { permission: 'unavailable' }, ["Notifications aren't available", "Notifications aren't available on this device right now."]],
    ['permission error', { permission: 'error' }, ['Recheck permission status']],
    ['registration error', { permission: 'authorized', registration: 'error' }, ['Retry notification setup']],
    ['checking', { permission: 'checking' }, ['Checking notification settings']],
  ])('shows the notification guide (%s) without Korean', (_name, patch, expected) => {
    installEnglishMode([englishCopy]);
    const tree = sheet(patch);

    expect(koreanStrings(tree)).toEqual([]);
    expect(displayedStrings(tree)).toEqual(expect.arrayContaining([...expected]));
  });

  it('stays Korean when the display language is Korean', () => {
    const shown = displayedStrings(sheet({ step: 'share' }));

    expect(shown).toEqual(expect.arrayContaining(['더 빠르게 저장해보세요', '설정하기', '나중에 할게요']));
  });
});
