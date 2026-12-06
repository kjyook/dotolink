import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
vi.mock('../map', () => ({ RoutePreviewMap: 'route-preview-map' }));
vi.mock('../community-board/ui/board-toast', () => ({ BoardToast: 'board-toast' }));
vi.mock('expo-image', () => ({ Image: 'expo-image' }));
vi.mock('@gorhom/bottom-sheet', () => ({ default: 'bottom-sheet', BottomSheetFooter: 'sheet-footer', BottomSheetBackdrop: 'sheet-backdrop', BottomSheetScrollView: 'sheet-scroll', BottomSheetTextInput: 'sheet-input' }));
vi.mock('react-native-safe-area-context', () => ({ useSafeAreaInsets: () => ({ top: 0, bottom: 0, left: 0, right: 0 }) }));
vi.mock('react-native-gesture-handler', () => ({ GestureHandlerRootView: 'gesture-root', GestureDetector: 'gesture', Gesture: { Pan: () => { const handlers: Record<string, unknown> = {}; const chain: Record<string, any> = { handlers }; for (const key of ['enabled', 'activateAfterLongPress', 'runOnJS', 'onStart', 'onUpdate', 'onFinalize']) chain[key] = (value: unknown) => { handlers[key] = value; return chain; }; return chain; } } }));
import { readFileSync } from 'node:fs';
import { AccessibilityInfo, Alert, Keyboard } from 'react-native';
import type { NativeCourseFlow } from './use-native-course-flow';

const hooks = vi.hoisted(() => {
  type Effect = { deps?: readonly unknown[]; cleanup?: () => void };
  const slots: unknown[] = [], refs: Array<{ current: unknown }> = [], effects: Effect[] = [];
  let si = 0, ri = 0, ei = 0;
  const pending: Array<() => void> = [];
  const same = (a?: readonly unknown[], b?: readonly unknown[]) => a !== undefined && b !== undefined && a.length === b.length && a.every((v, i) => v === b[i]);
  return {
    begin: () => { si = 0; ri = 0; ei = 0; },
    reset: () => { effects.forEach((e) => e.cleanup?.()); slots.length = refs.length = effects.length = pending.length = 0; si = ri = ei = 0; },
    flush: () => { while (pending.length) pending.shift()!(); },
    useRef<T>(initial: T) { const i = ri++; refs[i] ??= { current: initial }; return refs[i] as { current: T }; },
    useState<T>(initial: T | (() => T)) {
      const i = si++; if (!(i in slots)) slots[i] = typeof initial === 'function' ? (initial as () => T)() : initial;
      return [slots[i] as T, (next: T | ((old: T) => T)) => { slots[i] = typeof next === 'function' ? (next as (old: T) => T)(slots[i] as T) : next; }] as const;
    },
    useEffect(effect: () => void | (() => void), deps?: readonly unknown[]) {
      const i = ei++; if (same(effects[i]?.deps, deps)) return;
      pending.push(() => { effects[i]?.cleanup?.(); const cleanup = effect(); effects[i] = { deps, cleanup: typeof cleanup === 'function' ? cleanup : undefined }; });
    },
  };
});
const native = vi.hoisted(() => ({ back: undefined as (() => boolean) | undefined, focus: vi.fn(), announcements: vi.fn(), alerts: vi.fn(), dismiss: vi.fn() }));
vi.mock('react', async (original) => ({ ...(await original<typeof import('react')>()), useRef: hooks.useRef, useState: hooks.useState, useEffect: hooks.useEffect }));
vi.mock('react-native', () => ({
  AccessibilityInfo: { setAccessibilityFocus: native.focus, announceForAccessibility: native.announcements },
  ActivityIndicator: 'activity', Alert: { alert: native.alerts },
  BackHandler: { addEventListener: (_event: string, handler: () => boolean) => { native.back = handler; return { remove: () => { native.back = undefined; } }; } },
  findNodeHandle: () => 91,
  InteractionManager: { runAfterInteractions: (fn: () => void) => { fn(); return { cancel: vi.fn() }; } },
  Keyboard: { dismiss: native.dismiss }, KeyboardAvoidingView: 'keyboard-view', Modal: 'modal', Platform: { OS: 'ios' },
  Pressable: 'button', RefreshControl: 'refresh-control', ScrollView: 'scroll', TextInput: 'input', View: 'view', Image: 'image',
  StyleSheet: { create: (styles: unknown) => styles },
}));
vi.mock('../auth', async () => ({ ...(await import('../auth/course-schedule-request/contract')), ...(await import('../auth/recommendation-request/contract')), ...(await import('../auth/recommendation-preference-request/contract')), SavedPlaceImagesQuery: 'images-query', useNativeAuth: vi.fn() }));
vi.mock('../../components/layout/feature-header', () => ({ FeatureHeader: 'feature-header', DotoLinkLogo: 'logo' }));
vi.mock('../../components/ui', () => ({ Text: 'text', Surface: 'surface', Button: 'action' }));
vi.mock('../../components/ui/loading-skeleton', () => ({ SkeletonBlock: 'skeleton', useSkeletonMotion: () => null }));
import { NativeCoursePages, CourseScheduleScreen, CourseScheduleCard, CourseStopList, coursePreviewStops, scheduleArrivalTimes } from './execution-queue-screen';
import { CourseMosaic } from './course-mosaic';
import { LibraryPickerSheet } from './library-picker-sheet';
import { OrderedPlaces } from './ordered-places';
import { DatePickerSheet, TimePickerSheet } from './date-time-sheet';
import { CourseIcon } from './course-icon';
import { CourseThumbnail } from './course-thumbnail';
import { CourseLoading } from './course-loading';
import { Notice, Pill, StopRow, StopsCover, courseCoverUrl } from './schedule-ui';
import type { ClientCourseStop } from '@pinpop/shared';
import { CARD_IDS, COURSE_ID, NOW, SCHEDULE_IDS, TODAY, courseDetail, featureProblem, nativeCourseFixture, tick } from './course-test-fixtures';
import { installEnglishMode, restoreKoreanMode } from '../../app/english-mode.test-support';
import { translateText } from '../../components/ui/localization';
import { englishCopy } from './copy.en';
import { CoursePlaceImages } from './course-place-images';
import { DragHandle } from './drag-reorder';
import { countOf, expandWith, shownStrings, untranslated, type ExpandRules } from './english-mode.test-support';
import { CourseCover } from './schedule-ui';
import { FeedbackModal, FeedbackPanel } from '../../components/ui/feedback-modal';

