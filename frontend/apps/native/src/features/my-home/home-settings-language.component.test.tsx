import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { elements, hooks, type TestElement } from '../auth/place-images-lifecycle-test-support';

const alert = vi.hoisted(() => vi.fn());
const network = vi.hoisted(() => vi.fn());

vi.mock('react', async (load) => ({
  ...(await load<typeof import('react')>()),
  useState: (initial: unknown) => hooks.useState(initial),
  useEffect: (effect: () => void, deps?: readonly unknown[]) => hooks.useEffect(effect, deps),
}));
vi.mock('react-native', () => ({
  Alert: { alert },
  BackHandler: { addEventListener: () => ({ remove: () => undefined }) },
  Platform: { OS: 'ios' },
  Pressable: 'Pressable',
  ScrollView: 'ScrollView',
  StyleSheet: {
    create: (styles: unknown) => styles,
    flatten: (style: unknown) => (Array.isArray(style) ? Object.assign({}, ...style.filter(Boolean)) : style),
  },
  Text: 'NativeText',
  View: 'View',
}));
vi.mock('../../components/ui', async () => ({
  Text: (await import('../../components/ui/text')).Text,
}));
vi.mock('../../components/ui/dp-icon', () => ({ DpIcon: 'DpIcon' }));
vi.mock('../../components/ui/list-separator', () => ({ ListSeparator: 'ListSeparator' }));
vi.mock('../../components/layout/feature-header', () => ({ FeatureHeader: 'FeatureHeader' }));
vi.mock('../../components/layout/page-navigation', () => ({ usePageBack: () => () => undefined }));
vi.mock('./home-ui', () => ({
  HomeChevron: 'HomeChevron',
  homeColors: { page: '#fff', accentSoft: '#eee', surface: '#fff' },
  homeStyles: {},
}));

import { installDisplayLanguage } from '../../components/ui/localization';
import { commonEnglishCopy } from '../../components/ui/localization/common-copy.en';
import {
  MyHomeSettingsContent,
  type MyHomeDisplayLanguageSelection,
  type MyHomeDisplayLanguageSetting,
  type MyHomeSettingsProps,
} from './home-settings';

type AlertButton = { text: string; style?: string; onPress?: () => void };

const baseProps: MyHomeSettingsProps = { onGuide: () => undefined, onOpenAuth: () => undefined };

/** 저장소와 기기 언어를 흉내 낸 port. 화면 언어(`current`)는 선택으로 바뀌지 않는다. */
function fakeSetting(current: 'ko' | 'en', device: 'ko' | 'en') {
  const stored = { value: 'auto' as MyHomeDisplayLanguageSelection };
  const writes: MyHomeDisplayLanguageSelection[] = [];
  const setting: MyHomeDisplayLanguageSetting = {
    selection: () => stored.value,
    restartRequired: () => (stored.value === 'auto' ? device : stored.value) !== current,
    select: (next) => {
      writes.push(next);
      stored.value = next;
    },
  };
  return { setting, writes };
}

/** 함수 component를 host element까지 펼쳐 실제로 그려질 트리를 만든다. */
function expand(node: unknown): unknown {
  if (Array.isArray(node)) return node.map(expand);
  if (!node || typeof node !== 'object' || !('props' in node)) return node;
  const element = node as TestElement;
  if (typeof element.type === 'function')
    return expand((element.type as (props: unknown) => unknown)(element.props));
  return { ...element, props: { ...element.props, children: expand(element.props.children) } };
}
const text = (node: unknown): string => {
  if (typeof node === 'string' || typeof node === 'number') return String(node);
  if (Array.isArray(node)) return node.map(text).join('');
  if (node && typeof node === 'object' && 'props' in node) return text((node as TestElement).props.children);
  return '';
};
const render = (setting?: MyHomeDisplayLanguageSetting) =>
  hooks.render(() => expand(MyHomeSettingsContent({ ...baseProps, displayLanguage: setting })));
const languageRow = (tree: unknown) =>
  elements(tree, (node) => node.props.testID === 'home-menu-언어 / Language')[0];
const rowTexts = (row: TestElement) =>
  elements(row, (node) => node.type === 'NativeText').map((node) => text(node));
const lastAlert = () => alert.mock.calls.at(-1) as [string, string | undefined, AlertButton[] | undefined];

