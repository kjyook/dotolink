import { describe, expect, it, vi } from 'vitest';

vi.mock('react-native', () => ({
  Pressable: 'mock-pressable',
  ScrollView: 'mock-scroll-view',
  StyleSheet: { create: (styles: unknown) => styles, hairlineWidth: 1 },
  View: 'mock-view',
}));
vi.mock('@pinpop/design-system/native', () => ({
  nativeLightTokens: {
    color: {
      borderSubtle: '#ddd',
      primary: '#111',
      primaryPressed: '#222',
      canvas: '#F7F3EC',
      surface: '#FFFDF8',
    },
    radius: { md: 16 },
    spacing: { lg: 24, md: 16, sm: 8, xs: 4 },
  },
}));
vi.mock('../../components/ui', () => ({
  Surface: 'mock-surface',
  Text: 'mock-text',
}));
vi.mock('../../components/ui/dp-icon', () => ({ DpIcon: 'mock-icon' }));
vi.mock('../../components/layout/feature-header', () => ({
  DotoLinkLogo: 'mock-logo',
  FeatureHeader: 'mock-feature-header',
}));

import source from './my-info-screen.tsx?raw';
import { MyInfoScreen } from './my-info-screen';

interface TestElement {
  readonly props: Readonly<Record<string, unknown>>;
  readonly type: unknown;
}

function isTestElement(value: unknown): value is TestElement {
  return typeof value === 'object' && value !== null && 'type' in value && 'props' in value;
}

function findElements(root: unknown, predicate: (element: TestElement) => boolean): TestElement[] {
  const matches: TestElement[] = [];
  const visit = (node: unknown): void => {
    if (Array.isArray(node)) {
      node.forEach(visit);
      return;
    }
    if (!isTestElement(node)) return;
    if (typeof node.type === 'function') {
      visit((node.type as (props: unknown) => unknown)(node.props));
      return;
    }
    if (predicate(node)) matches.push(node);
    visit(node.props.children);
  };
  visit(root);
  return matches;
}

describe('Native My Page auth entry', () => {
  it('offers settings before account even in the legacy anonymous and feature-disabled presentation', () => {
    const onOpenSettings = vi.fn(),
      settingsEntryRef = { current: null };
    const root = MyInfoScreen({
      onOpenSettings,
      settingsEntryRef,
      onOpenAuth: vi.fn(),
      onOpenShareTutorial: vi.fn(),
    });
    const entries = findElements(root, (element) => element.type === 'mock-pressable');
    const ids = entries.map((element) => element.props.testID);
    expect(ids.indexOf('my-info-settings-entry')).toBeLessThan(ids.indexOf('my-info-auth-entry'));
    const settings = entries.find((element) => element.props.testID === 'my-info-settings-entry')!;
    expect(settings.props.ref).toBe(settingsEntryRef);
    (settings.props.onPress as () => void)();
    expect(onOpenSettings).toHaveBeenCalledOnce();
  });

  it('keeps an accessible account entry with a 44dp minimum target and forwards callback/ref', () => {
    const authEntryRef = { current: null };
    const onOpenAuth = vi.fn();
    const root = MyInfoScreen({
      authEntryRef,
      onOpenAuth,
      onOpenShareTutorial: vi.fn(),
    });
    const entries = findElements(root, (element) => element.props.testID === 'my-info-auth-entry');

    expect(entries).toHaveLength(1);
    const entry = entries[0]!;
    expect(entry.type).toBe('mock-pressable');
    expect(entry.props.accessibilityLabel).toBe('로그인 및 계정 관리');
    expect(entry.props.accessibilityRole).toBe('button');
    expect(entry.props.ref).toBe(authEntryRef);
    const style = entry.props.style as (state: { pressed: boolean }) => readonly unknown[];
    expect(style({ pressed: false })).toContainEqual(expect.objectContaining({ minHeight: 80 }));

    (entry.props.onPress as () => void)();
    expect(onOpenAuth).toHaveBeenCalledOnce();
    expect(
      findElements(
        entry,
        (element) =>
          element.type === 'mock-text' && element.props.children === '로그인 및 계정 관리',
      ),
    ).toHaveLength(1);
  });

  it('forwards the exact mounted communication entry as a focus return target', () => {
    const onOpenSupport = vi.fn();
    const root = MyInfoScreen({
      onOpenAuth: vi.fn(),
      onOpenShareTutorial: vi.fn(),
      onOpenSupport,
    });
    for (const [testID, callback] of [
      ['문의하기', onOpenSupport],
    ] as const) {
      const [entry] = findElements(root, (element) => element.props.accessibilityLabel === testID);
      expect(entry).toBeDefined();
      const mounted = {} as import('react-native').View;
      (entry!.props.ref as { current: unknown }).current = mounted;
      (entry!.props.onPress as () => void)();
      expect(callback).toHaveBeenCalledExactlyOnceWith(mounted);
      const style = entry!.props.style as (state: { pressed: boolean }) => readonly unknown[];
      expect(style({ pressed: false })).toContainEqual(expect.objectContaining({ minHeight: 80 }));
    }
  });

  it('keeps every legacy entry usable alongside an explicit My Room retry', () => {
    const onRetryMyHome = vi.fn(),
      onOpenAuth = vi.fn(),
      onOpenSettings = vi.fn(),
      onOpenShareTutorial = vi.fn(),
      onOpenSupport = vi.fn();
    const root = MyInfoScreen({
      onRetryMyHome,
      onOpenAuth,
      onOpenSettings,
      onOpenShareTutorial,
      onOpenSupport,
    });
    expect(findElements(root, element => element.props.accessibilityLabel === '공지사항')).toHaveLength(0);
    const actions = findElements(root, (element) => element.type === 'mock-pressable');
    expect(new Set(actions.map((element) => element.props.accessibilityLabel))).toEqual(
      new Set([
        '마이룸 다시 불러오기',
        '공유하는 방법 연습 시작',
        '알림 및 권한 설정',
        '문의하기',
        '로그인 및 계정 관리',
      ]),
    );
    for (const action of actions) (action.props.onPress as () => void)();
    for (const callback of [
      onRetryMyHome,
      onOpenAuth,
      onOpenSettings,
      onOpenShareTutorial,
      onOpenSupport,
    ])
      expect(callback).toHaveBeenCalledOnce();
    expect(findElements(root, (element) => element.type === 'mock-scroll-view')).toHaveLength(1);
  });

  it('omits the My Room retry when the Native feature is off or the user is anonymous', () => {
    const root = MyInfoScreen({ onOpenAuth: vi.fn(), onOpenShareTutorial: vi.fn() });
    expect(
      findElements(root, (element) => element.props.testID === 'my-info-home-retry'),
    ).toHaveLength(0);
  });

  it('owns no auth state, runtime import or embedded auth composition', () => {
    expect(source).not.toMatch(/features\/auth|\.\.\/auth|useNativeAuth|NativeAuthSurface/);
  });
});