interface Element { readonly type: unknown; readonly props: Readonly<Record<string, unknown>> }
function elements(root: unknown, predicate: (node: Element) => boolean): Element[] {
  const found: Element[] = [];
  const walk = (node: unknown) => {
    if (Array.isArray(node)) { node.forEach(walk); return; }
    if (node === null || typeof node !== 'object' || !('type' in node) || !('props' in node)) return;
    const el = node as Element;
    if (el.type === 'modal' && !el.props.visible) return;
    if (predicate(el)) found.push(el);
    walk(el.props.children);
  };
  walk(root); return found;
}
const all = (root: unknown) => elements(root, () => true);
const one = (root: unknown, property: string, value: unknown) => {
  const matches = elements(root, (el) => el.props[property] === value);
  expect(matches, property + '=' + String(value)).toHaveLength(1); return matches[0]!;
};
const invoke = (el: Element, name = 'onPress', value?: unknown) => {
  expect(el.props.disabled).not.toBe(true);
  (el.props[name] as (value?: unknown) => void)(value);
};
const copy = (root: unknown): string => {
  if (typeof root === 'string' || typeof root === 'number') return String(root);
  if (Array.isArray(root)) return root.map(copy).join(' ');
  return root !== null && typeof root === 'object' && 'props' in root ? copy((root as Element).props.children) : '';
};
const focusRefs = new Map<string, ReturnType<typeof vi.fn>>();
function screen(subject: ReturnType<typeof nativeCourseFixture>, overrides: Partial<NativeCourseFlow> = {}) {
  hooks.begin();
  const flow: NativeCourseFlow = { controller: subject.controller, state: subject.controller.getSnapshot(), authMode: 'authenticated', available: true, ...overrides };
  const root = CourseScheduleScreen({ flow, onOpenAuth: onOpenAuth });
  all(root).forEach((el) => {
    const ref = el.props.ref as { current: unknown } | undefined;
    if (ref !== undefined && typeof ref === 'object') {
      const label = String(el.props.accessibilityLabel ?? 'title');
      if (!focusRefs.has(label)) focusRefs.set(label, vi.fn());
      ref.current = { focus: focusRefs.get(label) };
    }
  });
  hooks.flush(); return root;
}
function picker(f: ReturnType<typeof nativeCourseFixture>) { hooks.begin(); const root = LibraryPickerSheet({ flow: { controller: f.controller, state: f.controller.getSnapshot(), available: true, authMode: 'authenticated' } }); hooks.flush(); return root; }
function ordered(f: ReturnType<typeof nativeCourseFixture>) { hooks.begin(); const root = OrderedPlaces({ flow: { controller: f.controller, state: f.controller.getSnapshot(), available: true, authMode: 'authenticated' } }); hooks.flush(); return root; }
function setDate(f: ReturnType<typeof nativeCourseFixture>, value: string) { invoke(one(screen(f), 'accessibilityLabel', '일정 날짜 고르기')); const sheet = elements(screen(f), e => e.type === DatePickerSheet)[0]!; invoke(sheet, 'onApply', value); }
function setTime(f: ReturnType<typeof nativeCourseFixture>, value: string | null) { invoke(one(screen(f), 'accessibilityLabel', '시작 시간 고르기')); const sheet = elements(screen(f), e => e.type === TimePickerSheet)[0]!; invoke(sheet, 'onApply', value); }
/** CourseStopList renders StopRow elements; expand them so their visible copy can be asserted. */
const stopCopy = (list: Element) => copy(elements(CourseStopList(list.props as Parameters<typeof CourseStopList>[0]), el => el.type === StopRow)
  .map(el => StopRow(el.props as Parameters<typeof StopRow>[0])));
const onOpenAuth = vi.fn();
beforeEach(() => { hooks.reset(); vi.clearAllMocks(); native.back = undefined; focusRefs.clear(); vi.spyOn(Date, 'now').mockReturnValue(NOW); });
afterEach(() => { hooks.reset(); vi.restoreAllMocks(); });

it('keeps date reads separate from pull refresh and preserves visible rows during refresh', async () => {
  const f = nativeCourseFixture(); await tick();
  screen(f);
  const original = f.read.getMockImplementation()!;
  let finish!: () => void;
  f.read.mockImplementation((request, signal) => new Promise(resolve => {
    if (request.kind === 'schedules') finish = () => { void original(request, signal).then(resolve); };
    else void original(request, signal).then(resolve);
  }));
  f.controller.selectDate('2026-10-05');
  let root = screen(f);
  const refresh = (tree: unknown) => elements(tree, e => e.type === 'scroll')[0]!.props.refreshControl as Element;
  expect(refresh(root).props.refreshing).toBe(false);
  expect(elements(root, e => e.type === CourseLoading && e.props.kind === 'schedule')).toHaveLength(1);
  expect(copy(root)).not.toContain('은 아직 비어 있어요');
  expect(elements(root, e => e.type === CourseScheduleCard)).toHaveLength(0);
  finish(); await tick(); root = screen(f);
  expect(copy(root)).toContain('10월 5일은 아직 비어 있어요');
  f.controller.selectDate(TODAY); screen(f); finish(); await tick(); root = screen(f);
  expect(elements(root, e => e.type === CourseScheduleCard)).toHaveLength(2);
  invoke(refresh(root), 'onRefresh'); root = screen(f);
  expect(refresh(root).props.refreshing).toBe(true);
  expect(elements(root, e => e.type === CourseScheduleCard)).toHaveLength(2);
  expect(elements(root, e => e.type === CourseLoading)).toHaveLength(0);
  finish(); await tick();
  expect(refresh(screen(f)).props.refreshing).toBe(false);
});

it('explains invalid sheet searches without sending them or losing selected places', async () => {
  const f = nativeCourseFixture(); await tick(); f.controller.createCourse(); await tick(); f.controller.openLibraryPicker();
  invoke(one(picker(f), 'testID', 'place-choice-' + CARD_IDS[0])); f.library.mockClear();
  for (const query of ['카', '가'.repeat(65)]) {
    invoke(one(picker(f), 'accessibilityLabel', '저장 장소 이름 검색'), 'onChangeText', query);
    invoke(one(picker(f), 'accessibilityLabel', '저장 장소 검색')); await tick();
    expect(copy(picker(f))).toContain('검색어는 2~64자로 입력해주세요.');
    expect(f.library).not.toHaveBeenCalled(); expect(f.controller.getSnapshot().courseDraft!.cardIds).toEqual([CARD_IDS[0]]);
  }
  invoke(one(picker(f), 'accessibilityLabel', '저장 장소 이름 검색'), 'onChangeText', '장소 2');
  invoke(one(picker(f), 'accessibilityLabel', '저장 장소 검색')); await tick();
  expect(f.library).toHaveBeenCalledOnce(); expect(f.controller.getSnapshot().librarySearchError).toBeNull(); f.controller.dispose();
});

it('shows the course-name contract beside the field and counts Unicode characters before saving', async () => {
  const f = nativeCourseFixture(); await tick(); f.controller.createCourse(); await tick();
  f.controller.togglePlace(CARD_IDS[0]); f.controller.showOrder();
  invoke(one(screen(f), 'label', '코스 저장하기'));
  expect(copy(one(screen(f), 'testID', 'course-name-error'))).toBe('코스 이름을 1~80자로 입력해주세요.');
  expect(f.mutate).not.toHaveBeenCalled();
  invoke(one(screen(f), 'accessibilityLabel', '코스 이름'), 'onChangeText', '가'.repeat(81));
  expect(copy(one(screen(f), 'testID', 'course-name-counter'))).toMatch(/81\s*\/\s*80/);
  invoke(one(screen(f), 'label', '코스 저장하기')); expect(f.mutate).not.toHaveBeenCalled();
  invoke(one(screen(f), 'accessibilityLabel', '코스 이름'), 'onChangeText', '🌰'.repeat(80));
  expect(copy(one(screen(f), 'testID', 'course-name-counter'))).toMatch(/80\s*\/\s*80/);
  expect(elements(screen(f), e => e.props.testID === 'course-name-error')).toHaveLength(0);
  invoke(one(screen(f), 'label', '코스 저장하기')); await tick();
  expect(f.mutate).toHaveBeenCalledOnce(); expect(copy(screen(f))).toContain('코스를 저장했어요.');
  expect(focusRefs.get('코스 이름')).toHaveBeenCalled(); f.controller.dispose();
});

it('defers the date with explicit saved-course copy and never creates a schedule', async () => {
  const f = nativeCourseFixture(); await tick(); const scheduleCount = f.store.schedules.length;
  f.controller.createCourse(); await tick(); f.controller.togglePlace(CARD_IDS[0]); f.controller.showOrder(); f.controller.setCourseName('나중에 떠날 코스');
  invoke(one(screen(f), 'label', '코스 저장하기')); await tick();
  expect(copy(screen(f))).toContain('날짜를 나중에 정해도 코스는 내 코스에 남아요.');
  setDate(f, '2026-10-05');
  invoke(one(screen(f), 'label', '날짜는 나중에 정할게요'));
  expect(native.alerts.mock.calls.at(-1)!.slice(0, 2)).toEqual(['날짜와 시간 입력을 그만둘까요?', '코스는 내 코스에 그대로 남아요. 날짜는 나중에 정할 수 있어요.']);
  native.alerts.mock.calls.at(-1)![2][1].onPress(); await tick();
  expect(f.store.schedules).toHaveLength(scheduleCount); expect(f.mutate).toHaveBeenCalledOnce();
  expect(f.controller.getSnapshot().view.kind).toBe('course'); f.controller.dispose();
});

