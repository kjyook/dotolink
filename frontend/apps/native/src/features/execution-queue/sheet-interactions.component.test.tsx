import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { hooks, elements, type TestElement } from '../auth/place-images-lifecycle-test-support';
const native = vi.hoisted(() => ({ platform: 'ios', backs: new Set<() => boolean>(), dismiss: vi.fn(), announce: vi.fn() }));
vi.mock('react', async original => ({ ...await original<typeof import('react')>(), useRef: hooks.useRef.bind(hooks), useState: hooks.useState.bind(hooks), useEffect: hooks.useEffect.bind(hooks), useMemo: hooks.useMemo.bind(hooks) }));
vi.mock('react-native', () => ({ useWindowDimensions: () => ({ width: 375, height: 667 }), View: 'view', ScrollView: 'scroll', Pressable: 'press', Image: 'image', ActivityIndicator: 'activity', Platform: { get OS() { return native.platform; } }, StyleSheet: { create: (v: unknown) => v, absoluteFill: {} }, Keyboard: { dismiss: native.dismiss }, AccessibilityInfo: { announceForAccessibility: native.announce }, BackHandler: { addEventListener: (_: string, cb: () => boolean) => { native.backs.add(cb); return { remove: () => native.backs.delete(cb) }; } } }));
vi.mock('expo-image', () => ({ Image: 'expo-image' }));
vi.mock('@gorhom/bottom-sheet', () => ({ default: 'bottom-sheet', BottomSheetFooter: 'sheet-footer', BottomSheetBackdrop: 'backdrop', BottomSheetScrollView: 'sheet-scroll', BottomSheetTextInput: 'input' }));
vi.mock('react-native-safe-area-context', () => ({ useSafeAreaInsets: () => ({ top: 44, bottom: 34 }) }));
vi.mock('react-native-gesture-handler', () => ({ GestureHandlerRootView: 'gesture-root', GestureDetector: 'gesture', Gesture: { Pan: vi.fn() } }));
vi.mock('../../components/ui', () => ({ Text: 'text', Button: 'button' }));
vi.mock('../auth', async () => ({ ...await import('../auth/course-schedule-request/contract'), ...await import('../auth/recommendation-request/contract'), ...await import('../auth/recommendation-preference-request/contract') }));
import { ScheduleSheet } from './schedule-sheet';
import { LibraryPickerSheet } from './library-picker-sheet';
import { DatePickerSheet, TimePickerSheet } from './date-time-sheet';
import { OrderedPlaces } from './ordered-places';
import { RegionSheet } from './region-sheet';
import { nativeCourseFixture, tick, NOW, TODAY, LIBRARY_ITEMS } from './course-test-fixtures';
import { installEnglishMode, restoreKoreanMode } from '../../app/english-mode.test-support';
import { englishCopy } from './copy.en';
import { expandWith, shownStrings, untranslated } from './english-mode.test-support';
const one = (tree: unknown, key: string, value: unknown): TestElement => { const found = elements(tree, e => e.props[key] === value); expect(found).toHaveLength(1); return found[0]!; };
const flow = (f: ReturnType<typeof nativeCourseFixture>) => ({ controller: f.controller, state: f.controller.getSnapshot(), available: true, authMode: 'authenticated' as const });
beforeEach(() => { hooks.reset(); vi.clearAllMocks(); vi.spyOn(Date, 'now').mockReturnValue(NOW); });
afterEach(() => { hooks.reset(); vi.restoreAllMocks(); vi.useRealTimers(); });
it('keeps a region draft local until confirmation and discards it on dismissal', () => {
  const apply = vi.fn(), close = vi.fn();
  const render = () => hooks.render(() => RegionSheet({ value: '마포구', onApply: apply, onClose: close })) as TestElement;
  let tree = render();
  one(tree, 'testID', 'recommendation-region').props.onChangeText('  성동구  ');
  tree = render(); expect(apply).not.toHaveBeenCalled();
  tree.props.onClose(); expect(close).toHaveBeenCalledOnce(); expect(apply).not.toHaveBeenCalled();
  hooks.reset(); tree = render();
  expect(one(tree, 'testID', 'recommendation-region').props.value).toBe('마포구');
  one(tree, 'testID', 'recommendation-region').props.onChangeText('  성동구  ');
  tree = render(); one(tree.props.footer, 'label', '이 지역으로 적용').props.onPress();
  expect(apply).toHaveBeenCalledExactlyOnceWith('성동구');
});
it('validates the region using the existing Unicode limit and explicitly applies no restriction', () => {
  const apply = vi.fn();
  const render = () => hooks.render(() => RegionSheet({ value: '마포구', onApply: apply, onClose() {} })) as TestElement;
  let tree = render();
  one(tree, 'testID', 'recommendation-region').props.onChangeText('가'.repeat(81)); tree = render();
  const invalid = one(tree.props.footer, 'label', '이 지역으로 적용');
  expect(invalid.props.disabled).toBe(true); invalid.props.onPress(); expect(apply).not.toHaveBeenCalled();
  one(tree, 'testID', 'recommendation-region').props.onChangeText('😀'.repeat(80)); tree = render();
  expect(one(tree.props.footer, 'label', '이 지역으로 적용').props.disabled).toBe(false);
  one(tree, 'accessibilityLabel', '지역 상관없음').props.onPress(); tree = render();
  expect(apply).not.toHaveBeenCalled(); one(tree.props.footer, 'label', '이 지역으로 적용').props.onPress();
  expect(apply).toHaveBeenCalledExactlyOnceWith('');
});
it('Android Back closes the overlay first and its keyboard policy restores the sheet height', () => {
  native.platform = 'android'; const close = vi.fn();
  const tree = hooks.render(() => ScheduleSheet({ title: '고르기', children: null, footer: null, onClose: close })) as TestElement;
  const sheet = elements(tree, e => e.type === 'bottom-sheet')[0]!;
  expect(sheet.props).toMatchObject({ keyboardBehavior: 'interactive', keyboardBlurBehavior: 'restore', android_keyboardInputMode: 'adjustResize', enablePanDownToClose: true });
  // Confirm actions belong to the library's fixed footer, outside scroll content.
  expect(sheet.props.footerComponent).toBeTypeOf('function');
  expect([...native.backs][0]!()).toBe(true); expect(close).toHaveBeenCalledOnce();
  sheet.props.onChange(-1); expect(close).toHaveBeenCalledTimes(2); hooks.reset(); expect(native.backs.size).toBe(0);
});
it('keeps the footer and backdrop mounted when the selection label changes', () => {
  const render = (footer: string) => elements(hooks.render(() =>
    ScheduleSheet({ title: '고르기', children: null, footer, onClose() {} })), e => e.type === 'bottom-sheet')[0]!;
  const first = render('0곳 선택 완료');
  const next = render('1곳 선택 완료');
  expect(next.props.footerComponent).toBe(first.props.footerComponent);
  expect(next.props.backdropComponent).toBe(first.props.backdropComponent);
});
it('date sheet changes only its draft, supports next month and applies on explicit confirmation', () => {
  const apply = vi.fn(), close = vi.fn(); const render = () => hooks.render(() => DatePickerSheet({ value: TODAY, onApply: apply, onClose: close })) as TestElement;
  let tree = render(); one(tree, 'testID', 'date-2026-10-05').props.onPress(); tree = render();
  expect(apply).not.toHaveBeenCalled(); tree.props.onClose(); expect(close).toHaveBeenCalledOnce(); expect(apply).not.toHaveBeenCalled();
  tree.props.footer.props.onPress(); expect(apply).toHaveBeenCalledWith('2026-10-05');
  one(tree, 'accessibilityLabel', '다음 달').props.onPress(); tree = render(); expect(one(tree, 'testID', 'date-2026-11-01')).toBeDefined();
});
it.each([['2026-11-02', 30], ['2027-05-01', 31], ['2028-02-01', 29]] as const)('aligns every date under its weekday, including trailing blanks: %s', (value, count) => {
  const tree = hooks.render(() => DatePickerSheet({ value, onApply() {}, onClose() {} }));
  const weeks = elements(tree, e => e.props.testID === 'calendar-week');
  const dates: string[] = [];
  for (const week of weeks) {
    const cells = week.props.children as TestElement[];
    expect(cells).toHaveLength(7);
    cells.forEach((cell, column) => {
      const date = cell.props.accessibilityLabel as string | undefined;
      if (!date) return;
      expect(new Date(date + 'T12:00:00Z').getUTCDay()).toBe(column);
      dates.push(date);
    });
  }
  expect(new Set(dates).size).toBe(count);
  expect(dates[0]).toBe(value.slice(0, 7) + '-01');
  expect(dates.at(-1)).toBe(value.slice(0, 7) + '-' + count);
});
it('time sheet retains minutes, handles noon/midnight and explicitly clears to null', () => {
  const apply = vi.fn(); const render = () => hooks.render(() => TimePickerSheet({ value: '00:07', onApply: apply, onClose() {} })) as TestElement;
  let tree = render(); const wheels = elements(tree, e => typeof e.type === 'function' && e.props.values);
  expect(wheels.map(e => e.props.values.length)).toEqual([2, 12, 60]);
  expect(apply).not.toHaveBeenCalled(); wheels[0]!.props.onChange(1); tree = render();
  one(tree.props.footer, 'label', '오후 12:07로 선택').props.onPress(); expect(apply).toHaveBeenLastCalledWith('12:07');
  one(tree.props.footer, 'label', '시간은 정하지 않을게요').props.onPress(); expect(apply).toHaveBeenLastCalledWith(null);
});
it('scrolls without publishing and restores the picker position and selection after details', async () => {
  const f = nativeCourseFixture(), c = f.controller;
  c.createCourse('CAFE'); await tick(); c.openLibraryPicker();
  const render = () => hooks.render(() => LibraryPickerSheet({ flow: flow(f) })) as TestElement;
  const scrollOf = (tree: TestElement) => elements(tree, e => e.type === 'sheet-scroll')[0]!;
  const [selected, detail] = LIBRARY_ITEMS.map(item => item.cardId);
  const tree = render();
  tree.props.onDetentChange(1);
  one(tree, 'testID', 'place-choice-' + selected).props.onPress();
  const before = c.getSnapshot(), changed = vi.fn(), unsubscribe = c.subscribe(changed);
  const scroll = scrollOf(tree);
  scroll.props.onContentSizeChange(375, 2000);
  for (let y = 4; y <= 480; y += 4) scroll.props.onScroll({ nativeEvent: { contentOffset: { y } } });
  expect(changed).not.toHaveBeenCalled();
  expect(c.getSnapshot()).toBe(before);

  one(tree, 'testID', 'place-detail-' + detail).props.onPress();
  expect(changed).toHaveBeenCalledOnce();
  expect(c.getSnapshot()).toMatchObject({ picker: { open: true, detent: 1, scrollOffset: 480 }, placeDetail: { cardId: detail }, courseDraft: { cardIds: [selected] } });
  expect(c.getSnapshot().libraryCursor).toBe(before.libraryCursor);
  expect(c.getSnapshot().search).toBe(before.search);

  // The retained page removes its sheet while the detail page is active.
  c.closePlaceDetail(); hooks.reset();
  const returned = render(), returnedScroll = scrollOf(returned), scrollTo = vi.fn();
  returnedScroll.props.ref.current = { scrollTo };
  returnedScroll.props.onContentSizeChange(375, 2000);
  expect(scrollTo).not.toHaveBeenCalled();
  returned.props.onDetentChange(1);
  returnedScroll.props.onContentSizeChange(375, 2010);
  expect(scrollTo).toHaveBeenCalledExactlyOnceWith({ y: 480, animated: false });
  expect(one(returned, 'testID', 'place-choice-' + selected).props.accessibilityState.checked).toBe(true);
  returned.props.onClose();
  expect(native.dismiss).toHaveBeenCalled(); expect(c.getSnapshot().courseDraft).toBe(before.courseDraft);
  unsubscribe(); c.dispose();
});
it('previews a ten-stop drag, auto-scrolls at the edge, cancels cleanly and commits exactly once on drop', async () => {
  const f = nativeCourseFixture(); f.store.libraryItems = Array.from({ length: 11 }, (_, i) => ({ ...LIBRARY_ITEMS[0]!, cardId: '19500000-0000-4000-8000-' + String(i + 100).padStart(12, '0') }));
  f.controller.createCourse('CAFE'); await tick(); f.store.libraryItems.forEach(item => f.controller.togglePlace(item.cardId)); const ids = f.controller.getSnapshot().courseDraft!.cardIds;
  expect(ids).toHaveLength(10); vi.useFakeTimers(); const move = vi.spyOn(f.controller, 'movePlace');
  const render = () => hooks.render(() => OrderedPlaces({ flow: flow(f) })); let tree = render();
  const viewport = elements(tree, e => e.props.onLayout && !e.props.testID)[0]!, scroll = elements(tree, e => e.type === 'scroll')[0]!;
  viewport.props.ref.current = { measureInWindow: (fn: Function) => fn(0, 100, 335, 420) }; viewport.props.onLayout({ nativeEvent: { layout: { height: 420 } } });
  const scrollTo = vi.fn(); scroll.props.ref.current = { scrollTo }; scroll.props.onContentSizeChange(335, 1040);
  ids.forEach((id, i) => one(tree, 'testID', 'ordered-place-' + id).props.onLayout({ nativeEvent: { layout: { y: i * 104, height: 96 } } }));
  const handle = elements(tree, e => typeof e.props.start === 'function')[0]!;
  handle.props.start(148); handle.props.update(149); handle.props.finish(true);
  expect(f.controller.getSnapshot().courseDraft!.cardIds).toEqual(ids); move.mockClear();
  handle.props.start(148); handle.props.update(515); await vi.advanceTimersByTimeAsync(800); tree = render();
  expect(scrollTo).toHaveBeenCalled(); expect(f.controller.getSnapshot().courseDraft!.cardIds).toEqual(ids); expect(move).not.toHaveBeenCalled();
  handle.props.finish(false); expect(move).not.toHaveBeenCalled(); expect(f.controller.getSnapshot().courseDraft!.cardIds).toEqual(ids);
  handle.props.start(148); handle.props.update(980); handle.props.finish(true); expect(move).toHaveBeenCalledTimes(1);
  expect(f.controller.getSnapshot().courseDraft!.cardIds.at(-1)).toBe(ids[0]); f.controller.dispose();
});

