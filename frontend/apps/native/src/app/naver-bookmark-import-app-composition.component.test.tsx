import { afterEach, expect, it, vi } from 'vitest';
import { elements, hooks, renderedText } from '../features/auth/place-images-lifecycle-test-support';
import { NaverImportController, type NaverImportView } from '../features/naver-bookmark-import/import-controller';

vi.mock('react', async (load) => ({
  ...await load<typeof import('react')>(),
  useEffect: (effect: () => void | (() => void), deps: unknown[]) => hooks.useEffect(effect, deps),
  useRef: (initial: unknown) => hooks.useRef(initial),
  useState: (initial: unknown) => hooks.useState(initial),
  useSyncExternalStore: (_subscribe: unknown, snapshot: () => unknown) => snapshot(),
}));
vi.mock('react-native', () => ({
  AccessibilityInfo: { setAccessibilityFocus: vi.fn() }, Clipboard: { getString: vi.fn() },
  FlatList: 'FlatList', KeyboardAvoidingView: 'KeyboardAvoidingView', Modal: 'Modal',
  Platform: { OS: 'ios' }, Pressable: 'Pressable', ScrollView: 'ScrollView',
  StyleSheet: { create: (value: unknown) => value }, Text: 'Text', TextInput: 'TextInput',
  View: 'View', findNodeHandle: vi.fn(() => 10), useWindowDimensions: () => ({ height: 800, fontScale: 2 }),
}));
vi.mock('expo-image', () => ({ Image: 'Image' }));
vi.mock('react-native-safe-area-context', () => ({ useSafeAreaInsets: () => ({ top: 58, bottom: 34 }) }));
vi.mock('../components/ui', () => ({ Button: 'Button', Text: 'Text' }));

import { AccessibilityInfo, Clipboard, Platform } from 'react-native';
import { NaverImportSheet } from '../features/naver-bookmark-import/import-sheet';

afterEach(() => { hooks.reset(); vi.restoreAllMocks(); vi.unstubAllGlobals(); });

const items = Array.from({ length: 3 }, (_, index) => ({
  itemId: `row-${index}`, position: index, name: `긴 합성 장소 이름 ${index}`, address: '서울 합성 주소',
  eligibility: 'IMPORTABLE' as const, reason: null, itemToken: `fixture-${index}`,
}));
const snapshot: NonNullable<NaverImportView['snapshot']> = {
  schemaVersion: 'naver-bookmark-import.v1', snapshotId: 'snapshot',
  observedAt: '2026-11-10T00:00:00Z', expiresAt: '2026-11-10T00:30:00Z',
  listTitle: '합성 목록', reportedCount: 3, collectedCount: 3,
  completeness: 'COMPLETE', selectionScope: 'COMPLETE_LIST', reason: null, items,
};
const selected = items.map((item) => item.itemId);
function renderState(patch: Partial<NaverImportView>) {
  const controller = new NaverImportController({
    owner: () => ({ principal: 1, dataEpoch: null }), preview: vi.fn(), resolve: vi.fn(), save: vi.fn(),
    createKey: vi.fn(), now: Date.now, saved: vi.fn(),
  });
  controller.open();
  if (Object.keys(patch).length > 0) {
    vi.spyOn(controller, 'getSnapshot').mockReturnValue({ ...controller.getSnapshot(), ...patch });
  }
  const close = vi.spyOn(controller, 'close');
  const restoreFocus = vi.fn();
  const onViewArchive = vi.fn();
  const tree = hooks.render(() => NaverImportSheet({ controller, restoreFocus, onViewArchive }));
  return { tree, controller, close, restoreFocus, onViewArchive };
}
const button = (tree: unknown, label: string) => elements(tree, (node) => node.props.label === label)[0]?.props;