beforeEach(() => {
  alert.mockReset();
  network.mockReset();
  vi.stubGlobal('fetch', network);
});
afterEach(() => {
  hooks.reset();
  installDisplayLanguage('ko');
  vi.unstubAllGlobals();
});

describe('settings language item', () => {
  it('is hidden when the display language switch is unavailable', () => {
    expect(languageRow(render())).toBeUndefined();
  });

  it.each(['ko', 'en'] as const)('shows the bilingual title in %s', (language) => {
    installDisplayLanguage(language, [commonEnglishCopy]);
    const row = languageRow(render(fakeSetting(language, language).setting))!;
    expect(row.props.accessibilityLabel).toBe('언어 / Language');
    expect(rowTexts(row)[0]).toBe('언어 / Language');
  });

  it('labels the device option in the display language and keeps language names as they are', () => {
    installDisplayLanguage('ko', [commonEnglishCopy]);
    const korean = fakeSetting('ko', 'ko');
    expect(rowTexts(languageRow(render(korean.setting))!)[1]).toBe('기기 설정 따름');
    languageRow(render(korean.setting))!.props.onPress();
    expect(lastAlert()[0]).toBe('언어 / Language');
    expect(lastAlert()[2]!.map((button) => button.text)).toEqual(['기기 설정 따름', '한국어', 'English', '취소']);

    hooks.reset();
    installDisplayLanguage('en', [commonEnglishCopy]);
    const english = fakeSetting('en', 'en');
    expect(rowTexts(languageRow(render(english.setting))!)[1]).toBe('Follow device settings');
    languageRow(render(english.setting))!.props.onPress();
    expect(lastAlert()[2]!.map((button) => button.text)).toEqual([
      'Follow device settings',
      '한국어',
      'English',
      'Cancel',
    ]);
  });

  it('stores the selection, keeps the screen language and tells both languages to restart', () => {
    installDisplayLanguage('ko', [commonEnglishCopy]);
    const { setting, writes } = fakeSetting('ko', 'ko');
    languageRow(render(setting))!.props.onPress();
    lastAlert()[2]!.find((button) => button.text === 'English')!.onPress!();

    expect(writes).toEqual(['en']);
    const [title, message] = lastAlert();
    expect(title).toBe('언어 / Language');
    expect(message).toBe('앱을 다시 실행하면 적용돼요.\nRestart the app to apply the change.');

    const row = languageRow(render(setting))!;
    expect(rowTexts(row)).toEqual(['언어 / Language', 'English · 앱을 다시 실행하면 적용돼요']);
    // 같은 화면의 다른 항목은 여전히 한국어다.
    expect(text(render(setting))).toContain('계정 관리');
    expect(network).not.toHaveBeenCalled();
  });

  it('marks the pending change in English and keeps the Korean language name', () => {
    installDisplayLanguage('en', [commonEnglishCopy]);
    const { setting, writes } = fakeSetting('en', 'en');
    languageRow(render(setting))!.props.onPress();
    lastAlert()[2]!.find((button) => button.text === '한국어')!.onPress!();

    expect(writes).toEqual(['ko']);
    expect(lastAlert()[1]).toBe('앱을 다시 실행하면 적용돼요.\nRestart the app to apply the change.');
    expect(rowTexts(languageRow(render(setting))!)).toEqual([
      '언어 / Language',
      '한국어 · Applies after you restart the app',
    ]);
  });

  it('clears the stored selection when following the device and shows no pending mark when nothing changes', () => {
    installDisplayLanguage('ko', [commonEnglishCopy]);
    const { setting, writes } = fakeSetting('ko', 'ko');
    setting.select('en');
    languageRow(render(setting))!.props.onPress();
    lastAlert()[2]!.find((button) => button.text === '기기 설정 따름')!.onPress!();

    expect(writes).toEqual(['en', 'auto']);
    expect(rowTexts(languageRow(render(setting))!)).toEqual(['언어 / Language', '기기 설정 따름']);
  });

  it('does nothing when the choice is cancelled', () => {
    installDisplayLanguage('ko', [commonEnglishCopy]);
    const { setting, writes } = fakeSetting('ko', 'ko');
    languageRow(render(setting))!.props.onPress();
    const cancel = lastAlert()[2]!.find((button) => button.style === 'cancel')!;
    expect(cancel.onPress).toBeUndefined();
    expect(writes).toEqual([]);
    expect(alert).toHaveBeenCalledOnce();
  });
});