describe('Native actual course and schedule component flow, synthetic OS ports', () => {
  it('shows the calendar, unique row callbacks, current full stop detail and optional time copy', async () => {
    const s = nativeCourseFixture(); await tick(); const root = screen(s);
    const header = elements(root, (el) => el.type === 'feature-header')[0]!;
    expect(header.props.title).toBe('일정');
    const days = elements(root, (el) => typeof el.props.accessibilityLabel === 'string' && /^2026-\d\d-\d\d, 일정/.test(el.props.accessibilityLabel as string));
    expect(days.map((el) => String(el.props.accessibilityLabel).slice(0, 10))).toEqual(['2026-09-28','2026-09-29','2026-09-30','2026-10-01','2026-10-02','2026-10-03','2026-10-04']);
    const rows = elements(root, (el) => el.type === CourseScheduleCard);
    expect(rows.map((el) => (el.props.schedule as { scheduleId: string }).scheduleId)).toEqual(SCHEDULE_IDS);
    // Every schedule of the day is the same full card with its own route-detail entry.
    const cards = rows.map((el) => CourseScheduleCard(el.props as Parameters<typeof CourseScheduleCard>[0]));
    expect(cards.map((card) => card.props.testID)).toEqual(SCHEDULE_IDS.map((id) => 'schedule-row-' + id));
    for (const card of cards) expect(one(card, 'accessibilityLabel', '동선 상세 보기').props.disabled).not.toBe(true);
    const row = cards[1]!;
    expect(elements(row, (el) => el.type === StopsCover)[0]!.props.meta).toMatch(/^시간 미정 · /);
    invoke(one(row, 'accessibilityLabel', '동선 상세 보기')); await tick();
    expect(s.controller.getSnapshot().view).toEqual({ kind: 'schedule', scheduleId: SCHEDULE_IDS[1] });
    const detail = screen(s);
    const stops = elements(detail, (el) => el.type === CourseStopList)[0]!;
    expect(stopCopy(stops)).toContain('서울 성동구 1');
    expect(stopCopy(stops)).toContain('서울 성동구 2');
    expect(elements(detail, (el) => el.type === Notice && el.props.text === '이 일정의 날짜와 시간만 바뀌어요. 코스는 그대로 보관돼요.')).toHaveLength(1);
    expect(copy(detail)).not.toMatch(/추천|진행률|방문 완료|지도 열기|도착 시각|메모/);
  });

  it('uses server search/category requests and preserves selections for accessible reorder', async () => {
    const s = nativeCourseFixture(); await tick(); s.controller.createCourse(); await tick(); s.controller.openLibraryPicker();
    invoke(one(picker(s), 'testID', 'place-choice-' + CARD_IDS[0]));
    invoke(one(picker(s), 'accessibilityLabel', '저장 장소 이름 검색'), 'onChangeText', '장소 2');
    invoke(one(picker(s), 'accessibilityLabel', '저장 장소 검색')); await tick();
    expect(s.library.mock.calls.at(-1)![0]).toMatchObject({ q: '장소 2', category: 'CAFE', limit: 20 });
    expect(s.controller.getSnapshot().courseDraft!.cardIds).toEqual([CARD_IDS[0]]);
    expect(elements(picker(s), el => el.props.testID === 'place-choice-' + CARD_IDS[0])).toHaveLength(0);
    invoke(one(picker(s), 'testID', 'place-choice-' + CARD_IDS[1])); s.controller.closeLibraryPicker(); hooks.reset();
    invoke(one(screen(s), 'testID', 'course-next')); invoke(one(screen(s), 'accessibilityLabel', '코스 이름'), 'onChangeText', '  원문 이름  '); hooks.reset();
    invoke(one(ordered(s), 'testID', 'drag-place-' + CARD_IDS[1]), 'onAccessibilityAction', { nativeEvent: { actionName: 'decrement' } });
    expect(s.controller.getSnapshot().courseDraft).toMatchObject({ name: '  원문 이름  ', cardIds: [CARD_IDS[1], CARD_IDS[0]] });
    invoke(one(ordered(s), 'testID', 'drag-place-' + CARD_IDS[1]), 'onAccessibilityAction', { nativeEvent: { actionName: 'increment' } });
    expect(s.controller.getSnapshot().courseDraft!.cardIds).toEqual(CARD_IDS);
    expect(AccessibilityInfo.announceForAccessibility).toHaveBeenCalledWith('방문 순서를 변경했어요.'); s.controller.dispose();
  });

  it('creates a course then registers a date without inventing midnight; clearing time survives current GET', async () => {
    const s = nativeCourseFixture(); await tick(); s.controller.createCourse(); await tick();
    s.controller.togglePlace(CARD_IDS[0]);
    invoke(one(screen(s), 'testID', 'course-next'));
    invoke(one(screen(s), 'accessibilityLabel', '코스 이름'), 'onChangeText', '새 코스');
    invoke(one(screen(s), 'label', '코스 저장하기')); await tick();
    const root = screen(s);
    expect(copy(one(root, 'accessibilityLabel', '일정 날짜 고르기'))).toContain('10월 4일');
    expect(copy(one(root, 'accessibilityLabel', '시작 시간 고르기'))).toContain('시간 미정');
    invoke(one(root, 'label', '일정에 담기')); await tick();
    expect(JSON.parse(s.mutate.mock.calls.at(-1)![0].body!)).toMatchObject({ plannedForDate: TODAY, startTime: null });
    const added = s.store.schedules.at(-1)!;
    s.controller.editSchedule(added.scheduleId); let edit = screen(s);
    setTime(s, '12:30'); setTime(s, null);
    invoke(one(screen(s), 'label', '변경 저장')); await tick();
    expect(s.store.schedules.at(-1)!.startTime).toBeNull();
    expect(elements(screen(s), (el) => el.type === StopsCover)[0]!.props.chips).toContain('시간 미정');
    expect(Keyboard.dismiss).toHaveBeenCalled();
  });

  it('preserves typed values in unknown outcome and permits only an explicit unchanged request retry', async () => {
    const s = nativeCourseFixture(); await tick(); await s.controller.loadCourse(COURSE_ID); s.controller.editCourse(COURSE_ID);
    invoke(one(screen(s), 'accessibilityLabel', '코스 이름'), 'onChangeText', '  입력 보존  ');
    s.store.nextMutation.push({ kind: 'transport', reason: 'network', outcomeUnknown: true });
    invoke(one(screen(s), 'label', '코스 저장하기')); await tick();
    let root = screen(s);
    expect(one(root, 'accessibilityLabel', '코스 이름').props).toMatchObject({ value: '  입력 보존  ', editable: false });
    expect(elements(root, el => el.props.label === '코스 저장하기')).toHaveLength(0);
    const snapshot = s.mutate.mock.calls[0]![0];
    invoke(one(root, 'label', '돌아가기')); await tick();
    root = screen(s); invoke(one(root, 'label', '작성 이어가기'));
    expect(one(screen(s), 'accessibilityLabel', '코스 이름').props.value).toBe('  입력 보존  ');
    invoke(one(screen(s), 'label', '같은 요청으로 다시 시도')); await tick();
    expect(s.mutate).toHaveBeenCalledTimes(2);
    expect(s.mutate.mock.calls[1]![0]).toBe(snapshot);
    expect(s.key).toHaveBeenCalledOnce();
  });

  it('shows current conflict values separately while preserving the editable raw draft', async () => {
    const s = nativeCourseFixture(); await tick(); await s.controller.loadCourse(COURSE_ID); s.controller.editCourse(COURSE_ID);
    invoke(one(screen(s), 'accessibilityLabel', '코스 이름'), 'onChangeText', '  내가 작성한 이름  ');
    s.store.course = courseDetail({ name: '다른 기기에서 저장한 이름', revision: 2 });
    s.store.nextMutation.push(featureProblem('COURSE_REVISION_CONFLICT'));
    invoke(one(screen(s), 'label', '코스 저장하기')); await tick();
    const root = screen(s);
    expect(one(root, 'accessibilityLabel', '코스 이름').props).toMatchObject({ value: '  내가 작성한 이름  ', editable: true });
    expect(copy(root)).toContain('현재 저장된 코스');
    expect(copy(root)).toContain('다른 기기에서 저장한 이름');
    invoke(one(root, 'label', '확인하고 다시 저장')); await tick();
    expect(s.mutate.mock.calls[1]![0].headers['X-PinPop-Expected-Revision']).toBe('2');
    expect(s.key).toHaveBeenCalledTimes(2);
  });

  it('disables M2 conflict reconfirmation until its latest GET succeeds while preserving editable raw fields', async () => {
    const s = nativeCourseFixture(); await tick(); await s.controller.loadCourse(COURSE_ID); s.controller.editCourse(COURSE_ID); await tick();
    s.controller.setCourseName('  보존한 이름  '); s.store.course = courseDetail({ revision: 2, name: '서버 현재 이름' });
    s.store.nextRead.set('course', { kind: 'transport', reason: 'contract', outcomeUnknown: false });
    s.store.nextMutation.push(featureProblem('COURSE_REVISION_CONFLICT')); await s.controller.saveCourse();
    expect(one(screen(s), 'label', '확인하고 다시 저장').props.disabled).toBe(true);
    invoke(one(screen(s), 'accessibilityLabel', '코스 이름'), 'onChangeText', '  보존한 재편집  ');
    expect(one(screen(s), 'label', '확인하고 다시 저장').props.disabled).toBe(true);
    expect(s.controller.getSnapshot().courseDraft?.expectedRevision).toBe(1);
    expect(s.mutate).toHaveBeenCalledOnce(); expect(s.key).toHaveBeenCalledOnce();
    s.controller.openLibraryPicker(); await tick();
    expect(s.controller.getSnapshot().picker.open).toBe(true); s.controller.closeLibraryPicker();
    s.store.nextRead.delete('course'); await s.controller.loadCourse(COURSE_ID);
    expect(copy(screen(s))).toContain('서버 현재 이름');
    expect(one(screen(s), 'label', '확인하고 다시 저장').props.disabled).toBe(false);
    invoke(one(screen(s), 'label', '확인하고 다시 저장')); await tick();
    expect(s.mutate.mock.calls[1]![0].headers['X-PinPop-Expected-Revision']).toBe('2');
    expect(JSON.parse(s.mutate.mock.calls[1]![0].body!).name).toBe('보존한 재편집');
  });

  it('keeps M2 changes on Back to M1, then asks before discarding and returns focus after delete cancel', async () => {
    const s = nativeCourseFixture(); await tick(); await s.controller.loadCourse(COURSE_ID); s.controller.editCourse(COURSE_ID);
    invoke(one(screen(s), 'accessibilityLabel', '코스 이름'), 'onChangeText', '작성 중');
    screen(s); expect(native.back!()).toBe(true); await tick(); screen(s);
    expect(Alert.alert).not.toHaveBeenCalled();
    expect(s.controller.getSnapshot().courseDraft!.name).toBe('작성 중');
    expect(native.back!()).toBe(true);
    expect(Alert.alert).toHaveBeenCalledWith('작성 내용을 버릴까요?', expect.any(String), expect.any(Array));
    expect(s.controller.getSnapshot().courseDraft!.name).toBe('작성 중');
    const buttons = native.alerts.mock.calls.at(-1)![2] as Array<{ text: string; onPress?: () => void }>;
    buttons.find((b) => b.text === '버리고 돌아가기')!.onPress!(); await tick();
    let root = screen(s);
    invoke(one(root, 'label', '코스 삭제')); await tick(); root = screen(s);
    expect(copy(root)).toContain('연결 일정 2개도 함께 삭제돼요.');
    const previousFocus = native.focus.mock.calls.length;
    invoke(one(root, 'label', '취소'));
    invoke(one(screen(s), 'motion', 'dialog'), 'onDismiss');
    expect(native.focus.mock.calls.length).toBeGreaterThan(previousFocus);
    expect(s.mutate).not.toHaveBeenCalled();
    s.store.schedules = [];
    invoke(one(screen(s), 'label', '코스 삭제')); await tick();
    expect(copy(screen(s))).toContain('연결 일정 0개도 함께 삭제돼요.');
  });

  it('deletes the selected duplicate schedule and keeps the other row and parent course', async () => {
    const s = nativeCourseFixture(); await tick(); s.controller.openSchedule(SCHEDULE_IDS[1]); await tick();
    invoke(one(screen(s), 'label', '이 일정 삭제')); await tick();
    expect(copy(screen(s))).toContain('이 일정만 삭제돼요. 코스는 보관돼요.');
    invoke(one(screen(s), 'label', '삭제 확인')); await tick();
    expect(s.store.schedules.map((row) => row.scheduleId)).toEqual([SCHEDULE_IDS[0]]);
    expect(s.store.courseAlive).toBe(true);
    expect(s.mutate.mock.calls[0]![0]).toMatchObject({ action: 'DELETE_SCHEDULE', targetId: SCHEDULE_IDS[1] });
  });

  it('shows removed placeholders but allows existing schedule date/time edits and course edits', async () => {
    const s = nativeCourseFixture(); s.store.course = courseDetail({ canSchedule: false, stops: [
      { ordinal: 0, cardId: CARD_IDS[0], availability: 'REMOVED', place: null }, courseDetail().stops[1]!,
    ] }); await tick(); s.controller.openSchedule(SCHEDULE_IDS[0]); await tick();
    let root = screen(s);
    const stops = elements(root, (el) => el.type === CourseStopList)[0]!;
    expect(stopCopy(stops)).toContain('삭제된 장소');
    invoke(one(root, 'label', '날짜·시간 편집'));
    root = screen(s);
    expect(one(root, 'label', '변경 저장').props.disabled).toBe(false);
    setDate(s, '2026-10-05');
    invoke(one(screen(s), 'label', '변경 저장')); await tick();
    invoke(one(screen(s), 'accessibilityLabel', '코스 이름·순서 편집')); await tick();
    expect(s.controller.getSnapshot().courseDraft!.cardIds).toEqual(CARD_IDS);
  });

  it('distinguishes auth/loading/error/empty and retains saved success while only GET is retried', async () => {
    const s = nativeCourseFixture();
    expect(copy(screen(s))).not.toContain('이 날짜에 등록된 일정이 없어요.');
    expect(elements(screen(s), (el) => el.type === CourseLoading && el.props.kind === 'schedule')).toHaveLength(1);
    let root = screen(s, { authMode: 'login', available: false });
    invoke(one(root, 'label', '로그인 확인')); expect(onOpenAuth).toHaveBeenCalledOnce();
    expect(copy(screen(s, { authMode: 'loading', available: false }))).toContain('로그인 상태를 확인하고 있어요.');
    await tick(); s.store.schedules = []; await s.controller.refreshHome();
    expect(copy(screen(s))).toContain('10월 4일은 아직 비어 있어요');
    expect(copy(screen(s))).not.toContain('아직 담아둔 일정이 없어요');
    expect(elements(screen(s), (el) => el.type === 'image').map((el) => el.props.accessible)).toEqual([false]);
    expect(one(screen(s), 'testID', 'create-schedule').props.disabled).toBe(false);
    expect(copy(screen(s))).not.toContain('+ 새 일정');
    invoke(one(screen(s), 'accessibilityLabel', '보관한 코스에서 고르기'));
    expect(s.controller.getSnapshot().tab).toBe('courses');
    await s.controller.loadCourse(COURSE_ID); s.controller.editCourse(COURSE_ID); s.controller.setCourseName('완료');
    s.store.nextRead.set('course', { kind: 'transport', reason: 'contract', outcomeUnknown: false });
    invoke(one(screen(s), 'label', '코스 저장하기')); await tick(); root = screen(s);
    expect(copy(root)).toContain('코스 변경을 저장했어요. 최신 정보만 다시 불러와주세요.');
    invoke(one(root, 'label', '조회 다시 시도')); await tick();
    expect(s.mutate).toHaveBeenCalledOnce();
  });

  it('uses supplied icon geometries, current thumbnails and the existing placeholder after image failure', () => {
    for (const [name, size] of [['search',20],['chevron',20],['check',18],['reorder',20],['edit',24],['homeCalendar',32]] as const) {
      const icon = CourseIcon({ name });
      expect(icon.props.style).toEqual({ width: size, height: size });
      expect(icon.props.contentFit).toBe('contain');
      const filename = { search: 'figma-search.svg', chevron: 'figma-right.svg', check: 'figma-check.svg', reorder: 'figma-drag.svg', edit: 'edit.png', homeCalendar: 'figma-home-calendar.svg' }[name];
      const asset = readFileSync(new URL('./assets/' + filename, import.meta.url));
      expect(asset.length).toBeGreaterThan(200);
      if (name !== 'edit') expect(asset.toString()).toContain('<svg');

    }
    hooks.begin(); let image = CourseThumbnail({ url: 'https://img.example.test/current.jpg' });
    let node = elements(image, (el) => el.type === 'image')[0]!;
    expect(node.props.source).toEqual({ uri: 'https://img.example.test/current.jpg' });
    invoke(node, 'onError');
    hooks.begin(); image = CourseThumbnail({ url: 'https://img.example.test/current.jpg' });
    node = elements(image, (el) => el.type === 'image')[0]!;
    expect(node.props.source).toContain('pinpop-saved-place-acorn-round-badge.png');
    expect(node.props.resizeMode).toBe('contain');
    hooks.begin(); image = CourseThumbnail({ url: 'https://img.example.test/current.jpg', removed: true });
    expect(elements(image, (el) => el.type === 'image')).toHaveLength(0);
    expect(copy(image)).toBe('—');
  });
});