for (const os of ['ios', 'android'] as const) {
  it(`${os} shows the share text example and passes multiline clipboard text to the input`, async () => {
    Platform.OS = os;
    const shareText = '[네이버지도]\n내카페\nhttps://naver.me/AbCd1234';
    const clipboard = vi.mocked(Clipboard.getString).mockClear().mockResolvedValueOnce(shareText);
    const { tree, controller } = renderState({});
    const [input] = elements(tree, (node) => node.type === 'TextInput');
    const example = '[네이버지도] 목록이름 https://naver.me/…';
    expect(input?.props).toMatchObject({ multiline: true, accessibilityHint: example });
    const [placeholder] = elements(tree, (node) => node.type === 'Text' && node.props.children === example);
    expect(placeholder?.props.numberOfLines).toBe(1);
    expect(input?.props.maxLength).toBeUndefined();
    expect(renderedText(tree)).toContain('네이버 지도에서 복사한 내용을 목록 이름까지 그대로 붙여넣어 주세요.');
    expect(clipboard).not.toHaveBeenCalled();
    const [paste] = elements(tree, (node) => node.props.accessibilityLabel === '붙여넣기');
    paste?.props.onPress();
    await vi.waitFor(() => expect(controller.getSnapshot().input).toBe(shareText));
    expect(renderedText(renderState({ input: shareText }).tree)).not.toContain(example);

    const oversized = shareText.padEnd(2048) + '☕️';
    input?.props.onChangeText(oversized);
    expect(controller.getSnapshot().input).toHaveLength(2049);
    await controller.load();
    expect(controller.getSnapshot()).toMatchObject({ phase: 'entry', message: expect.any(String) });
  });
  it.each<{ name: string; view: Partial<NaverImportView>; title: string; action: string; disabled?: boolean }>([
    { name: 'link entry', view: {}, title: '네이버 장소 가져오기', action: '목록 불러오기', disabled: true },
    { name: 'link ready', view: { input: 'https://naver.me/AbCd1234' }, title: '네이버 장소 가져오기', action: '목록 불러오기', disabled: false },
    { name: 'loading', view: { phase: 'loading' }, title: '목록을 불러오고 있어요', action: '불러오는 중', disabled: true },
    { name: 'unselected', view: { phase: 'list', snapshot }, title: '가져올 장소를 골라주세요', action: '선택한 0곳 저장', disabled: true },
    { name: 'selected', view: { phase: 'list', snapshot, selected }, title: '가져올 장소를 골라주세요', action: '선택한 3곳 저장', disabled: false },
    { name: 'saving', view: { phase: 'saving', snapshot, selected, outcomes: { 'row-0': 'SAVED' } }, title: '보관함에 담고 있어요', action: '저장 중 · 1 / 3', disabled: true },
    { name: 'complete', view: { phase: 'result', snapshot, selected, outcomes: { 'row-0': 'SAVED', 'row-1': 'ALREADY_SAVED', 'row-2': 'SAVED' } }, title: '3곳을 보관함에 담았어요', action: '보관함에서 보기' },
    { name: 'partial save', view: { phase: 'result', snapshot, selected, outcomes: { 'row-0': 'SAVED', 'row-1': 'REJECTED', 'row-2': 'NOT_ATTEMPTED' } }, title: '1곳을 보관함에 담았어요', action: '2곳 다시 시도', disabled: false },
    { name: 'partial collection', view: { phase: 'list', snapshot: { ...snapshot, completeness: 'PARTIAL', selectionScope: 'OBSERVED_ROWS', reportedCount: 10, reason: 'FETCH_INCOMPLETE' } }, title: '가져올 장소를 골라주세요', action: '목록 다시 불러오기', disabled: false },
    { name: 'unknown total', view: { phase: 'list', snapshot: { ...snapshot, completeness: 'PARTIAL', selectionScope: 'OBSERVED_ROWS', reportedCount: null, reason: 'FETCH_INCOMPLETE' } }, title: '가져올 장소를 골라주세요', action: '목록 다시 불러오기', disabled: false },
    { name: 'no eligible rows', view: { phase: 'list', snapshot: { ...snapshot, items: items.map((item) => ({ ...item, itemToken: null, eligibility: 'UNAVAILABLE', reason: 'UNAVAILABLE' })) } }, title: '가져올 장소를 골라주세요', action: '선택한 0곳 저장', disabled: true },
    { name: 'access error', view: { phase: 'error', message: '네이버 지도에서 공유 상태를 확인해 주세요.' }, title: '이 목록을 열 수 없어요', action: '다른 링크 붙여넣기' },
    { name: 'empty', view: { phase: 'list', snapshot: { ...snapshot, items: [], reportedCount: 0, collectedCount: 0 } }, title: '가져올 장소를 골라주세요', action: '선택한 0곳 저장', disabled: true },
    { name: 'limit', view: { phase: 'error', message: '장소가 1,000곳 이하인 저장 목록을 공유해 주세요.' }, title: '이 목록을 열 수 없어요', action: '다른 링크 붙여넣기' },
    { name: 'quota', view: { phase: 'result', snapshot, selected, outcomes: { 'row-0': 'SAVED', 'row-1': 'NOT_ATTEMPTED', 'row-2': 'NOT_ATTEMPTED' }, retryAt: Date.now() + 60_000 }, title: '1곳을 보관함에 담았어요', action: '2곳 다시 시도', disabled: true },
    { name: 'unknown', view: { phase: 'result', snapshot, selected, outcomes: { 'row-0': 'SAVED', 'row-1': 'UNKNOWN', 'row-2': 'NOT_ATTEMPTED' } }, title: '1곳을 보관함에 담았어요', action: '저장 결과 확인', disabled: false },
  ])(`${os} renders $name with safe-area, close and action contracts`, ({ view, title, action, disabled }) => {
    Platform.OS = os;
    const { tree, close, restoreFocus, onViewArchive } = renderState(view);
    const [modal] = elements(tree, (node) => node.type === 'Modal');
    expect(modal?.props).toMatchObject({ transparent: true, visible: true, animationType: 'slide' });
    expect(elements(tree, (node) => node.props.accessibilityRole === 'header')[0]?.props.accessibilityLabel).toBe(title);
    expect(button(tree, action)?.disabled ?? false).toBe(disabled ?? false);
    const [sheet] = elements(tree, (node) => node.props.accessibilityViewIsModal);
    expect(sheet?.props.style[1].height).toBeLessThanOrEqual(730);
    expect(sheet?.props.style[1].paddingBottom).toBe(34);
    const [keyboard] = elements(tree, (node) => node.type === 'KeyboardAvoidingView');
    expect(keyboard?.props.behavior).toBe(os === 'ios' ? 'padding' : 'height');
    const [headerClose] = elements(tree, (node) => node.props.accessibilityLabel === '닫기');
    expect(headerClose?.props.style).toMatchObject({ width: 44, minHeight: 44, flexShrink: 0 });
    if (view.message) expect(renderedText(tree)).toContain(view.message);
    if (view.phase === 'saving') {
      expect(elements(tree, (node) => node.props.accessibilityRole === 'progressbar')[0]?.props.accessibilityValue)
        .toEqual({ min: 0, max: 3, now: 1 });
    }
    if (view.snapshot && view.phase !== 'error') {
      const [list] = elements(tree, (node) => node.type === 'FlatList');
      expect(list?.props).toMatchObject({ initialNumToRender: 8, maxToRenderPerBatch: 12, windowSize: 5 });
      if (!view.snapshot.items.length) expect(renderedText(list?.props.ListEmptyComponent)).toBe('저장된 장소가 없어요.');
    }
    if (view.phase === 'list' && view.selected?.length) {
      expect(elements(tree, (node) => renderedText(node).replaceAll('|', '') === '3곳 선택')[0]?.props.style).toMatchObject({ textAlign: 'right', maxWidth: '40%' });
    }
    if (view.snapshot?.selectionScope === 'OBSERVED_ROWS') {
      expect(renderedText(tree)).toContain(view.snapshot.reportedCount === null ? '전체 개수는 확인하지 못했어요.' : '일부 장소가 빠져 있어요.');
      expect(button(tree, '목록 다시 불러오기')?.variant).toBe('secondary');
    }
    vi.stubGlobal('requestAnimationFrame', (callback: () => void) => { callback(); return 1; });
    modal?.props.onShow();
    expect(AccessibilityInfo.setAccessibilityFocus).toHaveBeenCalledWith(10);
    if (action === '보관함에서 보기') {
      button(tree, action)?.onPress();
      expect(onViewArchive).toHaveBeenCalledOnce();
    } else if (view.phase === 'error') button(tree, '닫기')?.onPress();
    else modal?.props.onRequestClose();
    expect(close).toHaveBeenCalledOnce();
    expect(restoreFocus).toHaveBeenCalledOnce();
    modal?.props.onDismiss();
    expect(restoreFocus).toHaveBeenCalledTimes(2);
  });
}