it('retained detail and picker close callbacks cannot dismiss a newer presentation or owner', async () => {
  const f = nativeCourseFixture(), c = f.controller;
  c.createCourse('CAFE'); await tick(); c.openLibraryPicker(); c.openPlaceDetail(LIBRARY_ITEMS[0]!.cardId);
  const previous = c.getSnapshot().placeDetail;
  c.closePlaceDetail(previous, 1); c.openPlaceDetail(LIBRARY_ITEMS[0]!.cardId);
  const current = c.getSnapshot().placeDetail;
  c.closePlaceDetail(previous, 1); expect(c.getSnapshot().placeDetail).toBe(current);
  f.store.owner = 2; c.setContext(2, true, true); c.createCourse('CAFE'); await tick(); c.openLibraryPicker(); c.openPlaceDetail(LIBRARY_ITEMS[0]!.cardId);
  const nextOwner = c.getSnapshot().placeDetail;
  c.closePlaceDetail(current, 1); c.closeLibraryPicker(1);
  expect(c.getSnapshot().placeDetail).toBe(nextOwner); expect(c.getSnapshot().picker.open).toBe(true); c.dispose();
});

it('same-owner epoch recovery restores the picker and detail only after preference revalidation', async () => {
  let epoch = 1; const f = nativeCourseFixture({ principalEpoch: () => epoch }), c = f.controller;
  c.openRecommendation(); await tick(); c.switchCreationMethod('manual'); await tick(); c.openLibraryPicker(); c.rememberLibraryPresentation(1, 320);
  c.togglePlace(LIBRARY_ITEMS[0]!.cardId); c.openPlaceDetail(LIBRARY_ITEMS[0]!.cardId);
  const draft = c.getSnapshot().courseDraft;
  epoch = 2; c.setContext(1, false, false, true, epoch);
  expect(c.getSnapshot().view.kind).toBe('preference'); expect(c.getSnapshot().placeDetail).toBeNull(); expect(c.getSnapshot().picker.open).toBe(false);
  c.setContext(1, true, true, true, epoch); await tick();
  expect(c.getSnapshot().view.kind).toBe('places'); expect(c.getSnapshot().courseDraft).toBe(draft);
  expect(c.getSnapshot().picker).toEqual({ open: true, detent: 1, scrollOffset: 320 });
  expect(c.getSnapshot().placeDetail).toEqual({ cardId: LIBRARY_ITEMS[0]!.cardId, principalEpoch: 2 }); c.dispose();
});