describe('Native picker owner boundary', () => {
  it('clears old owner picker and detail on replacement', async () => {
    const f = nativeCourseFixture(); await tick(); f.controller.createCourse(); await tick(); f.controller.openLibraryPicker(); f.controller.openPlaceDetail(CARD_IDS[0]);
    expect(f.controller.getSnapshot().placeDetail?.cardId).toBe(CARD_IDS[0]);
    f.store.owner = 2; f.controller.setContext(2, true, true);
    expect(f.controller.getSnapshot()).toMatchObject({ picker: { open: false }, placeDetail: null, courseDraft: null }); f.controller.dispose();
  });
});

describe('Native current target actions and representative photo', () => {
  it.each(['course', 'schedule', 'registration'] as const)('disables %s reconfirmation after write 404 when the exact target GET fails', async target => {
    const f = nativeCourseFixture(); await tick(); await f.controller.loadCourse(COURSE_ID);
    if (target === 'course') { f.controller.editCourse(COURSE_ID); f.controller.setCourseName('내 이름'); }
    else { if (target === 'schedule') f.controller.editSchedule(SCHEDULE_IDS[0]); else f.controller.registerCourse(COURSE_ID); f.controller.setScheduleDate('2026-10-05'); }
    await tick();
    f.store.nextRead.set(target === 'schedule' ? 'schedule' : 'course', featureProblem('COURSE_INTERNAL_ERROR'));
    f.store.nextMutation.push(featureProblem('COURSE_NOT_FOUND'));
    invoke(one(screen(f), 'label', target === 'course' ? '코스 저장하기' : target === 'schedule' ? '변경 저장' : '일정에 담기')); await tick();
    if (target === 'course') invoke(one(screen(f), 'accessibilityLabel', '코스 이름'), 'onChangeText', '  고친 원문  '); else setDate(f, '2026-10-06');
    expect(one(screen(f), 'label', '확인하고 다시 저장').props.disabled).toBe(true);
    expect(target === 'course' ? f.controller.getSnapshot().courseDraft?.name : f.controller.getSnapshot().scheduleDraft?.plannedForDate).toBe(target === 'course' ? '  고친 원문  ' : '2026-10-06');
    expect(f.mutate).toHaveBeenCalledOnce(); f.controller.dispose();
  });

  it('shows saved-plus-query-retry without stale edit or delete controls after schedule PUT', async () => {
    const f = nativeCourseFixture(); await tick(); f.controller.editSchedule(SCHEDULE_IDS[0]); await tick(); f.controller.setScheduleDate('2026-10-05');
    for (const channel of ['schedule', 'schedules', 'calendar'] as const) f.store.nextRead.set(channel, featureProblem('COURSE_INTERNAL_ERROR'));
    invoke(one(screen(f), 'label', '변경 저장')); await tick(); const root = screen(f);
    expect(copy(root)).toContain('일정 변경을 저장했어요. 최신 정보만 다시 불러와주세요.');
    expect(elements(root, el => ['날짜·시간 편집', '이 일정 삭제'].includes(String(el.props.label)))).toHaveLength(0);
    invoke(one(root, 'label', '조회 다시 시도')); await tick(); expect(f.mutate).toHaveBeenCalledOnce(); f.controller.dispose();
  });

  it.each(['date', 'schedule'] as const)('renders the appropriate course information in the %s summary', async view => {
    const f = nativeCourseFixture();
    f.store.course = courseDetail({ stops: courseDetail().stops.map(stop => stop.availability === 'ACTIVE' && stop.ordinal === 1
      ? { ...stop, place: { ...stop.place, thumbnail: { kind: 'SOURCE_PREVIEW', url: 'https://img.example.test/second.jpg' } } } : stop) });
    await tick(); await f.controller.loadCourse(COURSE_ID);
    if (view === 'date') f.controller.registerCourse(COURSE_ID); else f.controller.openSchedule(SCHEDULE_IDS[0]);
    await tick(); const tree = screen(f), thumbnail = elements(tree, el => el.props.size === 64 && 'stops' in el.props);
    if (view === 'date') {
      expect(thumbnail).toHaveLength(1); expect(courseCoverUrl(thumbnail[0]!.props.stops as readonly ClientCourseStop[])).toBe('https://img.example.test/second.jpg');
      expect(copy(tree)).toContain(f.store.course.name);
    } else {
      expect(thumbnail).toHaveLength(0);
      expect(copy(tree).replace(/\s/g, '')).toContain('방문할곳' + f.store.course.stops.length + '곳');
    }
    f.controller.dispose();
  });
});