it.each(['ios', 'android'] as const)('renders observed rows directly in the %s sheet and resets selection on reload', async (os) => {
  Platform.OS = os;
  const item = { itemId: 'row', position: 0, name: '합성 장소', address: null,
    eligibility: 'IMPORTABLE', reason: null, itemToken: 'fixture' } as const;
  const now = Date.now();
  const preview = vi.fn().mockResolvedValue({ kind: 'success', value: {
    schemaVersion: 'naver-bookmark-import.v1', snapshotId: 'snapshot', observedAt: new Date(now).toISOString(),
    expiresAt: new Date(now + 1800_000).toISOString(), listTitle: '합성 목록', reportedCount: 2,
    collectedCount: 1, completeness: 'PARTIAL', selectionScope: 'OBSERVED_ROWS', reason: 'FETCH_INCOMPLETE', items: [item],
  } });
  const controller = new NaverImportController({
    owner: () => ({ principal: 1, dataEpoch: null }), preview, resolve: vi.fn(), save: vi.fn(),
    createKey: vi.fn(), now: () => now, saved: vi.fn(),
  });
  const render = () => hooks.render(() => NaverImportSheet({ controller, onViewArchive: vi.fn(), restoreFocus: vi.fn() }));
  const button = (tree: unknown, label: string) => elements(tree, (node) => node.props.label === label)[0]?.props;
  controller.open();
  expect(button(render(), '목록 불러오기')?.disabled).toBe(true);
  controller.editInput('https://naver.me/AbCd1234');
  await controller.load();
  const tree = render();
  expect(elements(tree, (node) => node.type === 'Modal')).toHaveLength(1);
  expect(renderedText(tree)).toContain('2곳 중 1곳을 불러왔어요');
  const [list] = elements(tree, (node) => node.type === 'FlatList');
  expect(list?.props.data).toEqual([item]);
  expect(list?.props.initialNumToRender).toBeLessThan(100);
  expect(button(tree, '목록 다시 불러오기')).toMatchObject({ variant: 'secondary', disabled: false });
  expect(button(tree, '목록 다시 불러오기')?.renderLeadingIcon).toBeUndefined();
  expect(button(tree, '선택한 0곳 저장')?.disabled).toBe(true);
  controller.toggle(item.itemId);
  expect(button(render(), '선택한 1곳 저장')?.disabled).toBe(false);
  await controller.load();
  expect(button(render(), '선택한 0곳 저장')?.disabled).toBe(true);
  expect(preview).toHaveBeenCalledTimes(2);
});