it('shows the date, time and region sheets in English and keeps a typed region as written', () => {
  const rules = { skip: ['CourseIcon', 'RoundIcon'] };
  // 시트가 쓰는 hook은 `hooks.render` 안에서만 동작하므로 펼치는 일도 그 안에서 한다.
  const shown = (render: () => unknown) => { hooks.reset(); return shownStrings(hooks.render(() => expandWith(render(), rules)), { textHosts: ['text'] }); };
  const sheets = () => [
    ...shown(() => DatePickerSheet({ value: TODAY, onApply: vi.fn(), onClose: vi.fn() })),
    ...shown(() => TimePickerSheet({ value: '09:05', onApply: vi.fn(), onClose: vi.fn() })),
    // 지역은 사용자가 입력한 값이다. 공통 사전에 있는 문구와 같아도 그대로 둔다.
    ...shown(() => RegionSheet({ value: '저장됨', onApply: vi.fn(), onClose: vi.fn() })),
  ];
  const korean = sheets();
  hooks.reset();
  installEnglishMode([englishCopy]);
  const english = sheets();
  restoreKoreanMode();

  expect(korean).toEqual(expect.arrayContaining(['10월 4일로 정하기', '오전 9:05로 선택', '선택한 시간 오전 9:05', '3 / 80자 · 비워 두면 지역 상관없음']));
  expect(untranslated(english, [])).toEqual([]);
  expect(english).toEqual(expect.arrayContaining([
    'Choose a date', 'Close Choose a date', 'Previous month', 'Next month', 'October 2026', 'Sun', 'Sat', 'Set to October 4',
    'You can choose from today onward. Closing keeps the previous date.',
    'Start time', 'Select 9:05 AM', "I won't set a time", 'AM or PM', 'AM', 'PM', 'Hour', 'min', 'Hour 9', 'Minute 05', 'Next value', 'Previous value', 'Selected time 9:05 AM',
    'Choose an area', 'Any area', 'Enter an area', 'e.g. Mapo-gu, Seongdong-gu', '3 / 80 characters · empty means any area', 'Apply this area',
  ]));
});