describe('Native confirmed course save without current projection', () => {
  it('keeps course PUT success and query retry without stale edit, register or delete controls', async () => {
    const f = nativeCourseFixture(); await tick(); await f.controller.loadCourse(COURSE_ID); f.controller.editCourse(COURSE_ID); await tick(); f.controller.setCourseName('새 이름');
    for (const channel of ['course', 'courses', 'schedules'] as const) f.store.nextRead.set(channel, featureProblem('COURSE_INTERNAL_ERROR'));
    invoke(one(screen(f), 'label', '코스 저장하기')); await tick(); const root = screen(f);
    expect(copy(root)).toContain('코스 변경을 저장했어요. 최신 정보만 다시 불러와주세요.');
    expect(elements(root, el => ['코스 이름·순서 수정', '이 코스로 일정 만들기', '코스 삭제'].includes(String(el.props.label)))).toHaveLength(0);
    invoke(one(root, 'label', '조회 다시 시도')); await tick(); expect(f.mutate).toHaveBeenCalledOnce(); f.controller.dispose();
  });
});

function nativePages(subject: ReturnType<typeof nativeCourseFixture>) {
  const flow: NativeCourseFlow = { controller: subject.controller, state: subject.controller.getSnapshot(), authMode: 'authenticated', available: true };
  const projection = NativeCoursePages({ flow, PageStack: 'native-stack' as never, onOpenAuth });
  const pages = projection.props.pages as import('../../components/layout/page-navigation').PageStackProps['pages'];
  let policy!: import('../../components/layout/page-navigation').PageBackPolicy;
  const navigation = { requestBack: vi.fn(), setPolicy: (value: typeof policy) => { policy = value; return () => undefined; } };
  hooks.begin();
  const element = pages.at(-1)!.render(navigation) as React.ReactElement<React.ComponentProps<typeof CourseScheduleScreen>>;
  const tree = CourseScheduleScreen(element.props); hooks.flush();
  return { ids: pages.map(page => page.id), tree, policy, navigation };
}
it('native edit-direct order returns through semantic places and cancel keeps the exact draft', async () => {
  const s = nativeCourseFixture(); await tick(); await s.controller.loadCourse(COURSE_ID); s.controller.editCourse(COURSE_ID);
  s.controller.setCourseName('입력 보존');
  let result = nativePages(s);
  expect(result.ids).toEqual(['home', 'course', 'places', 'order']);
  expect(native.back).toBeUndefined();
  result.policy.onBack();
  result = nativePages(s);
  expect(result.ids).toEqual(['home', 'course', 'places']);
  const draft = s.controller.getSnapshot().courseDraft;
  expect(result.policy.guarded).toBe(true);
  const accept = vi.fn(), cancel = vi.fn();
  result.policy.confirmBack!(accept, cancel);
  native.alerts.mock.calls.at(-1)![2][0].onPress();
  expect(cancel).toHaveBeenCalledOnce(); expect(s.controller.getSnapshot().courseDraft).toBe(draft);
  result.policy.confirmBack!(accept, cancel);
  native.alerts.mock.calls.at(-1)![2][1].onPress();
  expect(s.controller.getSnapshot().view.kind).toBe('places');
  accept.mock.calls[0]![0]();
  expect(nativePages(s).ids).toEqual(['home', 'course']);
  expect(s.mutate).not.toHaveBeenCalled(); s.controller.dispose();
});
it('native unknown request Back confirms before leaving and preserves the original request for retry', async () => {
  const s = nativeCourseFixture(); await tick(); await s.controller.loadCourse(COURSE_ID); s.controller.editCourse(COURSE_ID);
  s.controller.setCourseName('  원 요청  ');
  s.store.nextMutation.push({ kind: 'transport', reason: 'network', outcomeUnknown: true });
  await s.controller.saveCourse();
  const original = s.mutate.mock.calls[0]![0], draft = s.controller.getSnapshot().courseDraft;
  const result = nativePages(s);
  expect(result.ids).toEqual(['home', 'order']); expect(result.policy.guarded).toBe(true);
  const accept = vi.fn(), cancel = vi.fn(); result.policy.confirmBack!(accept, cancel);
  native.alerts.mock.calls.at(-1)![2][0].onPress();
  expect(s.controller.getSnapshot().courseDraft).toBe(draft);
  result.policy.confirmBack!(accept, cancel); native.alerts.mock.calls.at(-1)![2][1].onPress();
  expect(s.controller.getSnapshot().view.kind).toBe('order'); accept.mock.calls[0]![0]();
  expect(nativePages(s).ids).toEqual(['home']);
  invoke(one(nativePages(s).tree, 'label', '작성 이어가기'));
  invoke(one(nativePages(s).tree, 'label', '같은 요청으로 다시 시도')); await tick();
  expect(s.mutate.mock.calls[1]![0]).toBe(original); expect(s.key).toHaveBeenCalledOnce(); s.controller.dispose();
});
it('native schedule date uses its original schedule parent without changing the draft on cancel', async () => {
  const s = nativeCourseFixture(); await tick(); await s.controller.loadSchedule(SCHEDULE_IDS[0]); s.controller.editSchedule(SCHEDULE_IDS[0]);
  const result = nativePages(s); expect(result.ids).toEqual(['home', 'schedule', 'date']);
  const before = s.controller.getSnapshot().scheduleDraft; const accept = vi.fn(), cancel = vi.fn();
  result.policy.confirmBack!(accept, cancel); native.alerts.mock.calls.at(-1)![2][0].onPress();
  expect(s.controller.getSnapshot().scheduleDraft).toBe(before); expect(s.mutate).not.toHaveBeenCalled(); s.controller.dispose();
});

