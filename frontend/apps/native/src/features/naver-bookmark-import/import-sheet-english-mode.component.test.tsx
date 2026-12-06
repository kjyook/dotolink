import { afterEach, describe, expect, it, vi } from 'vitest';

vi.mock('expo-image', () => ({ Image: 'Image' }));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useEffect: () => undefined,
  useRef: (value: unknown) => ({ current: value }),
  useState: (value: unknown) => [typeof value === 'function' ? (value as () => unknown)() : value, () => undefined],
  useSyncExternalStore: (_subscribe: unknown, snapshot: () => unknown) => snapshot(),
}));
vi.mock('react-native', () => ({
  AccessibilityInfo: { announceForAccessibility: () => undefined, setAccessibilityFocus: () => undefined },
  Clipboard: { getString: async () => '' },
  FlatList: 'FlatList',
  KeyboardAvoidingView: 'KeyboardAvoidingView',
  Modal: 'Modal',
  Platform: { OS: 'ios' },
  Pressable: 'Pressable',
  ScrollView: 'ScrollView',
  StyleSheet: { absoluteFill: {}, create: (styles: unknown) => styles },
  TextInput: 'TextInput',
  View: 'View',
  findNodeHandle: () => 1,
  useWindowDimensions: () => ({ width: 390, height: 844, fontScale: 1 }),
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 47, bottom: 34, left: 0, right: 0 }),
}));
vi.mock('../../components/ui/checkbox-mark', () => ({ CheckboxMark: 'CheckboxMark' }));
vi.mock('../../components/ui', () => ({ Button: 'Button', Text: 'Text' }));

import { installEnglishMode, restoreKoreanMode } from '../../app/english-mode.test-support';
import { countOf, shownStrings, untranslated } from '../saved-place-card-detail/english-mode.test-support';
import { englishCopy } from './copy.en';
import type { NaverImportController, NaverImportView } from './import-controller';
import { NaverImportSheet } from './import-sheet';

interface TreeElement {
  readonly type: unknown;
  readonly props: Record<string, any>;
}

// 장소 이름·주소와 목록 이름은 다른 화면의 UI 문구와 같은 값이다. `설정 닫기`는 공통 패턴에도 맞는다.
const CONTENT = ['설정 닫기', '저장됨', '카페'];
const items = [
  { itemId: 'item-1', itemToken: 'token-1', name: '설정 닫기', address: '저장됨', reason: null },
  { itemId: 'item-2', itemToken: null, name: '카페', address: null, reason: 'ADDRESS_ONLY' },
];
const snapshot = { listTitle: '카페', reportedCount: 2, collectedCount: 2, selectionScope: 'COMPLETE_LIST', items };
const base: NaverImportView = {
  open: true, phase: 'entry', input: '', snapshot: null, selected: [], outcomes: {},
  checkingItem: null, currentItem: null, message: null, retryAt: null,
};

function elements(node: unknown, found: TreeElement[] = []): TreeElement[] {
  if (Array.isArray(node)) node.forEach((child) => elements(child, found));
  else if (node && typeof node === 'object' && 'props' in node) {
    found.push(node as TreeElement);
    elements((node as TreeElement).props.children, found);
  }
  return found;
}

/** 시트와, 목록이 그리는 행에 표시되는 문자열. `Button`은 받은 `label`을 공통 `Text`로 그린다. */
function shown(view: Partial<NaverImportView>) {
  const state = { ...base, ...view } as NaverImportView;
  const controller = { subscribe: () => () => undefined, getSnapshot: () => state } as unknown as NaverImportController;
  const sheet = NaverImportSheet({ controller, onViewArchive: () => undefined, restoreFocus: () => undefined });
  const list = elements(sheet).find((element) => element.type === 'FlatList');
  const rows = (list?.props.data ?? []).map((item: unknown) => {
    const row = list!.props.renderItem({ item }) as TreeElement;
    return (row.type as (props: unknown) => unknown)(row.props);
  });
  return shownStrings([sheet, rows], { textHosts: ['Text'], translatedProps: ['label'] });
}

afterEach(() => restoreKoreanMode());

describe('Naver saved list import in English mode', () => {
  it('shows the link entry without Korean', () => {
    installEnglishMode([englishCopy]);
    const strings = shown({ message: '공유 가능한 네이버 지도 저장 목록의 링크를 넣어 주세요.' });

    expect(untranslated(strings, [])).toEqual([]);
    expect(strings).toEqual(
      expect.arrayContaining([
        'Import Naver places',
        'Bring the places you collected into Saved.',
        'Naver Map share link',
        '[Naver Map] List name https://naver.me/…',
        'Paste',
        'Load list',
        'Enter the link of a shareable Naver Map saved list.',
      ]),
    );
  });

  it('shows the place list in English and keeps place names, addresses and the list name as written', () => {
    const list = { phase: 'list' as const, snapshot: snapshot as never, selected: ['item-1'] };
    const korean = shown(list);
    installEnglishMode([englishCopy]);
    const english = shown(list);

    expect(untranslated(english, CONTENT)).toEqual([]);
    expect(english).toEqual(
      expect.arrayContaining([
        'Choose places to import',
        '카페 · 2 places in total',
        'Select all',
        '1 selected',
        'This pin was saved by address only',
        'Save 1 place',
      ]),
    );
    for (const content of ['설정 닫기', '저장됨', '카페']) {
      expect(countOf(korean, content)).toBeGreaterThan(0);
      expect(countOf(english, content)).toBe(countOf(korean, content));
    }
    expect(english).not.toEqual(expect.arrayContaining(['Close 설정', 'Saved', 'Cafe']));
  });

  it('shows the result summary and the retry time in English', () => {
    installEnglishMode([englishCopy]);
    const strings = shown({
      phase: 'result',
      snapshot: snapshot as never,
      selected: ['item-1', 'item-2'],
      outcomes: { 'item-1': 'SAVED', 'item-2': 'REJECTED' } as never,
      retryAt: Date.now() + 60_000,
    });

    expect(untranslated(strings, CONTENT)).toEqual([]);
    expect(strings).toEqual(expect.arrayContaining(['Added 1 place to Saved', "1 place couldn't be saved.", 'Saved', 'Retry']));
    expect(strings.some((value) => value.includes('1 newly saved · 0 already saved · 1 failed'))).toBe(true);
    expect(strings.some((value) => /^You can try again at \d{1,2}:\d{2}\s?(AM|PM)$/.test(value))).toBe(true);
  });
});