describe('Native list preview projection', () => {
  const preview = (cardId: string, ordinal: number) => ({ ordinal, cardId, thumbnail: null });
  it('shows per-stop arrival times and the course mosaic only from an echoed list projection', async () => {
    const f = nativeCourseFixture(); await tick();
    const base = f.controller.getSnapshot();
    const [lead, other] = base.schedules;
    f.store.nextRead.set('schedules', { kind: 'success', value: { schemaVersion: 'pinpop-saved-place-schedules.v1', plannedForDate: TODAY, timeZone: 'Asia/Seoul',
      items: [{ ...lead!, kind: 'DAY_ITINERARY', timetable: { version: 1, stops: lead!.course.stops.map((stop, index) => ({ cardId: stop.cardId, arrivalTime: index === 0 ? '10:00' : '11:30', stayMinutes: 60, travelMinutesToNext: index === 0 ? 30 : 0 })) } },
        { ...other!, kind: 'REUSABLE', timetable: null }], page: { limit: 20, nextCursor: null } } } as never);
    const row = base.courses[0]!;
    f.store.nextRead.set('courses', { kind: 'success', value: { schemaVersion: 'pinpop-saved-place-courses.v1',
      items: [{ ...row, previewStops: CARD_IDS.map(preview) }], page: { limit: 20, nextCursor: null } } } as never);
    await f.controller.refreshHome(); await tick();
    const cards = elements(screen(f), el => el.type === CourseScheduleCard);
    const times = cards[0]!.props.arrivalTimes as ReadonlyMap<string, string>;
    expect([...times.values()]).toEqual(['10:00', '11:30']);
    expect(cards[1]!.props.arrivalTimes).toBeUndefined();
    const hero = CourseScheduleCard(cards[0]!.props as Parameters<typeof CourseScheduleCard>[0]);
    expect(stopCopy(elements(hero, el => el.type === CourseStopList)[0]!)).toContain('10:00');
    f.controller.setTab('courses'); await tick();
    const mosaic = elements(screen(f), el => el.type === CourseMosaic);
    expect(mosaic).toHaveLength(1);
    expect((mosaic[0]!.props.stops as readonly { cardId: string }[]).map(stop => stop.cardId)).toEqual([...CARD_IDS]);
    // Preview cards join the existing SUMMARY photo lookup.
    expect(elements(screen(f), el => Array.isArray(el.props.cardIds))[0]!.props.cardIds).toEqual([...CARD_IDS]);
    f.store.nextRead.delete('courses'); f.store.nextRead.delete('schedules');
    await f.controller.refreshHome(); await tick();
    expect(f.controller.getSnapshot().coursePreviews).toEqual({});
    expect(f.controller.getSnapshot().dayTimetables).toEqual({});
    expect(elements(screen(f), el => el.type === CourseMosaic)).toHaveLength(0);
    f.controller.dispose();
  });
  it('drops a stale projection and lets a newer cached course detail drive the mosaic', () => {
    const detail = courseDetail({ revision: 3 });
    expect(coursePreviewStops({ revision: 2 }, undefined, detail)).toBeNull();
    expect(coursePreviewStops({ revision: 2 }, { revision: 1, stops: [preview(CARD_IDS[0], 0)] }, undefined)).toBeNull();
    expect(coursePreviewStops({ revision: 2 }, { revision: 2, stops: [preview(CARD_IDS[1], 1)] }, courseDetail({ revision: 1 }))?.map(stop => stop.cardId)).toEqual([CARD_IDS[1]]);
    expect(coursePreviewStops({ revision: 3 }, { revision: 2, stops: [] }, detail)?.map(stop => stop.cardId)).toEqual(detail.stops.map(stop => stop.cardId).slice(0, 3));
    expect(coursePreviewStops({ revision: 3 }, { revision: 3, stops: [preview(CARD_IDS[1], 1)] }, detail)?.map(stop => stop.cardId)).toEqual([CARD_IDS[1]]);
    const schedule = { revision: 2 } as Parameters<typeof scheduleArrivalTimes>[0];
    const timetable = { version: 1 as const, stops: [{ cardId: CARD_IDS[0], arrivalTime: '09:00', stayMinutes: 30, travelMinutesToNext: 0 }] };
    expect(scheduleArrivalTimes(schedule, { revision: 1, timetable })).toBeUndefined();
    expect(scheduleArrivalTimes(schedule, { revision: 2, timetable: null })).toBeUndefined();
    expect(scheduleArrivalTimes(schedule, { revision: 2, timetable })?.get(CARD_IDS[0])).toBe('09:00');
  });
  it('lays out one, two or three mosaic tiles inside the row square', () => {
    for (const count of [1, 2, 3]) {
      const root = CourseMosaic({ stops: [...CARD_IDS, '19500000-0000-4000-8000-000000000013'].slice(0, count).map(preview), size: 72 });
      const tiles = elements(root, el => 'stop' in el.props && 'height' in el.props);
      expect(tiles).toHaveLength(count);
      expect(tiles.map(tile => [tile.props.width, tile.props.height])).toEqual(
        count === 1 ? [[72, 72]] : count === 2 ? [[35, 72], [35, 72]] : [[35, 72], [35, 35], [35, 35]]);
    }
    expect(elements(CourseMosaic({ stops: [], size: 72 }), el => el.type === CourseThumbnail)).toHaveLength(1);
  });
});

it('keeps the detail skeleton and a reserved bottom action until the day read says which kind the schedule is', async () => {
  const { NativeDayController } = await import('./day-itinerary-controller');
  const { nativeDayFixture } = await import('./day-itinerary-test-fixtures');
  const day = nativeDayFixture(NativeDayController).port;
  const f = nativeCourseFixture({ day: { ...day, enabled: () => true, read: () => new Promise(() => undefined) } }); await tick();
  f.controller.openSchedule(SCHEDULE_IDS[0]); await tick();
  const root = screen(f);
  expect(elements(root, (el) => el.type === CourseLoading && el.props.kind === 'detail')).toHaveLength(1);
  expect(one(root, 'testID', 'course-primary-action')).toBeDefined();
  expect(elements(root, (el) => el.props.label === '불러오는 중' && el.props.disabled === true)).toHaveLength(1);
  // The saved-course layout never shows first, so a day itinerary does not flash the wrong screen.
  expect(elements(root, (el) => el.props.label === '날짜·시간 편집')).toHaveLength(0);
  f.controller.dispose();
});

it('leaving the day itinerary editor stays on its schedule page instead of popping it under the flow', async () => {
  const { NativeDayController } = await import('./day-itinerary-controller');
  const { nativeDayFixture, dayDetail } = await import('./day-itinerary-test-fixtures');
  const detail = dayDetail(), day = nativeDayFixture(NativeDayController).port;
  const s = nativeCourseFixture({ day: { ...day, enabled: () => true, read: async () => ({ kind: 'success', value: detail }) } }); await tick();
  s.controller.openSchedule(detail.schedule.scheduleId); await tick(); await tick();
  expect(s.controller.getSnapshot().day.detail?.kind).toBe('DAY_ITINERARY');
  s.controller.day.editDetail();
  let result = nativePages(s);
  expect(result.ids).toEqual(['home', 'schedule']);
  // A native pop here would show the list while the flow still holds the schedule view, hiding the tab bar.
  expect(result.policy.disabled).toBe(true);
  (result.tree as React.ReactElement<{ onBack(): void }>).props.onBack();
  expect(result.navigation.requestBack).not.toHaveBeenCalled();
  expect(s.controller.getSnapshot().day.draft).toBeNull();
  expect(s.controller.getSnapshot().view.kind).toBe('schedule');
  result = nativePages(s);
  expect(result.policy.disabled).toBe(false);
  result.policy.onBack();
  expect(s.controller.getSnapshot().view.kind).toBe('home');
  expect(nativePages(s).ids).toEqual(['home']);
  s.controller.dispose();
});

describe('Native course and schedule screens in English mode', () => {
  afterEach(() => restoreKoreanMode());
  const rules: ExpandRules = {
    skip: ['CourseIcon', 'RoundIcon', 'DpIcon', 'CheckboxMark', 'CourseThumbnail', 'CourseMosaic', 'CourseStopThumbnail', 'CourseCoverThumbnail', 'CoursePlacePhoto'],
    replace: new Map<unknown, (props: never) => unknown>([
      // 사진을 찾는 hook만 다르고 그리는 글자는 `CourseCover`와 같다.
      [StopsCover, (props: Parameters<typeof StopsCover>[0]) => CourseCover({ url: null, ...props })],
      [DragHandle, (props: Parameters<typeof DragHandle>[0]) => props.children],
      // 사진 조회를 감싸는 provider다. 글자는 children이 그린다.
      [CoursePlaceImages, (props: { children?: unknown }) => props.children],
      // 공용 확인 창은 열려 있을 때 children을 그대로 그린다.
      [FeedbackModal, (props: { visible?: boolean; children?: unknown }) => (props.visible ? props.children : null)],
      [FeedbackPanel, (props: { children?: unknown }) => props.children],
    ]),
  };
  /** 화면에 표시되는 문자열. `feature-header`는 받은 `title`을 스스로 번역해 그린다. */
  const shown = (root: unknown) => shownStrings(expandWith(root, rules), { textHosts: ['text'], translatedProps: ['title'] });
  const CONTENT = ['성수 코스', '저장 장소 1', '저장 장소 2', '서울 성동구 1', '서울 성동구 2'];

  /** 같은 상태를 한국어와 영어로 그린 문자열. */
  const both = (render: () => unknown) => {
    const korean = shown(render());
    installEnglishMode([englishCopy]);
    const english = shown(render());
    restoreKoreanMode();
    return { korean, english };
  };
  /**
   * 코스 이름·장소 이름·주소·provider 카테고리를 UI 문구와 같은 값으로 채운 fixture. `브런치`는 이 사전에
   * 있는 취향 키워드 문구이고, provider가 준 카테고리 원문이기도 하다.
   */
  const lookalike = async () => {
    const s = nativeCourseFixture(); await tick();
    const base = courseDetail();
    s.store.course = { ...base, name: '설정 닫기', stops: base.stops.map((stop, index) => index === 0 && stop.availability === 'ACTIVE' ? { ...stop,
      place: { ...stop.place, displayName: '저장됨', address: { ...stop.place.address, displayLabel: '닫기' }, category: { ...stop.place.category, displayLabel: '브런치' } } } : stop) } as never;
    await s.controller.refresh(); await tick();
    return s;
  };
  const LOOKALIKES = ['설정 닫기', '저장됨', '브런치 · 닫기'];
  const expectContentKept = ({ korean, english }: ReturnType<typeof both>, content: readonly string[]) => {
    for (const value of content) {
      expect(countOf(korean, value), value).toBeGreaterThan(0);
      expect(countOf(english, value), value).toBe(countOf(korean, value));
    }
    for (const translated of ['Close 설정', 'Saved', 'Brunch · Close', 'Brunch · 닫기', '브런치 · Close']) expect(english).not.toContain(translated);
  };

  it('shows the plan home in English and keeps course and place names as written', async () => {
    const s = await lookalike();
    const home = both(() => screen(s));

    expect(untranslated(home.english, [...CONTENT, ...LOOKALIKES])).toEqual([]);
    expect(home.english).toEqual(expect.arrayContaining([
      'Plans', 'My plans', 'My courses', 'October, week 1', 'Today', 'Previous week', '2026-10-04, 2 plans', 'Sun',
      'Sunday, October 4', '2 plans · Time not set', '+ New plan', '설정 닫기, Time not set, 2 places',
      '설정 닫기 Edit course name and order', 'Time not set · 2 places', 'Cafe · 서울 성동구 2', 'View route details',
    ]));
    expectContentKept(home, LOOKALIKES);
    s.controller.dispose();
  });

  it('shows the course list, a course and its delete confirmation in English', async () => {
    const s = await lookalike();
    s.controller.setTab('courses'); await tick();
    const list = both(() => screen(s));
    expect(untranslated(list.english, [...CONTENT, ...LOOKALIKES])).toEqual([]);
    expect(list.english).toEqual(expect.arrayContaining([
      'Courses ready whenever you need them', '설정 닫기, 2 places, 2 plans linked', '2 places · Used in 2 plans', 'Create a new course',
    ]));
    expectContentKept(list, ['설정 닫기']);

    s.controller.openCourse(COURSE_ID); await tick();
    const course = both(() => screen(s));
    expect(untranslated(course.english, [...CONTENT, ...LOOKALIKES])).toEqual([]);
    expect(course.english).toEqual(expect.arrayContaining([
      'My courses', '2 places · Used in 2 plans', 'Edit course name and order', 'Delete course', 'Create a plan with this course',
      'Changes apply to every plan that uses this course.',
    ]));
    expectContentKept(course, LOOKALIKES);
    s.controller.dispose();
  });

  it('shows course editing, the saved-place picker and the order list in English', async () => {
    const s = nativeCourseFixture(); await tick(); s.controller.createCourse(); await tick(); s.controller.openLibraryPicker();
    const sheet = both(() => picker(s));
    expect(untranslated(sheet.english, CONTENT)).toEqual([]);
    expect(sheet.english).toEqual(expect.arrayContaining([
      'Choose from Saved', 'Close Choose from Saved', 'Search saved places by name', 'Search by place name', 'Cafe', 'Food',
      '0 / 10 places selected · Tap a photo or name for details', '저장 장소 1 View details', '저장 장소 1 Select', 'Done: 0 places selected',
    ]));
    for (const content of ['저장 장소 1', '서울 성동구 1']) expect(countOf(sheet.english, content)).toBe(countOf(sheet.korean, content));

    invoke(one(picker(s), 'testID', 'place-choice-' + CARD_IDS[0])); invoke(one(picker(s), 'testID', 'place-choice-' + CARD_IDS[1]));
    s.controller.closeLibraryPicker(); hooks.reset();
    invoke(one(screen(s), 'testID', 'course-next')); invoke(one(screen(s), 'accessibilityLabel', '코스 이름'), 'onChangeText', '저장됨');
    const edit = both(() => [screen(s), ordered(s)]);
    expect(untranslated(edit.english, [...CONTENT, '저장됨'])).toEqual([]);
    expect(edit.english).toEqual(expect.arrayContaining([
      'Review course', 'Set the course name and order', 'Course name', 'Your own course name', '1–80 characters', 'Save course',
      'Visit order · 2 / 10 places', '저장 장소 1 Remove from course', '저장 장소 1 Visit order', 'Move later', 'Move earlier', 'Add a place from Saved',
    ]));
    s.controller.dispose();
  });

  it('shows a saved plan and the date step in English', async () => {
    const s = await lookalike();
    s.store.schedules = s.store.schedules.map((row, index) => index === 0 ? { ...row, startTime: '14:30' } : row);
    await s.controller.refresh(); await tick();
    s.controller.openSchedule(SCHEDULE_IDS[0]); await tick();
    const detail = both(() => screen(s));
    expect(untranslated(detail.english, [...CONTENT, ...LOOKALIKES])).toEqual([]);
    expect(detail.english).toEqual(expect.arrayContaining([
      'My plans', 'Sunday, October 4', 'Starts 14:30', '2 places', '2 places to visit', 'A saved course has no timetable',
      'Delete this plan', 'Edit date and time',
    ]));
    expectContentKept(detail, LOOKALIKES);

    s.controller.editSchedule(SCHEDULE_IDS[0]); await tick();
    const date = both(() => screen(s));
    expect(untranslated(date.english, [...CONTENT, ...LOOKALIKES])).toEqual([]);
    expect(date.english).toEqual(expect.arrayContaining([
      'Edit plan', 'Change the date and time', 'Choose the plan date', 'Date', 'Sunday, October 4', 'Start time · optional', 'Save changes',
    ]));
    expect(countOf(date.english, '저장됨 → 저장 장소 2')).toBe(1);

    s.controller.dispose();
  });

  /** 코스를 만들고 날짜를 정해 일정에 담는다. 화면에서 누르는 값은 testID로 찾아 언어와 무관하다. */
  const createCourseAndPlan = async () => {
    const s = nativeCourseFixture(); await tick(); s.controller.createCourse(); await tick();
    s.controller.togglePlace(CARD_IDS[0]);
    invoke(one(screen(s), 'testID', 'course-next'));
    // 코스 이름은 사용자가 입력한 값이다. 공통 사전에 있는 문구와 같아도 그대로 요청에 담긴다.
    invoke(one(screen(s), 'accessibilityLabel', translateText('코스 이름')), 'onChangeText', '저장됨');
    invoke(one(screen(s), 'label', '코스 저장하기')); await tick();
    // 날짜와 시간 시트를 여는 버튼은 표시 언어의 label로 찾는다.
    invoke(one(screen(s), 'accessibilityLabel', translateText('일정 날짜 고르기')));
    invoke(elements(screen(s), (el) => el.type === DatePickerSheet)[0]!, 'onApply', '2026-10-20');
    invoke(one(screen(s), 'accessibilityLabel', translateText('시작 시간 고르기')));
    invoke(elements(screen(s), (el) => el.type === TimePickerSheet)[0]!, 'onApply', '14:35');
    invoke(one(screen(s), 'label', '일정에 담기')); await tick();
    const requests = s.mutate.mock.calls.map(([snapshot]) => snapshot);
    const announcements = native.announcements.mock.calls.map(([message]) => message);
    s.controller.dispose();
    return { requests, announcements };
  };

  it('sends the same course and plan requests in Korean and English', async () => {
    const korean = await createCourseAndPlan();
    hooks.reset(); native.announcements.mockClear();
    installEnglishMode([englishCopy]);
    const english = await createCourseAndPlan();

    expect(korean.requests.map((request) => request.action)).toEqual(['CREATE_COURSE', 'CREATE_SCHEDULE']);
    expect(JSON.stringify(english.requests)).toBe(JSON.stringify(korean.requests));
    expect(JSON.stringify(english.requests)).toContain('저장됨');
    // 같은 동작의 VoiceOver 안내는 표시 언어를 따른다.
    expect(korean.announcements).toContain('코스를 저장했어요.');
    expect(english.announcements).toContain('Course saved.');
    expect(untranslated(english.announcements, [])).toEqual([]);
  });

  it('asks before discarding a draft in English', async () => {
    const s = nativeCourseFixture(); await tick(); s.controller.createCourse(); await tick(); s.controller.togglePlace(CARD_IDS[0]);
    installEnglishMode([englishCopy]);
    // 뒤로 버튼은 header의 `leading`으로 넘긴다.
    const back = elements(screen(s), (el) => el.type === 'feature-header')[0]!.props.leading as Element;
    expect(back.props.accessibilityLabel).toBe('Back');
    invoke(back);

    expect(Alert.alert).toHaveBeenCalledWith('Discard what you wrote?', 'Unsaved changes will be lost.', [
      expect.objectContaining({ text: 'Keep writing' }), expect.objectContaining({ text: 'Discard and go back' }),
    ]);
    s.controller.dispose();
  });
});
