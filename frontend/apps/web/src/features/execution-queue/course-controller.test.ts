import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  SAVED_PLACE_LIBRARY_PROBLEM_TYPE,
  SAVED_PLACE_LIBRARY_PROBLEM_TITLE,
} from '@pinpop/shared/saved-place-library-ux';
vi.mock('../auth', async () => import('../auth/course-schedule-request/contract'));
import type { WebCourseMutationResult } from '../auth';
import { webCourseToday, webCourseWeekStart } from './course-controller';
import {
  CARD_IDS,
  COURSE_ID,
  SCHEDULE_IDS,
  TODAY,
  courseDetail,
  featureProblem,
  webCourseFixture,
  scheduleDetail,
  tick,
} from './course-test-fixtures';

afterEach(() => vi.useRealTimers());
const failures: ReadonlyArray<readonly [string, WebCourseMutationResult]> = [
  ['network', { kind: 'transport', reason: 'network', outcomeUnknown: true }],
  ['timeout', { kind: 'transport', reason: 'timeout', outcomeUnknown: true }],
  ['503', featureProblem('COURSE_TEMPORARILY_UNAVAILABLE')],
  ['500', featureProblem('COURSE_INTERNAL_ERROR')],
  ['validation', featureProblem('COURSE_REQUEST_INVALID')],
  ['409', featureProblem('COURSE_REVISION_CONFLICT')],
];
async function editCourseFixture() {
  const f = webCourseFixture();
  await tick();
  await f.controller.loadCourse(COURSE_ID);
  f.controller.editCourse(COURSE_ID);
  f.controller.setCourseName('  내가 작성한 이름  ');
  f.controller.movePlace(CARD_IDS[1], 0);
  await tick();
  return f;
}
async function createCourseFixture() {
  const f = webCourseFixture();
  await tick();
  f.controller.createCourse();
  await tick();
  CARD_IDS.forEach((id) => f.controller.togglePlace(id));
  f.controller.showOrder();
  f.controller.setCourseName('  신규 코스 원문  ');
  f.controller.movePlace(CARD_IDS[1], 0);
  return f;
}

describe('Web course owner memory and read policy', () => {
  it.each(['date', 'tab', 'detail', 'roundtrip-date', 'roundtrip-tab', 'fresh-draft'] as const)(
    'abandons a slow schedule-row edit after %s navigation',
    async (navigation) => {
      const f = webCourseFixture();
      await tick();
      const original = f.read.getMockImplementation()!;
      let release!: (value: Awaited<ReturnType<typeof f.read>>) => void;
      f.read.mockImplementation((request, signal) =>
        request.kind === 'schedule' && request.scheduleId === SCHEDULE_IDS[0]
          ? new Promise((resolve) => {
              release = resolve;
            })
          : original(request, signal),
      );
      const editing = f.controller.editCourseFromSchedule(SCHEDULE_IDS[0]);
      if (navigation === 'date' || navigation === 'roundtrip-date') {
        f.controller.selectDate('2026-10-05');
        if (navigation === 'roundtrip-date') f.controller.selectDate(TODAY);
      } else if (navigation === 'tab' || navigation === 'roundtrip-tab') {
        f.controller.setTab('courses');
        if (navigation === 'roundtrip-tab') f.controller.setTab('calendar');
      } else if (navigation === 'detail') f.controller.openCourse(COURSE_ID);
      else f.controller.createCourse();
      await tick();
      const current = f.controller.getSnapshot();
      release({ kind: 'success', value: scheduleDetail() });
      await editing;
      expect(f.controller.getSnapshot().view).toBe(current.view);
      expect(f.controller.getSnapshot().courseDraft).toBe(current.courseDraft);
      expect(f.controller.getSnapshot()).toMatchObject({
        selectedDate: current.selectedDate,
        tab: current.tab,
      });
      expect(f.key).not.toHaveBeenCalled();
      expect(f.mutate).not.toHaveBeenCalled();
      f.controller.dispose();
    },
  );
  it.each(['course', 'schedule', 'registration'] as const)(
    'retains a definite %s conflict when hiding cancels its latest GET',
    async (target) => {
      const f = webCourseFixture();
      await tick();
      await f.controller.loadCourse(COURSE_ID);
      await f.controller.loadSchedule(SCHEDULE_IDS[0]);
      if (target === 'course') {
        f.controller.editCourse(COURSE_ID);
        f.controller.setCourseName('  충돌 전 내 이름  ');
        f.controller.movePlace(CARD_IDS[1], 0);
      } else {
        if (target === 'schedule') f.controller.editSchedule(SCHEDULE_IDS[0]);
        else f.controller.registerCourse(COURSE_ID);
        f.controller.setScheduleDate('2026-10-05');
        f.controller.setScheduleTime(null);
      }
      await tick();
      const rawCourse = f.controller.getSnapshot().courseDraft,
        rawSchedule = f.controller.getSnapshot().scheduleDraft;
      f.store.course = courseDetail({ revision: 2, name: '다른 기기 이름' });
      f.store.schedules[0] = scheduleDetail(SCHEDULE_IDS[0], { revision: 2 });
      const channel = target === 'schedule' ? 'schedule' : 'course';
      const original = f.read.getMockImplementation()!;
      let release!: (value: Awaited<ReturnType<typeof f.read>>) => void;
      let held = false;
      f.read.mockImplementation((request, signal) => {
        if (request.kind === channel && !held) {
          held = true;
          return new Promise((resolve) => {
            release = resolve;
          });
        }
        return original(request, signal);
      });
      f.store.nextMutation.push(featureProblem('COURSE_REVISION_CONFLICT'));
      const saving = target === 'course' ? f.controller.saveCourse() : f.controller.saveSchedule();
      await tick();
      expect(f.controller.getSnapshot().operation).toMatchObject({
        phase: 'definite',
        conflict: true,
        snapshot: null,
      });
      f.controller.setContext(1, true, false);
      expect(f.controller.getSnapshot().operation).toMatchObject({
        phase: 'definite',
        conflict: true,
        snapshot: null,
      });
      expect(f.controller.getSnapshot().courseDraft).toBe(rawCourse);
      expect(f.controller.getSnapshot().scheduleDraft).toBe(rawSchedule);
      f.controller.setContext(1, true, true);
      await tick();
      release({
        kind: 'success',
        value: channel === 'course' ? f.store.course : f.store.schedules[0]!,
      });
      await saving;
      expect(f.controller.getSnapshot().operation.conflict).toBe(true);
      expect(f.mutate).toHaveBeenCalledOnce();
      if (target === 'course') await f.controller.saveCourse();
      else await f.controller.saveSchedule();
      const second = f.mutate.mock.calls[1]![0];
      expect(
        target === 'registration'
          ? JSON.parse(second.body!).expectedCourseRevision
          : Number(second.headers['X-PinPop-Expected-Revision']),
      ).toBe(2);
      expect(second.headers['Idempotency-Key']).not.toBe(
        f.mutate.mock.calls[0]![0].headers['Idempotency-Key'],
      );
      expect(f.controller.getSnapshot().operation.phase).toBe('saved');
      f.controller.dispose();
    },
  );
  it('evicts only the schedule confirmed missing and prevents stale actions', async () => {
    const f = webCourseFixture();
    await tick();
    f.controller.openSchedule(SCHEDULE_IDS[0]);
    await tick();
    f.store.schedules = f.store.schedules.filter((row) => row.scheduleId !== SCHEDULE_IDS[0]);
    f.store.nextRead.set('schedule', featureProblem('COURSE_NOT_FOUND'));
    await f.controller.loadSchedule(SCHEDULE_IDS[0]);
    expect(f.controller.getSnapshot().scheduleDetails[SCHEDULE_IDS[0]]).toBeUndefined();
    expect(f.controller.getSnapshot().scheduleDetails[SCHEDULE_IDS[1]]).toBeUndefined();
    expect(f.controller.getSnapshot().courseDetails[COURSE_ID]).toBeUndefined();
    expect(f.controller.getSnapshot().schedules.map((row) => row.scheduleId)).toEqual([
      SCHEDULE_IDS[1],
    ]);
    f.controller.editSchedule(SCHEDULE_IDS[0]);
    expect(f.controller.getSnapshot().scheduleDraft).toBeNull();
    f.store.nextRead.delete('schedule');
    await f.controller.loadSchedule(SCHEDULE_IDS[1]);
    expect(
      f.controller.getSnapshot().scheduleDetails[SCHEDULE_IDS[1]]?.course.linkedScheduleCount,
    ).toBe(1);
    expect(f.mutate).not.toHaveBeenCalled();
    f.controller.dispose();
  });
  it.each(['course', 'schedule'] as const)(
    'abandons a slow %s delete intent after Back',
    async (kind) => {
      const f = webCourseFixture();
      await tick();
      if (kind === 'course') f.controller.openCourse(COURSE_ID);
      else f.controller.openSchedule(SCHEDULE_IDS[0]);
      await tick();
      const original = f.read.getMockImplementation()!;
      let release!: (value: Awaited<ReturnType<typeof f.read>>) => void;
      f.read.mockImplementation((request, signal) =>
        request.kind === kind
          ? new Promise((resolve) => {
              release = resolve;
            })
          : original(request, signal),
      );
      const intent =
        kind === 'course'
          ? f.controller.askDeleteCourse(COURSE_ID)
          : f.controller.askDeleteSchedule(SCHEDULE_IDS[0]);
      f.controller.back();
      await tick();
      expect(f.controller.getSnapshot().view.kind).toBe('home');
      release({ kind: 'success', value: kind === 'course' ? courseDetail() : scheduleDetail() });
      await intent;
      expect(f.controller.getSnapshot().deletion).toBeNull();
      await f.controller.confirmDeletion();
      expect(f.mutate).not.toHaveBeenCalled();
      expect(f.store.courseAlive).toBe(true);
      expect(f.store.schedules).toHaveLength(2);
      f.controller.dispose();
    },
  );
  it('starts on Seoul today and Monday, moves one week and returns today', async () => {
    expect(webCourseToday(Date.parse('2026-10-03T16:30:00Z'))).toBe(TODAY);
    expect(webCourseWeekStart(TODAY)).toBe('2026-09-28');
    const f = webCourseFixture();
    await tick();
    f.controller.shiftWeek(7);
    expect(f.controller.getSnapshot().selectedDate).toBe('2026-10-11');
    f.controller.today();
    expect(f.controller.getSnapshot().selectedDate).toBe(TODAY);
    f.controller.dispose();
  });
  it('never presents the previous date page while the new date is loading or failed', async () => {
    const f = webCourseFixture();
    await tick();
    expect(f.controller.getSnapshot().schedules).toHaveLength(2);
    const original = f.read.getMockImplementation()!;
    let release!: (value: Awaited<ReturnType<typeof f.read>>) => void;
    f.read.mockImplementation((request, signal) =>
      request.kind === 'schedules' && request.plannedForDate === '2026-10-05'
        ? new Promise((resolve) => {
            release = resolve;
          })
        : original(request, signal),
    );
    f.controller.selectDate('2026-10-05');
    expect(f.controller.getSnapshot()).toMatchObject({
      selectedDate: '2026-10-05',
      schedules: [],
      scheduleCursor: null,
      reads: { schedules: 'loading' },
    });
    release(featureProblem('COURSE_INTERNAL_ERROR'));
    await tick();
    expect(f.controller.getSnapshot()).toMatchObject({
      schedules: [],
      scheduleCursor: null,
      reads: { schedules: 'error' },
    });
    f.controller.dispose();
  });
  it('drops a past date page when a fresh home entry selects today and its GET fails', async () => {
    const f = webCourseFixture();
    await tick();
    f.store.schedules = f.store.schedules.map((row) => ({ ...row, plannedForDate: '2026-10-03' }));
    f.controller.selectDate('2026-10-03');
    await tick();
    expect(f.controller.getSnapshot().schedules).toHaveLength(2);
    f.controller.setContext(1, true, false);
    f.store.nextRead.set('schedules', featureProblem('COURSE_INTERNAL_ERROR'));
    f.controller.setContext(1, true, true);
    await tick();
    expect(f.controller.getSnapshot()).toMatchObject({
      selectedDate: TODAY,
      schedules: [],
      scheduleCursor: null,
    });
    f.controller.dispose();
  });
  it('does not send a prior-query cursor after search text changes, while retaining selected IDs', async () => {
    const f = await createCourseFixture();
    f.controller.showPlaces();
    await tick();
    f.store.libraryCursor = 'old-query-page';
    await f.controller.loadLibrary();
    const selected = f.controller.getSnapshot().courseDraft!.cardIds;
    f.library.mockClear();
    f.controller.setSearch('다른 검색');
    await f.controller.loadLibrary(true);
    expect(f.library).not.toHaveBeenCalled();
    expect(f.controller.getSnapshot()).toMatchObject({
      libraryCursor: null,
      courseDraft: { cardIds: selected },
    });
    f.controller.dispose();
  });
  it('keeps pagination cleared after a changed category refresh fails', async () => {
    const f = webCourseFixture();
    await tick();
    f.controller.createCourse();
    await tick();
    f.store.libraryCursor = 'previous-category-page';
    await f.controller.loadLibrary();
    f.library.mockResolvedValueOnce({
      kind: 'problem',
      problem: {
        type: SAVED_PLACE_LIBRARY_PROBLEM_TYPE,
        title: SAVED_PLACE_LIBRARY_PROBLEM_TITLE,
        status: 500,
        code: 'SAVED_PLACE_LIBRARY_INTERNAL_ERROR',
        retryable: false,
      },
    });
    f.controller.setCategory('FOOD');
    await tick();
    f.library.mockClear();
    await f.controller.loadLibrary(true);
    expect(f.library).not.toHaveBeenCalled();
    expect(f.controller.getSnapshot().libraryCursor).toBeNull();
    f.controller.dispose();
  });
  it('does not restore a prior-query cursor from a late response after typing a new search', async () => {
    const f = webCourseFixture();
    await tick();
    f.controller.createCourse();
    await tick();
    f.store.libraryCursor = 'old-query-page';
    const response = await f.library.getMockImplementation()!(
      { q: '', category: 'ALL', limit: 20 },
      new AbortController().signal,
    );
    let release!: (value: Awaited<ReturnType<typeof f.library>>) => void;
    f.library.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          release = resolve;
        }),
    );
    const loading = f.controller.loadLibrary();
    f.controller.setSearch('바꾼 검색');
    release(response);
    await loading;
    expect(f.controller.getSnapshot().libraryCursor).toBeNull();
    f.controller.dispose();
  });
  it('retries a transient GET only once after a full second', async () => {
    vi.useFakeTimers();
    const f = webCourseFixture();
    await tick();
    f.read.mockClear();
    f.store.nextRead.set('courses', {
      kind: 'transport',
      reason: 'network',
      outcomeUnknown: false,
    });
    const refresh = f.controller.refreshHome();
    await tick();
    const calls = () => f.read.mock.calls.filter(([request]) => request.kind === 'courses').length;
    expect(calls()).toBe(1);
    await vi.advanceTimersByTimeAsync(999);
    expect(calls()).toBe(1);
    await vi.advanceTimersByTimeAsync(1);
    await refresh;
    expect(calls()).toBe(2);
    expect(f.controller.getSnapshot().reads.courses).toBe('error');
    f.controller.dispose();
  });
  it.each(['timeout', '503'] as const)(
    'bounds %s GET recovery to two attempts',
    async (failure) => {
      vi.useFakeTimers();
      const f = webCourseFixture();
      await tick();
      f.read.mockClear();
      f.store.nextRead.set(
        'calendar',
        failure === 'timeout'
          ? { kind: 'transport', reason: 'timeout', outcomeUnknown: false }
          : featureProblem('COURSE_TEMPORARILY_UNAVAILABLE'),
      );
      const refresh = f.controller.refreshHome();
      await tick();
      await vi.advanceTimersByTimeAsync(1000);
      await refresh;
      expect(f.read.mock.calls.filter(([request]) => request.kind === 'calendar')).toHaveLength(2);
      f.controller.dispose();
    },
  );
  it('does not retry a malformed response or definite error', async () => {
    const f = webCourseFixture();
    await tick();
    f.read.mockClear();
    f.store.nextRead.set('course', {
      kind: 'transport',
      reason: 'contract',
      outcomeUnknown: false,
    });
    await f.controller.loadCourse(COURSE_ID);
    expect(f.read).toHaveBeenCalledTimes(1);
    f.controller.dispose();
  });
  it('does not automatically repeat an unclassified picker transport failure', async () => {
    vi.useFakeTimers();
    const f = await createCourseFixture(),
      draft = f.controller.getSnapshot().courseDraft;
    f.library.mockClear();
    f.library.mockResolvedValue({ kind: 'transport', outcomeUnknown: false });
    const loading = f.controller.loadLibrary();
    await tick();
    await vi.advanceTimersByTimeAsync(1000);
    await loading;
    expect(f.library).toHaveBeenCalledTimes(1);
    expect(f.controller.getSnapshot()).toMatchObject({
      reads: { library: 'error' },
      courseDraft: draft,
    });
    f.controller.dispose();
  });
  it('retries an explicit picker 503 once after a full second', async () => {
    vi.useFakeTimers();
    const f = await createCourseFixture(),
      draft = f.controller.getSnapshot().courseDraft;
    f.library.mockClear();
    f.library.mockResolvedValue({
      kind: 'problem',
      problem: {
        type: SAVED_PLACE_LIBRARY_PROBLEM_TYPE,
        title: SAVED_PLACE_LIBRARY_PROBLEM_TITLE,
        status: 503,
        code: 'SAVED_PLACE_LIBRARY_TEMPORARILY_UNAVAILABLE',
        retryable: true,
      },
    });
    const loading = f.controller.loadLibrary();
    await tick();
    expect(f.library).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(999);
    expect(f.library).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(1);
    await loading;
    expect(f.library).toHaveBeenCalledTimes(2);
    expect(f.controller.getSnapshot().courseDraft).toEqual(draft);
    f.controller.dispose();
  });
  it('evicts a course detail only after its current exact GET confirms 404', async () => {
    const f = webCourseFixture();
    await tick();
    f.controller.openCourse(COURSE_ID);
    await tick();
    expect(f.controller.getSnapshot().courseDetails[COURSE_ID]).toBeDefined();
    f.store.courseAlive = false;
    f.store.schedules = [];
    await f.controller.refresh();
    expect(f.controller.getSnapshot()).toMatchObject({ courses: [], reads: { course: 'error' } });
    expect(f.controller.getSnapshot().courseDetails[COURSE_ID]).toBeUndefined();
    f.controller.editCourse(COURSE_ID);
    f.controller.registerCourse(COURSE_ID);
    expect(f.controller.getSnapshot()).toMatchObject({ courseDraft: null, scheduleDraft: null });
    expect(f.mutate).not.toHaveBeenCalled();
    f.controller.dispose();
  });
  it.each(['network', '500', 'contract'] as const)(
    'retains cached course details for %s failures',
    async (reason) => {
      vi.useFakeTimers();
      const f = webCourseFixture();
      await tick();
      await f.controller.loadCourse(COURSE_ID);
      const cached = f.controller.getSnapshot().courseDetails[COURSE_ID];
      f.store.nextRead.set(
        'course',
        reason === '500'
          ? featureProblem('COURSE_INTERNAL_ERROR')
          : { kind: 'transport', reason, outcomeUnknown: false },
      );
      const loading = f.controller.loadCourse(COURSE_ID);
      await tick();
      await vi.advanceTimersByTimeAsync(1000);
      await loading;
      expect(f.controller.getSnapshot().courseDetails[COURSE_ID]).toEqual(cached);
      f.controller.dispose();
    },
  );
  it('keeps the edited raw draft when a course GET confirms its removal', async () => {
    const f = await editCourseFixture(),
      draft = f.controller.getSnapshot().courseDraft;
    f.store.courseAlive = false;
    await f.controller.loadCourse(COURSE_ID);
    expect(f.controller.getSnapshot().courseDetails[COURSE_ID]).toBeUndefined();
    expect(f.controller.getSnapshot().courseDraft).toEqual(draft);
    f.controller.dispose();
  });
  it('keeps selected IDs through server search, category and pagination', async () => {
    const f = await createCourseFixture();
    f.controller.showPlaces();
    f.controller.setSearch('없는 검색');
    await f.controller.loadLibrary();
    expect(f.controller.getSnapshot().library).toHaveLength(0);
    f.controller.setCategory('CAFE');
    await tick();
    f.store.libraryCursor = 'next';
    f.controller.setSearch('');
    await f.controller.loadLibrary();
    await f.controller.loadLibrary(true);
    expect(f.library.mock.calls.at(-1)?.[0]).toMatchObject({
      category: 'CAFE',
      cursor: 'next',
      limit: 20,
    });
    expect(f.controller.getSnapshot().courseDraft?.cardIds).toEqual([CARD_IDS[1], CARD_IDS[0]]);
    expect(f.library.mock.calls.some(([query]) => query.q === '없는 검색')).toBe(true);
    f.controller.dispose();
  });
  it('retains raw forms and the same owner during background and same-flow navigation', async () => {
    const f = await editCourseFixture(),
      original = f.controller.getSnapshot().courseDraft;
    f.controller.showPlaces();
    f.controller.showOrder();
    f.controller.setContext(1, false, true);
    f.controller.setContext(1, true, true);
    await tick();
    await f.controller.refresh();
    expect(f.controller.getSnapshot().courseDraft).toEqual(original);
    f.controller.dispose();
  });
  it('clears all private state on owner change and discards a late previous-owner read', async () => {
    const f = await editCourseFixture();
    let complete!: (value: unknown) => void;
    f.read.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          complete = resolve as typeof complete;
        }),
    );
    const late = f.controller.loadCourse(COURSE_ID);
    f.store.owner = 2;
    f.controller.setContext(2, false, true);
    complete({ kind: 'success', value: courseDetail({ name: '이전 계정의 늦은 응답' }) });
    await late;
    expect(f.controller.getSnapshot()).toMatchObject({
      ownerGeneration: 2,
      courseDraft: null,
      scheduleDraft: null,
      operation: { snapshot: null },
      courseDetails: {},
      schedules: [],
      previews: {},
    });
    f.controller.dispose();
  });
});

describe('Web raw form, immutable snapshot and explicit writes', () => {
  it.each(failures)(
    'preserves course update name/IDs/order after %s and newer GET',
    async (_name, failure) => {
      const f = await editCourseFixture(),
        draft = f.controller.getSnapshot().courseDraft;
      f.store.nextMutation.push(failure);
      await f.controller.saveCourse();
      f.store.course = courseDetail({ name: '서버의 최신 이름', revision: 4 });
      await f.controller.refresh();
      expect(f.controller.getSnapshot().courseDraft).toEqual(draft);
      expect(f.controller.getSnapshot().courseDetails[COURSE_ID]?.name).toBe('서버의 최신 이름');
      expect(f.mutate).toHaveBeenCalledTimes(1);
      f.controller.dispose();
    },
  );
  it.each(failures)(
    'preserves a new course after %s without writing automatically',
    async (_name, failure) => {
      const f = await createCourseFixture(),
        draft = f.controller.getSnapshot().courseDraft;
      f.store.nextMutation.push(failure);
      await f.controller.saveCourse();
      await f.controller.refresh();
      expect(f.controller.getSnapshot().courseDraft).toEqual(draft);
      expect(f.mutate).toHaveBeenCalledTimes(1);
      f.controller.dispose();
    },
  );
  it.each(failures)(
    'preserves schedule date and explicit null after %s',
    async (_name, failure) => {
      const f = webCourseFixture();
      await tick();
      await f.controller.loadSchedule(SCHEDULE_IDS[0]);
      f.controller.editSchedule(SCHEDULE_IDS[0]);
      f.controller.setScheduleDate('2026-10-05');
      f.controller.setScheduleTime('11:30');
      f.controller.setScheduleTime(null);
      await tick();
      const draft = f.controller.getSnapshot().scheduleDraft;
      f.store.nextMutation.push(failure);
      await f.controller.saveSchedule();
      await f.controller.refresh();
      f.controller.setContext(1, false, true);
      f.controller.setContext(1, true, true);
      await tick();
      expect(f.controller.getSnapshot().scheduleDraft).toEqual(draft);
      expect(f.mutate).toHaveBeenCalledTimes(1);
      f.controller.dispose();
    },
  );
  it.each(failures)('preserves a new date-only registration after %s', async (_name, failure) => {
    const f = webCourseFixture();
    await tick();
    await f.controller.loadCourse(COURSE_ID);
    f.controller.registerCourse(COURSE_ID);
    f.controller.setScheduleDate('2026-10-05');
    await tick();
    const draft = f.controller.getSnapshot().scheduleDraft;
    f.store.nextMutation.push(failure);
    await f.controller.saveSchedule();
    await f.controller.refresh();
    expect(f.controller.getSnapshot().scheduleDraft).toEqual(draft);
    expect(f.mutate).toHaveBeenCalledTimes(1);
    f.controller.dispose();
  });
  it('locks uncertain inputs and retries the exact original frozen request, never a new key', async () => {
    vi.useFakeTimers();
    const f = await createCourseFixture();
    f.store.nextMutation.push('lost-success');
    await f.controller.saveCourse();
    const snapshot = f.mutate.mock.calls[0]![0],
      draft = f.controller.getSnapshot().courseDraft;
    expect(Object.isFrozen(snapshot)).toBe(true);
    expect(Object.isFrozen(snapshot.headers)).toBe(true);
    f.controller.setCourseName('변경 시도');
    f.controller.togglePlace(CARD_IDS[0]);
    f.controller.movePlace(CARD_IDS[0], 0);
    await f.controller.saveCourse();
    expect(f.controller.getSnapshot().courseDraft).toEqual(draft);
    await vi.advanceTimersByTimeAsync(20_000);
    expect(f.mutate).toHaveBeenCalledTimes(1);
    await f.controller.retryMutation();
    expect(f.mutate.mock.calls[1]![0]).toBe(snapshot);
    expect(f.key).toHaveBeenCalledTimes(1);
    expect(f.receipts.size).toBe(1);
    expect(f.controller.getSnapshot().operation.phase).toBe('saved');
    f.controller.dispose();
  });
  it('uses a new key only after definite conflict and explicit reconfirmation, with raw draft retained', async () => {
    const f = await editCourseFixture();
    f.store.nextMutation.push(featureProblem('COURSE_REVISION_CONFLICT'));
    await f.controller.saveCourse();
    const first = f.mutate.mock.calls[0]![0];
    f.store.course = courseDetail({ revision: 4, name: '서버 이름' });
    await f.controller.refresh();
    expect(f.key).toHaveBeenCalledTimes(1);
    await f.controller.saveCourse();
    const second = f.mutate.mock.calls[1]![0];
    expect(second.headers['Idempotency-Key']).not.toBe(first.headers['Idempotency-Key']);
    expect(second.headers['X-PinPop-Expected-Revision']).toBe('4');
    expect(JSON.parse(second.body!)).toEqual({
      name: '내가 작성한 이름',
      cardIds: [CARD_IDS[1], CARD_IDS[0]],
    });
    f.controller.dispose();
  });
  it.each(['course', 'schedule', 'registration'] as const)(
    'pins the %s editing revision across fresh projections until explicit conflict reconfirmation',
    async (target) => {
      const f = webCourseFixture();
      await tick();
      await f.controller.loadCourse(COURSE_ID);
      await f.controller.loadSchedule(SCHEDULE_IDS[0]);
      if (target === 'course') {
        f.controller.editCourse(COURSE_ID);
        f.controller.setCourseName('  내 입력  ');
        f.controller.movePlace(CARD_IDS[1], 0);
      } else {
        if (target === 'schedule') f.controller.editSchedule(SCHEDULE_IDS[0]);
        else f.controller.registerCourse(COURSE_ID);
        f.controller.setScheduleDate('2026-10-05');
        f.controller.setScheduleTime(null);
      }
      const rawCourse = f.controller.getSnapshot().courseDraft,
        rawSchedule = f.controller.getSnapshot().scheduleDraft;
      f.store.course = courseDetail({ revision: 2, name: '다른 기기 이름' });
      f.store.schedules[0] = scheduleDetail(SCHEDULE_IDS[0], { revision: 2, startTime: '14:30' });
      await f.controller.refresh();
      await f.controller.loadSchedule(SCHEDULE_IDS[0]);
      expect(f.controller.getSnapshot().courseDraft).toBe(rawCourse);
      expect(f.controller.getSnapshot().scheduleDraft).toBe(rawSchedule);
      f.store.nextMutation.push(featureProblem('COURSE_REVISION_CONFLICT'));
      if (target === 'course') await f.controller.saveCourse();
      else await f.controller.saveSchedule();
      const first = f.mutate.mock.calls[0]![0];
      expect(
        target === 'registration'
          ? JSON.parse(first.body!).expectedCourseRevision
          : Number(first.headers['X-PinPop-Expected-Revision']),
      ).toBe(1);
      expect(f.controller.getSnapshot().operation.conflict).toBe(true);
      if (target === 'course') f.controller.setCourseName('  내 재확인 입력  ');
      else f.controller.setScheduleTime('09:30');
      expect(f.controller.getSnapshot().operation.conflict).toBe(true);
      if (target === 'course') await f.controller.saveCourse();
      else await f.controller.saveSchedule();
      const second = f.mutate.mock.calls[1]![0];
      expect(
        target === 'registration'
          ? JSON.parse(second.body!).expectedCourseRevision
          : Number(second.headers['X-PinPop-Expected-Revision']),
      ).toBe(2);
      expect(second.headers['Idempotency-Key']).not.toBe(first.headers['Idempotency-Key']);
      expect(f.controller.getSnapshot().operation.phase).toBe('saved');
      f.controller.dispose();
    },
  );
  it.each(['course', 'schedule', 'registration'] as const)(
    'cannot reconfirm %s after conflict until its latest projection was read successfully',
    async (target) => {
      const f = webCourseFixture();
      await tick();
      await f.controller.loadCourse(COURSE_ID);
      await f.controller.loadSchedule(SCHEDULE_IDS[0]);
      if (target === 'course') {
        f.controller.editCourse(COURSE_ID);
        f.controller.setCourseName('내 이름');
      } else if (target === 'schedule') f.controller.editSchedule(SCHEDULE_IDS[0]);
      else f.controller.registerCourse(COURSE_ID);
      await tick();
      f.store.course = courseDetail({ revision: 2 });
      f.store.schedules[0] = scheduleDetail(SCHEDULE_IDS[0], { revision: 2 });
      const channel = target === 'schedule' ? 'schedule' : 'course';
      f.store.nextRead.set(channel, {
        kind: 'transport',
        reason: 'contract',
        outcomeUnknown: false,
      });
      f.store.nextMutation.push(featureProblem('COURSE_REVISION_CONFLICT'));
      if (target === 'course') await f.controller.saveCourse();
      else await f.controller.saveSchedule();
      expect(f.controller.getSnapshot().reads[channel]).toBe('error');
      if (target === 'course') f.controller.setCourseName('보존한 재편집');
      else f.controller.setScheduleTime(null);
      if (target === 'course') await f.controller.saveCourse();
      else await f.controller.saveSchedule();
      expect(f.mutate).toHaveBeenCalledOnce();
      expect(f.key).toHaveBeenCalledOnce();
      f.store.nextRead.delete(channel);
      if (channel === 'course') await f.controller.loadCourse(COURSE_ID);
      else await f.controller.loadSchedule(SCHEDULE_IDS[0]);
      if (target === 'course') await f.controller.saveCourse();
      else await f.controller.saveSchedule();
      expect(f.mutate).toHaveBeenCalledTimes(2);
      const second = f.mutate.mock.calls[1]![0];
      expect(
        target === 'registration'
          ? JSON.parse(second.body!).expectedCourseRevision
          : Number(second.headers['X-PinPop-Expected-Revision']),
      ).toBe(2);
      f.controller.dispose();
    },
  );
  it('recovers the failed exact schedule conflict GET through read retry even when its server date moved', async () => {
    const f = webCourseFixture();
    await tick();
    await f.controller.loadSchedule(SCHEDULE_IDS[0]);
    f.controller.editSchedule(SCHEDULE_IDS[0]);
    await tick();
    f.controller.setScheduleDate('2026-10-05');
    f.controller.setScheduleTime(null);
    const raw = f.controller.getSnapshot().scheduleDraft;
    f.store.schedules[0] = scheduleDetail(SCHEDULE_IDS[0], {
      revision: 2,
      plannedForDate: '2026-10-06',
      startTime: '18:30',
    });
    f.store.nextRead.set('schedule', {
      kind: 'transport',
      reason: 'contract',
      outcomeUnknown: false,
    });
    f.store.nextMutation.push(featureProblem('COURSE_REVISION_CONFLICT'));
    await f.controller.saveSchedule();
    expect(f.controller.getSnapshot().reads.schedule).toBe('error');
    f.store.nextRead.delete('schedule');
    await f.controller.refresh();
    expect(f.controller.getSnapshot().reads.schedule).toBe('ready');
    expect(f.controller.getSnapshot().scheduleDetails[SCHEDULE_IDS[0]]?.plannedForDate).toBe(
      '2026-10-06',
    );
    expect(f.controller.getSnapshot().scheduleDraft).toBe(raw);
    expect(f.mutate).toHaveBeenCalledOnce();
    await f.controller.saveSchedule();
    expect(f.mutate.mock.calls[1]![0].headers['X-PinPop-Expected-Revision']).toBe('2');
    expect(JSON.parse(f.mutate.mock.calls[1]![0].body!)).toEqual({
      plannedForDate: '2026-10-05',
      startTime: null,
    });
    f.controller.dispose();
  });
  it('keeps successful receipt and the next registration draft when subsequent GET fails', async () => {
    const f = await createCourseFixture();
    f.store.nextRead.set('course', {
      kind: 'transport',
      reason: 'contract',
      outcomeUnknown: false,
    });
    await f.controller.saveCourse();
    await tick();
    expect(f.controller.getSnapshot()).toMatchObject({
      operation: { phase: 'saved' },
      courseDraft: null,
      scheduleDraft: { startTime: null },
      view: { kind: 'date' },
    });
    f.controller.setScheduleDate('2026-10-06');
    await f.controller.refresh();
    expect(f.controller.getSnapshot().scheduleDraft?.plannedForDate).toBe('2026-10-06');
    expect(f.mutate).toHaveBeenCalledTimes(1);
    f.controller.dispose();
  });
  it('parks an unknown draft on return, keeps it on foreground, and does not resend', async () => {
    const f = await editCourseFixture();
    f.store.nextMutation.push('lost-success');
    await f.controller.saveCourse();
    const draft = f.controller.getSnapshot().courseDraft,
      snapshot = f.controller.getSnapshot().operation.snapshot;
    f.controller.returnFromOperation();
    f.controller.setContext(1, false, false);
    f.controller.setContext(1, true, true);
    await tick();
    expect(f.controller.getSnapshot().courseDraft).toEqual(draft);
    expect(f.controller.getSnapshot().operation.snapshot).toBe(snapshot);
    expect(f.mutate).toHaveBeenCalledTimes(1);
    f.controller.resumeDraft();
    expect(f.controller.getSnapshot().view.kind).toBe('order');
    f.controller.dispose();
  });
  it.each(
    (['course', 'schedule'] as const).flatMap((draft) =>
      (
        [
          'create',
          'edit-course',
          'schedule-parent',
          'register',
          'edit-date',
          'delete-course',
          'delete-schedule',
        ] as const
      ).map((entry) => [draft, entry] as const),
    ),
  )('resumes the parked %s draft after definite failure when entering %s', async (draft, entry) => {
    const f = webCourseFixture();
    await tick();
    await f.controller.loadCourse(COURSE_ID);
    await f.controller.loadSchedule(SCHEDULE_IDS[0]);
    if (draft === 'course') {
      f.controller.editCourse(COURSE_ID);
      f.controller.setCourseName('  미저장 원문  ');
      f.controller.movePlace(CARD_IDS[1], 0);
    } else {
      f.controller.editSchedule(SCHEDULE_IDS[0]);
      f.controller.setScheduleDate('2026-10-05');
      f.controller.setScheduleTime('09:30');
    }
    await tick();
    const originalCourse = f.controller.getSnapshot().courseDraft,
      originalSchedule = f.controller.getSnapshot().scheduleDraft;
    let complete!: (result: WebCourseMutationResult) => void;
    f.mutate.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          complete = resolve;
        }),
    );
    const saving = draft === 'course' ? f.controller.saveCourse() : f.controller.saveSchedule();
    await tick();
    expect(f.controller.getSnapshot().operation.phase).toBe('pending');
    f.controller.returnFromOperation();
    complete(featureProblem('COURSE_REQUEST_INVALID'));
    await saving;
    await tick();
    expect(f.controller.getSnapshot()).toMatchObject({
      view: { kind: 'home' },
      operation: { phase: 'definite' },
    });
    switch (entry) {
      case 'create':
        f.controller.createCourse();
        break;
      case 'edit-course':
        f.controller.editCourse(COURSE_ID);
        break;
      case 'schedule-parent':
        await f.controller.editCourseFromSchedule(SCHEDULE_IDS[1]);
        break;
      case 'register':
        f.controller.registerCourse(COURSE_ID);
        break;
      case 'edit-date':
        f.controller.editSchedule(SCHEDULE_IDS[1]);
        break;
      case 'delete-course':
        await f.controller.askDeleteCourse(COURSE_ID);
        break;
      case 'delete-schedule':
        await f.controller.askDeleteSchedule(SCHEDULE_IDS[1]);
        break;
    }
    expect(f.controller.getSnapshot().courseDraft).toBe(originalCourse);
    expect(f.controller.getSnapshot().scheduleDraft).toBe(originalSchedule);
    expect(f.controller.getSnapshot()).toMatchObject({
      view: { kind: draft === 'course' ? 'order' : 'date' },
      operation: { phase: 'definite' },
      deletion: null,
    });
    await f.controller.confirmDeletion();
    expect(f.mutate).toHaveBeenCalledOnce();
    f.controller.dispose();
  });
  it('allows another mutation flow only after explicitly discarding the parked draft', async () => {
    const f = await editCourseFixture();
    f.controller.returnFromOperation();
    f.controller.discardAndReturn();
    await f.controller.loadSchedule(SCHEDULE_IDS[1]);
    f.controller.editSchedule(SCHEDULE_IDS[1]);
    expect(f.controller.getSnapshot()).toMatchObject({
      courseDraft: null,
      scheduleDraft: { scheduleId: SCHEDULE_IDS[1] },
      view: { kind: 'date' },
    });
    f.controller.dispose();
  });
  it('marks a dispatched background write unknown and discards a late success', async () => {
    const f = await editCourseFixture();
    let complete!: (result: WebCourseMutationResult) => void;
    f.mutate.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          complete = resolve;
        }),
    );
    const saving = f.controller.saveCourse();
    await tick();
    const snapshot = f.controller.getSnapshot().operation.snapshot;
    f.controller.setContext(1, false, true);
    complete({
      kind: 'success',
      value: {
        schemaVersion: 'pinpop-saved-place-course-mutation.v1',
        action: 'UPDATE_COURSE',
        result: { courseId: COURSE_ID, revision: 2 },
      },
    });
    await saving;
    f.controller.setContext(1, true, true);
    await tick();
    expect(f.controller.getSnapshot().operation).toMatchObject({ phase: 'unknown', snapshot });
    expect(f.controller.getSnapshot().courseDraft?.name).toBe('  내가 작성한 이름  ');
    expect(f.mutate).toHaveBeenCalledTimes(1);
    f.controller.dispose();
  });
  it('drops the write snapshot, draft and late response at logout/owner replacement', async () => {
    const f = await editCourseFixture();
    let complete!: (result: WebCourseMutationResult) => void;
    f.mutate.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          complete = resolve;
        }),
    );
    const saving = f.controller.saveCourse();
    await tick();
    f.store.owner++;
    f.controller.setContext(f.store.owner, false, true);
    complete({
      kind: 'success',
      value: {
        schemaVersion: 'pinpop-saved-place-course-mutation.v1',
        action: 'UPDATE_COURSE',
        result: { courseId: COURSE_ID, revision: 2 },
      },
    });
    await saving;
    expect(f.controller.getSnapshot()).toMatchObject({
      courseDraft: null,
      scheduleDraft: null,
      operation: { phase: 'idle', snapshot: null },
    });
    await f.controller.retryMutation();
    expect(f.mutate).toHaveBeenCalledTimes(1);
    f.controller.dispose();
  });
});

describe('Web live course, optional time, removed places and independent deletion', () => {
  it('creates date-only duplicates with different keys and IDs, then clears an existing time', async () => {
    const f = webCourseFixture();
    await tick();
    await f.controller.loadCourse(COURSE_ID);
    for (let i = 0; i < 2; i++) {
      f.controller.registerCourse(COURSE_ID);
      await tick();
      await f.controller.saveSchedule();
      await tick();
    }
    const newRows = f.store.schedules.slice(2);
    expect(newRows).toHaveLength(2);
    expect(newRows.map((row) => row.startTime)).toEqual([null, null]);
    expect(newRows[0]?.scheduleId).not.toBe(newRows[1]?.scheduleId);
    expect(f.mutate.mock.calls[0]![0].headers['Idempotency-Key']).not.toBe(
      f.mutate.mock.calls[1]![0].headers['Idempotency-Key'],
    );
    f.store.schedules[0] = scheduleDetail(SCHEDULE_IDS[0], { startTime: '09:30' });
    await f.controller.loadSchedule(SCHEDULE_IDS[0]);
    f.controller.editSchedule(SCHEDULE_IDS[0]);
    f.controller.setScheduleTime(null);
    await tick();
    await f.controller.saveSchedule();
    await tick();
    expect(f.store.schedules[0]?.startTime).toBeNull();
    expect(JSON.parse(f.mutate.mock.calls.at(-1)![0].body!).startTime).toBeNull();
    f.controller.dispose();
  });
  it('updates the same current course for two schedules without changing their revisions', async () => {
    const f = await editCourseFixture();
    const old = f.store.schedules.map((row) => [
      row.scheduleId,
      row.revision,
      row.plannedForDate,
      row.startTime,
    ]);
    await f.controller.saveCourse();
    await tick();
    expect(f.controller.getSnapshot().schedules.map((row) => row.course.name)).toEqual([
      '내가 작성한 이름',
      '내가 작성한 이름',
    ]);
    expect(
      f.controller
        .getSnapshot()
        .schedules.map((row) => row.course.stops.map((stop) => stop.cardId)),
    ).toEqual([
      [CARD_IDS[1], CARD_IDS[0]],
      [CARD_IDS[1], CARD_IDS[0]],
    ]);
    expect(
      f.store.schedules.map((row) => [
        row.scheduleId,
        row.revision,
        row.plannedForDate,
        row.startTime,
      ]),
    ).toEqual(old);
    f.controller.dispose();
  });
  it('allows removed membership name/order and existing date edits, blocks new registration until replacement', async () => {
    const f = webCourseFixture();
    await tick();
    f.store.course = courseDetail({
      canSchedule: false,
      stops: [
        { ordinal: 0, cardId: CARD_IDS[0], availability: 'REMOVED', place: null },
        courseDetail().stops[1]!,
      ],
    });
    await f.controller.loadCourse(COURSE_ID);
    f.controller.editCourse(COURSE_ID);
    f.controller.setCourseName('삭제된 장소 유지');
    f.controller.movePlace(CARD_IDS[1], 0);
    await f.controller.saveCourse();
    await tick();
    expect(
      f.controller
        .getSnapshot()
        .schedules.every((row) => row.course.stops[1]?.availability === 'REMOVED'),
    ).toBe(true);
    f.controller.registerCourse(COURSE_ID);
    expect(f.controller.getSnapshot().scheduleDraft).toBeNull();
    await f.controller.loadSchedule(SCHEDULE_IDS[0]);
    f.controller.editSchedule(SCHEDULE_IDS[0]);
    f.controller.setScheduleDate('2026-10-05');
    await tick();
    await f.controller.saveSchedule();
    await tick();
    expect(f.store.schedules[0]?.plannedForDate).toBe('2026-10-05');
    expect(f.store.schedules[1]?.plannedForDate).toBe(TODAY);
    f.controller.editCourse(COURSE_ID);
    f.controller.showPlaces();
    await tick();
    f.store.libraryItems = [f.store.libraryItems[1]!];
    f.controller.togglePlace(CARD_IDS[0]);
    f.controller.setCourseName('교체 완료');
    f.controller.showOrder();
    await f.controller.saveCourse();
    await tick();
    f.store.course = { ...f.store.course, canSchedule: true };
    await f.controller.loadCourse(COURSE_ID);
    f.controller.registerCourse(COURSE_ID);
    expect(f.controller.getSnapshot().scheduleDraft?.courseId).toBe(COURSE_ID);
    f.controller.dispose();
  });
  it('cancels course deletion with zero writes and reconfirms a changed count', async () => {
    const f = webCourseFixture();
    await tick();
    await f.controller.askDeleteCourse(COURSE_ID);
    expect(f.controller.getSnapshot().deletion).toMatchObject({ count: 2 });
    f.controller.cancelDeletion();
    expect(f.mutate).not.toHaveBeenCalled();
    expect(f.key).not.toHaveBeenCalled();
    await f.controller.askDeleteCourse(COURSE_ID);
    f.store.schedules.push(scheduleDetail('19500000-0000-4000-8000-000000000023'));
    f.store.nextMutation.push(featureProblem('COURSE_LINKED_COUNT_CONFLICT'));
    await f.controller.confirmDeletion();
    await tick();
    expect(f.mutate).toHaveBeenCalledTimes(1);
    expect(f.controller.getSnapshot().deletion).toBeNull();
    await f.controller.askDeleteCourse(COURSE_ID);
    expect(f.controller.getSnapshot().deletion).toMatchObject({ count: 3 });
    await f.controller.confirmDeletion();
    expect(f.mutate.mock.calls[1]![0].headers['X-PinPop-Expected-Linked-Schedule-Count']).toBe('3');
    expect(f.key).toHaveBeenCalledTimes(2);
    f.controller.dispose();
  });
  it('deletes only the chosen null-time schedule, then leaves the course after the last deletion', async () => {
    const f = webCourseFixture();
    await tick();
    const parentRevision = f.store.course.revision;
    await f.controller.askDeleteSchedule(SCHEDULE_IDS[0]);
    await f.controller.confirmDeletion();
    await tick();
    expect(f.store.schedules.map((row) => row.scheduleId)).toEqual([SCHEDULE_IDS[1]]);
    expect(f.controller.getSnapshot().calendar?.days.at(-1)?.scheduleCount).toBe(1);
    await f.controller.askDeleteSchedule(SCHEDULE_IDS[1]);
    await f.controller.confirmDeletion();
    await tick();
    expect(f.store.schedules).toHaveLength(0);
    expect(f.store.course.revision).toBe(parentRevision);
    expect(f.controller.getSnapshot().courses[0]).toMatchObject({
      courseId: COURSE_ID,
      linkedScheduleCount: 0,
    });
    f.controller.dispose();
  });
  it.each(['course', 'schedule'] as const)(
    'retries a lost successful %s DELETE with original target/key/revision/count',
    async (kind) => {
      vi.useFakeTimers();
      const f = webCourseFixture();
      await tick();
      if (kind === 'course') await f.controller.askDeleteCourse(COURSE_ID);
      else await f.controller.askDeleteSchedule(SCHEDULE_IDS[0]);
      f.store.nextMutation.push('lost-success');
      await f.controller.confirmDeletion();
      const first = f.mutate.mock.calls[0]![0];
      await f.controller.confirmDeletion();
      await vi.advanceTimersByTimeAsync(20_000);
      expect(f.mutate).toHaveBeenCalledTimes(1);
      await f.controller.retryMutation();
      expect(f.mutate.mock.calls[1]![0]).toBe(first);
      expect(f.key).toHaveBeenCalledTimes(1);
      expect(first.headers['X-PinPop-Expected-Revision']).toBe('1');
      if (kind === 'course')
        expect(first.headers['X-PinPop-Expected-Linked-Schedule-Count']).toBe('2');
      expect(f.controller.getSnapshot().operation.phase).toBe('saved');
      f.controller.dispose();
    },
  );
  it.each(
    (['course', 'schedule'] as const).flatMap((kind) =>
      failures.slice(0, 4).map(([label, result]) => ({ kind, label, result })),
    ),
  )(
    'keeps exact $kind DELETE snapshot after $label and never automatically resends',
    async ({ kind, result }) => {
      vi.useFakeTimers();
      const f = webCourseFixture();
      await tick();
      if (kind === 'course') await f.controller.askDeleteCourse(COURSE_ID);
      else await f.controller.askDeleteSchedule(SCHEDULE_IDS[0]);
      f.store.nextMutation.push(result);
      await f.controller.confirmDeletion();
      const first = f.mutate.mock.calls[0]![0];
      expect(f.controller.getSnapshot().operation.phase).toBe('unknown');
      await f.controller.confirmDeletion();
      await vi.advanceTimersByTimeAsync(20_000);
      expect(f.mutate).toHaveBeenCalledOnce();
      expect(f.key).toHaveBeenCalledOnce();
      await f.controller.retryMutation();
      await tick();
      expect(f.mutate.mock.calls[1]![0]).toBe(first);
      expect(f.key).toHaveBeenCalledOnce();
      expect(f.controller.getSnapshot().operation.phase).toBe('saved');
      f.controller.dispose();
    },
  );

  it('preserves the selected schedule identity when editing its live parent from the H0 edit action', async () => {
    const f = webCourseFixture();
    await tick();
    await f.controller.editCourseFromSchedule(SCHEDULE_IDS[1]);
    f.controller.setCourseName('두 일정에 반영');
    await f.controller.saveCourse();
    await tick();
    expect(f.controller.getSnapshot().view).toEqual({
      kind: 'schedule',
      scheduleId: SCHEDULE_IDS[1],
    });
    expect(f.store.schedules).toHaveLength(2);
    expect(
      f.controller.getSnapshot().schedules.every((row) => row.course.name === '두 일정에 반영'),
    ).toBe(true);
    f.controller.dispose();
  });

  it('requires a future target date and real optional HH:mm, and preserves invalid raw input', async () => {
    const f = webCourseFixture();
    await tick();
    await f.controller.loadSchedule(SCHEDULE_IDS[0]);
    f.controller.editSchedule(SCHEDULE_IDS[0]);
    f.controller.setScheduleDate('2026-10-03');
    f.controller.setScheduleTime('24:00');
    await f.controller.saveSchedule();
    expect(f.mutate).not.toHaveBeenCalled();
    expect(f.controller.getSnapshot().scheduleDraft).toMatchObject({
      plannedForDate: '2026-10-03',
      startTime: '24:00',
    });
    f.controller.setScheduleDate(TODAY);
    f.controller.setScheduleTime('00:00');
    await f.controller.saveSchedule();
    expect(JSON.parse(f.mutate.mock.calls[0]![0].body!)).toMatchObject({ startTime: '00:00' });
    f.controller.dispose();
  });
});

describe('Web receipt navigation and projection freshness', () => {
  it.each(['create-course', 'update-course', 'create-schedule', 'update-schedule'] as const)(
    'keeps the parked home after a late %s success',
    async (action) => {
      const f =
        action === 'create-course' ? await createCourseFixture() : await editCourseFixture();
      if (action.endsWith('schedule')) {
        f.controller.discardAndReturn();
        await f.controller.loadSchedule(SCHEDULE_IDS[0]);
        if (action === 'create-schedule') f.controller.registerCourse(COURSE_ID);
        else f.controller.editSchedule(SCHEDULE_IDS[0]);
        f.controller.setScheduleDate('2026-10-05');
      }
      const original = f.mutate.getMockImplementation()!;
      let release!: () => void;
      const held = new Promise<void>((resolve) => {
        release = resolve;
      });
      f.mutate.mockImplementationOnce(async (snapshot, signal) => {
        const result = await original(snapshot, signal);
        await held;
        return result;
      });
      const saving = action.endsWith('course')
        ? f.controller.saveCourse()
        : f.controller.saveSchedule();
      await tick();
      expect(f.controller.getSnapshot().operation.phase).toBe('pending');
      f.controller.returnFromOperation();
      const parked = f.controller.getSnapshot().view;
      release();
      await saving;
      await tick();
      expect(f.controller.getSnapshot().view).toBe(parked);
      expect(f.controller.getSnapshot().operation.phase).toBe('saved');
      expect(f.controller.getSnapshot().courseDraft).toBeNull();
      if (action !== 'create-course') expect(f.controller.getSnapshot().scheduleDraft).toBeNull();
      else expect(f.controller.getSnapshot().scheduleDraft?.courseId).toBe(COURSE_ID);
      expect(f.mutate).toHaveBeenCalledOnce();
      f.controller.dispose();
    },
  );

  it.each(['course', 'schedule'] as const)(
    'evicts a missing %s after DELETE 404 without another write',
    async (kind) => {
      const f = webCourseFixture();
      await tick();
      if (kind === 'course') {
        f.controller.openCourse(COURSE_ID);
        await tick();
        await f.controller.askDeleteCourse(COURSE_ID);
      } else {
        f.controller.openSchedule(SCHEDULE_IDS[0]);
        await tick();
        await f.controller.askDeleteSchedule(SCHEDULE_IDS[0]);
      }
      f.store.nextMutation.push(featureProblem('COURSE_NOT_FOUND'));
      if (kind === 'course') f.store.courseAlive = false;
      else
        f.store.schedules = f.store.schedules.filter((row) => row.scheduleId !== SCHEDULE_IDS[0]);
      for (const channel of ['courses', 'schedules', 'calendar'] as const)
        f.store.nextRead.set(channel, featureProblem('COURSE_INTERNAL_ERROR'));
      await f.controller.confirmDeletion();
      await tick();
      const state = f.controller.getSnapshot();
      expect(state.view).toEqual({ kind: 'home' });
      expect(state.operation.phase).toBe('definite');
      expect(
        kind === 'course' ? state.courseDetails[COURSE_ID] : state.scheduleDetails[SCHEDULE_IDS[0]],
      ).toBeUndefined();
      if (kind === 'course') {
        expect(state.courses.some((row) => row.courseId === COURSE_ID)).toBe(false);
        expect(state.schedules.some((row) => row.course.courseId === COURSE_ID)).toBe(false);
      } else {
        expect(state.schedules.map((row) => row.scheduleId)).toEqual([SCHEDULE_IDS[1]]);
        expect(state.courseDetails[COURSE_ID]).toBeUndefined();
        expect(state.courses.some((row) => row.courseId === COURSE_ID)).toBe(false);
        expect(state.calendar).toBeNull();
        expect(state.scheduleDetails[SCHEDULE_IDS[1]]).toBeUndefined();
        f.store.nextRead.clear();
        await f.controller.refreshHome();
        expect(
          f.controller.getSnapshot().courses.find((row) => row.courseId === COURSE_ID)
            ?.linkedScheduleCount,
        ).toBe(1);
        expect(f.controller.getSnapshot().calendar?.days.at(-1)?.scheduleCount).toBe(1);
      }
      expect(f.mutate).toHaveBeenCalledOnce();
      f.controller.dispose();
    },
  );

  it('invalidates parent count projections until a post-delete GET succeeds', async () => {
    const f = webCourseFixture();
    await tick();
    await f.controller.loadCourse(COURSE_ID);
    for (const [index, remaining] of [
      [0, 1],
      [1, 0],
    ] as const) {
      f.store.nextRead.clear();
      await f.controller.loadSchedule(SCHEDULE_IDS[index]);
      await f.controller.askDeleteSchedule(SCHEDULE_IDS[index]);
      for (const kind of ['courses', 'schedules', 'calendar'] as const)
        f.store.nextRead.set(kind, featureProblem('COURSE_INTERNAL_ERROR'));
      await f.controller.confirmDeletion();
      await tick();
      const state = f.controller.getSnapshot();
      expect(state.courses.find((row) => row.courseId === COURSE_ID)).toBeUndefined();
      expect(state.courseDetails[COURSE_ID]).toBeUndefined();
      expect(state.schedules.map((row) => row.scheduleId)).toEqual(
        index === 0 ? [SCHEDULE_IDS[1]] : [],
      );
      expect(
        Object.values(state.scheduleDetails).some((row) => row.course.courseId === COURSE_ID),
      ).toBe(false);
      expect(state.calendar).toBeNull();
      expect(state.operation.phase).toBe('saved');
      f.store.nextRead.clear();
      await f.controller.refreshHome();
      await f.controller.loadCourse(COURSE_ID);
      expect(
        f.controller.getSnapshot().courses.find((row) => row.courseId === COURSE_ID)
          ?.linkedScheduleCount,
      ).toBe(remaining);
      expect(f.controller.getSnapshot().courseDetails[COURSE_ID]?.linkedScheduleCount).toBe(
        remaining,
      );
      expect(
        f.controller.getSnapshot().calendar?.days.find((day) => day.date === TODAY)?.scheduleCount,
      ).toBe(remaining);
    }
    expect(f.store.courseAlive).toBe(true);
    expect(f.mutate).toHaveBeenCalledTimes(2);
    f.controller.dispose();
  });

  it('does not guess another count decrement when the original DELETE receipt is replayed', async () => {
    const f = webCourseFixture();
    await tick();
    await f.controller.askDeleteSchedule(SCHEDULE_IDS[0]);
    f.store.nextMutation.push('lost-success');
    await f.controller.confirmDeletion();
    const snapshot = f.controller.getSnapshot().operation.snapshot;
    expect(f.controller.getSnapshot().operation.phase).toBe('unknown');
    await f.controller.refreshHome();
    expect(f.controller.getSnapshot().courses[0]?.linkedScheduleCount).toBe(1);
    for (const kind of ['courses', 'schedules', 'calendar'] as const)
      f.store.nextRead.set(kind, featureProblem('COURSE_INTERNAL_ERROR'));
    await f.controller.retryMutation();
    await tick();
    expect(f.controller.getSnapshot().courses.some((row) => row.courseId === COURSE_ID)).toBe(
      false,
    );
    expect(f.controller.getSnapshot().courseDetails[COURSE_ID]).toBeUndefined();
    expect(f.mutate.mock.calls[1]?.[0]).toBe(snapshot);
    expect(f.key).toHaveBeenCalledOnce();
    f.store.nextRead.clear();
    await f.controller.refreshHome();
    await f.controller.loadCourse(COURSE_ID);
    expect(f.controller.getSnapshot().courseDetails[COURSE_ID]?.linkedScheduleCount).toBe(1);
    expect(f.store.schedules.map((row) => row.scheduleId)).toEqual([SCHEDULE_IDS[1]]);
    f.controller.dispose();
  });

  it('propagates a newer parent from an appended schedule to all sibling rows without changing schedule revisions', async () => {
    const f = webCourseFixture();
    await tick();
    const first = {
      schemaVersion: 'pinpop-saved-place-schedules.v1' as const,
      plannedForDate: TODAY,
      timeZone: 'Asia/Seoul' as const,
      items: [scheduleDetail(SCHEDULE_IDS[0])],
      page: { limit: 20, nextCursor: 'next' as string | null },
    };
    f.store.nextRead.set('schedules', { kind: 'success', value: first });
    await f.controller.refreshHome();
    const newer = courseDetail({
      revision: 2,
      name: '연동된 최신 코스',
      canSchedule: false,
      stops: [
        { ordinal: 0, cardId: CARD_IDS[0], availability: 'REMOVED', place: null },
        courseDetail().stops[1]!,
      ],
    });
    f.store.nextRead.set('schedules', {
      kind: 'success',
      value: {
        ...first,
        items: [scheduleDetail(SCHEDULE_IDS[1], { course: newer })],
        page: { limit: 20, nextCursor: null },
      },
    });
    await f.controller.appendSchedules();
    const state = f.controller.getSnapshot();
    expect(state.schedules).toHaveLength(2);
    for (const id of SCHEDULE_IDS) {
      expect(state.scheduleDetails[id]?.revision).toBe(1);
      expect(state.scheduleDetails[id]?.course).toEqual(newer);
      expect(state.schedules.find((row) => row.scheduleId === id)?.course).toEqual(newer);
    }
    expect(state.courseDetails[COURSE_ID]).toEqual(newer);
    expect(f.read.mock.calls.some(([request]) => request.kind === 'course')).toBe(false);
    f.controller.dispose();
  });

  it.each(
    (['child', 'parent', 'both'] as const).flatMap((part) =>
      (['refresh', 'append'] as const).map((channel) => [part, channel] as const),
    ),
  )('keeps newer %s data after an older %s collection', async (part, channel) => {
    const f = webCourseFixture();
    await tick();
    f.controller.openSchedule(SCHEDULE_IDS[0]);
    await tick();
    const old = {
      kind: 'success' as const,
      value: {
        schemaVersion: 'pinpop-saved-place-schedules.v1' as const,
        plannedForDate: TODAY,
        timeZone: 'Asia/Seoul' as const,
        items: f.store.schedules.map((row) => ({ ...row, course: f.store.course })),
        page: { limit: 20, nextCursor: null as string | null },
      },
    };
    if (channel === 'append') {
      f.store.nextRead.set('schedules', {
        ...old,
        value: { ...old.value, page: { limit: 20, nextCursor: 'next' } },
      });
      await f.controller.refreshHome();
      f.store.nextRead.delete('schedules');
    }
    if (part !== 'parent')
      f.store.schedules[0] = { ...f.store.schedules[0]!, revision: 2, startTime: '10:30' };
    if (part !== 'child') f.store.course = { ...f.store.course, revision: 2, name: '최신 코스' };
    if (channel === 'append') await f.controller.loadSchedule(SCHEDULE_IDS[0]);
    const original = f.read.getMockImplementation()!;
    let release!: (value: Awaited<ReturnType<typeof f.read>>) => void;
    f.read.mockImplementation((request, signal) =>
      request.kind === 'schedules'
        ? new Promise((resolve) => {
            release = resolve;
          })
        : original(request, signal),
    );
    const refreshing =
      channel === 'refresh' ? f.controller.refresh() : f.controller.appendSchedules();
    await tick();
    expect(f.controller.getSnapshot().scheduleDetails[SCHEDULE_IDS[0]]?.revision).toBe(
      part === 'parent' ? 1 : 2,
    );
    release(old);
    await refreshing;
    await tick();
    const detail = f.controller.getSnapshot().scheduleDetails[SCHEDULE_IDS[0]]!;
    expect(detail.revision).toBe(part === 'parent' ? 1 : 2);
    expect(detail.startTime).toBe(part === 'parent' ? null : '10:30');
    expect(detail.course.revision).toBe(part === 'child' ? 1 : 2);
    expect(detail.course.name).toBe(part === 'child' ? '성수 코스' : '최신 코스');
    f.controller.editSchedule(SCHEDULE_IDS[0]);
    expect(f.controller.getSnapshot().scheduleDraft?.expectedRevision).toBe(detail.revision);
    f.controller.dispose();
  });

  it('does not regress a newer collection cache or delete revision with a late exact GET', async () => {
    const f = webCourseFixture();
    await tick();
    await f.controller.loadSchedule(SCHEDULE_IDS[0]);
    const old = scheduleDetail(SCHEDULE_IDS[0]);
    const original = f.read.getMockImplementation()!;
    let release!: (value: Awaited<ReturnType<typeof f.read>>) => void;
    f.read.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          release = resolve;
        }),
    );
    const loading = f.controller.loadSchedule(SCHEDULE_IDS[0]);
    f.store.schedules[0] = { ...f.store.schedules[0]!, revision: 2, startTime: '10:30' };
    f.store.course = { ...f.store.course, revision: 2, name: '최신 코스' };
    await f.controller.refreshHome();
    release({ kind: 'success', value: old });
    const result = await loading;
    expect(result?.revision).toBe(2);
    expect(result?.course.revision).toBe(2);
    expect(f.controller.getSnapshot().scheduleDetails[SCHEDULE_IDS[0]]?.revision).toBe(2);
    f.read.mockImplementation(original);
    await f.controller.askDeleteSchedule(SCHEDULE_IDS[0]);
    expect(f.controller.getSnapshot().deletion).toMatchObject({ revision: 2 });
    f.controller.dispose();
  });
});

describe('Web current projections after unchanged revisions and definite failures', () => {
  it.each(
    (['place', 'count'] as const).flatMap((part) =>
      (['refresh', 'append'] as const).map((channel) => [part, channel] as const),
    ),
  )(
    'keeps current %s projection when an earlier equal-revision %s arrives last',
    async (part, channel) => {
      const f = webCourseFixture();
      await tick();
      f.controller.openSchedule(SCHEDULE_IDS[0]);
      await tick();
      const old = {
        kind: 'success' as const,
        value: {
          schemaVersion: 'pinpop-saved-place-schedules.v1' as const,
          plannedForDate: TODAY,
          timeZone: 'Asia/Seoul' as const,
          items: f.store.schedules.map((row) => ({ ...row, course: f.store.course })),
          page: { limit: 20, nextCursor: null as string | null },
        },
      };
      if (channel === 'append') {
        f.store.nextRead.set('schedules', {
          ...old,
          value: { ...old.value, page: { limit: 20, nextCursor: 'next' } },
        });
        await f.controller.refreshHome();
        f.store.nextRead.delete('schedules');
      }
      const update = () => {
        if (part === 'place')
          f.store.course = courseDetail({
            canSchedule: false,
            stops: [
              { ordinal: 0, cardId: CARD_IDS[0], availability: 'REMOVED', place: null },
              courseDetail().stops[1]!,
            ],
          });
        else f.store.schedules = f.store.schedules.slice(0, 1);
      };
      if (channel === 'refresh') update();
      const original = f.read.getMockImplementation()!;
      let release!: (value: Awaited<ReturnType<typeof f.read>>) => void;
      f.read.mockImplementation((request, signal) =>
        request.kind === 'schedules'
          ? new Promise((resolve) => {
              release = resolve;
            })
          : original(request, signal),
      );
      const loading =
        channel === 'refresh' ? f.controller.refresh() : f.controller.appendSchedules();
      await tick();
      if (channel === 'append') {
        update();
        await f.controller.loadSchedule(SCHEDULE_IDS[0]);
      }
      const current = f.controller.getSnapshot().courseDetails[COURSE_ID]!;
      expect(current.revision).toBe(1);
      expect(current.updatedAt).toBe(old.value.items[0]!.course.updatedAt);
      expect(part === 'place' ? current.canSchedule : current.linkedScheduleCount).toBe(
        part === 'place' ? false : 1,
      );
      release(old);
      await loading;
      for (const id of SCHEDULE_IDS)
        expect(f.controller.getSnapshot().scheduleDetails[id]?.course).toEqual(current);
      expect(f.controller.getSnapshot().courseDetails[COURSE_ID]).toEqual(current);
      if (part === 'place') {
        f.controller.registerCourse(COURSE_ID);
        expect(f.controller.getSnapshot().scheduleDraft).toBeNull();
      }
      expect(f.mutate).not.toHaveBeenCalled();
      f.controller.dispose();
    },
  );

  it.each(['course', 'schedule'] as const)(
    'returns the current equal-revision parent after a late earlier exact %s GET',
    async (target) => {
      const f = webCourseFixture();
      await tick();
      const old = target === 'course' ? courseDetail() : scheduleDetail();
      let release!: (value: Awaited<ReturnType<typeof f.read>>) => void;
      f.read.mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            release = resolve;
          }),
      );
      const loading =
        target === 'course'
          ? f.controller.loadCourse(COURSE_ID)
          : f.controller.loadSchedule(SCHEDULE_IDS[0]);
      f.store.course = courseDetail({
        canSchedule: false,
        stops: [
          { ordinal: 0, cardId: CARD_IDS[0], availability: 'REMOVED', place: null },
          courseDetail().stops[1]!,
        ],
      });
      f.store.schedules = f.store.schedules.slice(0, 1);
      await f.controller.refreshHome();
      const current = f.controller.getSnapshot().courseDetails[COURSE_ID]!;
      release({ kind: 'success', value: old });
      const result = await loading;
      expect(result !== null && 'course' in result ? result.course : result).toEqual(current);
      expect(f.controller.getSnapshot().courseDetails[COURSE_ID]).toEqual(current);
      expect(current).toMatchObject({ revision: 1, canSchedule: false, linkedScheduleCount: 1 });
      f.controller.dispose();
    },
  );

  it.each(
    (['course', 'schedule', 'registration'] as const).flatMap((target) =>
      (['missing', 'read-failure', 'existing'] as const).map(
        (recovery) => [target, recovery] as const,
      ),
    ),
  )(
    'reconciles %s after write 404 with %s target GET while retaining raw input',
    async (target, recovery) => {
      const f = webCourseFixture();
      await tick();
      await f.controller.loadCourse(COURSE_ID);
      await f.controller.loadSchedule(SCHEDULE_IDS[0]);
      if (target === 'course') {
        f.controller.editCourse(COURSE_ID);
        f.controller.setCourseName('  남겨둔 원문  ');
        f.controller.movePlace(CARD_IDS[1], 0);
      } else {
        if (target === 'schedule') f.controller.editSchedule(SCHEDULE_IDS[0]);
        else f.controller.registerCourse(COURSE_ID);
        f.controller.setScheduleDate('2026-10-05');
        f.controller.setScheduleTime(null);
      }
      await tick();
      const rawCourse = f.controller.getSnapshot().courseDraft,
        rawSchedule = f.controller.getSnapshot().scheduleDraft;
      const other = f.controller.getSnapshot().scheduleDetails[SCHEDULE_IDS[1]],
        channel = target === 'schedule' ? 'schedule' : 'course';
      f.read.mockClear();
      f.store.nextMutation.push(featureProblem('COURSE_NOT_FOUND'));
      if (recovery !== 'existing')
        f.store.nextRead.set(
          channel,
          featureProblem(recovery === 'missing' ? 'COURSE_NOT_FOUND' : 'COURSE_INTERNAL_ERROR'),
        );
      else {
        f.store.course = courseDetail({ revision: 2, name: '현재 서버 코스' });
        f.store.schedules[0] = scheduleDetail(SCHEDULE_IDS[0], {
          revision: 2,
          plannedForDate: TODAY,
          startTime: '11:00',
        });
      }
      if (target === 'course') await f.controller.saveCourse();
      else await f.controller.saveSchedule();
      const state = f.controller.getSnapshot();
      expect(f.read.mock.calls.filter(([request]) => request.kind === channel)).toHaveLength(1);
      expect(state.courseDraft).toBe(rawCourse);
      expect(state.scheduleDraft).toBe(rawSchedule);
      expect(state.operation).toMatchObject({
        phase: 'definite',
        conflict: true,
        snapshot: null,
        receipt: null,
      });
      expect(f.mutate).toHaveBeenCalledOnce();
      if (recovery === 'missing') {
        expect(
          target === 'schedule'
            ? state.scheduleDetails[SCHEDULE_IDS[0]]
            : state.courseDetails[COURSE_ID],
        ).toBeUndefined();
        expect(state.scheduleDetails[SCHEDULE_IDS[1]]).toBe(
          recovery === 'missing' ? undefined : other,
        );
      } else
        expect(
          target === 'schedule'
            ? state.scheduleDetails[SCHEDULE_IDS[0]]
            : state.courseDetails[COURSE_ID],
        ).toBeDefined();
      if (target === 'course') f.controller.setCourseName('  수정한 원문  ');
      else f.controller.setScheduleTime('12:30');
      if (target === 'course') await f.controller.saveCourse();
      else await f.controller.saveSchedule();
      if (recovery === 'existing') {
        expect(f.mutate).toHaveBeenCalledTimes(2);
        const snapshot = f.mutate.mock.calls[1]![0];
        expect(
          target === 'registration'
            ? JSON.parse(snapshot.body!).expectedCourseRevision
            : Number(snapshot.headers['X-PinPop-Expected-Revision']),
        ).toBe(2);
        expect(snapshot.headers['Idempotency-Key']).not.toBe(
          f.mutate.mock.calls[0]![0].headers['Idempotency-Key'],
        );
      } else expect(f.mutate).toHaveBeenCalledOnce();
      f.controller.dispose();
    },
  );

  it.each(['success', 'replay'] as const)(
    'evicts the pre-update schedule after confirmed %s until its current GET succeeds',
    async (outcome) => {
      const f = webCourseFixture();
      await tick();
      f.controller.editSchedule(SCHEDULE_IDS[0]);
      await tick();
      f.controller.setScheduleDate('2026-10-05');
      f.controller.setScheduleTime('12:30');
      for (const channel of ['schedule', 'schedules', 'calendar'] as const)
        f.store.nextRead.set(channel, featureProblem('COURSE_INTERNAL_ERROR'));
      if (outcome === 'replay') f.store.nextMutation.push('lost-success');
      await f.controller.saveSchedule();
      if (outcome === 'replay') await f.controller.retryMutation();
      await tick();
      expect(f.controller.getSnapshot()).toMatchObject({
        operation: { phase: 'saved' },
        scheduleDraft: null,
        calendar: null,
      });
      expect(f.controller.getSnapshot().scheduleDetails[SCHEDULE_IDS[0]]).toBeUndefined();
      expect(
        f.controller.getSnapshot().schedules.some((row) => row.scheduleId === SCHEDULE_IDS[0]),
      ).toBe(false);
      f.controller.editSchedule(SCHEDULE_IDS[0]);
      await f.controller.askDeleteSchedule(SCHEDULE_IDS[0]);
      expect(f.controller.getSnapshot().scheduleDraft).toBeNull();
      expect(f.controller.getSnapshot().deletion).toBeNull();
      f.store.nextRead.clear();
      await f.controller.refresh();
      expect(f.controller.getSnapshot().scheduleDetails[SCHEDULE_IDS[0]]).toMatchObject({
        revision: 2,
        plannedForDate: '2026-10-05',
        startTime: '12:30',
      });
      expect(f.mutate).toHaveBeenCalledTimes(outcome === 'replay' ? 2 : 1);
      expect(f.key).toHaveBeenCalledOnce();
      expect(f.store.schedules[1]).toMatchObject({
        revision: 1,
        plannedForDate: TODAY,
        startTime: null,
      });
      f.controller.dispose();
    },
  );
});

describe('Web successful course update projection', () => {
  it.each(['course', 'schedule'] as const)(
    'evicts the pre-update parent and all sibling projections while the %s follow-up GET fails',
    async (view) => {
      const f = webCourseFixture();
      await tick();
      await f.controller.loadCourse(COURSE_ID);
      f.controller.editCourse(COURSE_ID, view === 'schedule' ? SCHEDULE_IDS[0] : null);
      f.controller.setCourseName('새 코스 이름');
      f.controller.movePlace(CARD_IDS[1], 0);
      await tick();
      for (const channel of ['course', 'schedule', 'courses', 'schedules'] as const)
        f.store.nextRead.set(channel, featureProblem('COURSE_INTERNAL_ERROR'));
      await f.controller.saveCourse();
      await tick();
      const state = f.controller.getSnapshot();
      expect(state.operation.phase).toBe('saved');
      expect(state.courseDraft).toBeNull();
      expect(state.courseDetails[COURSE_ID]).toBeUndefined();
      expect(
        Object.values(state.scheduleDetails).some((row) => row.course.courseId === COURSE_ID),
      ).toBe(false);
      expect(state.schedules.some((row) => row.course.courseId === COURSE_ID)).toBe(false);
      expect(state.courses.some((row) => row.courseId === COURSE_ID)).toBe(false);
      f.controller.editCourse(COURSE_ID);
      f.controller.registerCourse(COURSE_ID);
      await f.controller.askDeleteCourse(COURSE_ID);
      expect(f.controller.getSnapshot()).toMatchObject({
        courseDraft: null,
        scheduleDraft: null,
        deletion: null,
      });
      f.store.nextRead.clear();
      await f.controller.refresh();
      expect(f.controller.getSnapshot().courseDetails[COURSE_ID]).toMatchObject({
        revision: 2,
        name: '새 코스 이름',
        stops: [{ cardId: CARD_IDS[1] }, { cardId: CARD_IDS[0] }],
      });
      expect(
        f.store.schedules.map((row) => [row.revision, row.plannedForDate, row.startTime]),
      ).toEqual([
        [1, TODAY, null],
        [1, TODAY, null],
      ]);
      expect(f.mutate).toHaveBeenCalledOnce();
      expect(f.key).toHaveBeenCalledOnce();
      f.controller.dispose();
    },
  );
});

describe('Web review retry uncertainty and cancelled projections', () => {
  it.each(
    (['course', 'schedule', 'delete'] as const).flatMap((target) =>
      ([false, true] as const).map((retrying) => [target, retrying] as const),
    ),
  )('preserves prior uncertainty for %s only when retrying=%s', async (target, retrying) => {
    const f = target === 'course' ? await createCourseFixture() : webCourseFixture();
    await tick();
    if (target === 'schedule') {
      await f.controller.loadCourse(COURSE_ID);
      f.controller.registerCourse(COURSE_ID);
    }
    if (target === 'delete') await f.controller.askDeleteSchedule(SCHEDULE_IDS[0]);
    const submit = () =>
      target === 'course'
        ? f.controller.saveCourse()
        : target === 'schedule'
          ? f.controller.saveSchedule()
          : f.controller.confirmDeletion();
    if (retrying) {
      f.store.nextMutation.push('lost-success');
      await submit();
    }
    const snapshot = f.controller.getSnapshot().operation.snapshot,
      rawCourse = f.controller.getSnapshot().courseDraft,
      rawSchedule = f.controller.getSnapshot().scheduleDraft;
    f.store.mutationDispatch = false;
    f.store.nextMutation.push({ kind: 'transport', reason: 'unavailable', outcomeUnknown: false });
    if (retrying) await f.controller.retryMutation();
    else await submit();
    expect(f.controller.getSnapshot().operation.phase).toBe(retrying ? 'unknown' : 'definite');
    expect(f.controller.getSnapshot().operation.snapshot).toBe(retrying ? snapshot : null);
    expect(f.controller.getSnapshot().courseDraft).toBe(rawCourse);
    expect(f.controller.getSnapshot().scheduleDraft).toBe(rawSchedule);
    expect(f.key).toHaveBeenCalledOnce();
    if (retrying) {
      await f.controller.saveCourse();
      await f.controller.saveSchedule();
      await f.controller.confirmDeletion();
      expect(f.key).toHaveBeenCalledOnce();
      expect(f.mutate).toHaveBeenCalledTimes(2);
      f.store.mutationDispatch = true;
      await f.controller.retryMutation();
      expect(f.mutate.mock.calls[2]![0]).toBe(snapshot);
      expect(f.controller.getSnapshot().operation.phase).toBe('saved');
    }
    f.controller.dispose();
  });

  it.each(
    (['course', 'schedule'] as const).flatMap((channel) =>
      ([false, true] as const).map((background) => [channel, background] as const),
    ),
  )(
    'settles aborted %s loading before home resumes, background=%s',
    async (channel, background) => {
      const f = webCourseFixture();
      await tick();
      const original = f.read.getMockImplementation()!;
      let release!: (value: Awaited<ReturnType<typeof f.read>>) => void;
      f.read.mockImplementation((request, signal) =>
        request.kind === channel
          ? new Promise((resolve) => {
              release = resolve;
            })
          : original(request, signal),
      );
      const reading =
        channel === 'course'
          ? f.controller.loadCourse(COURSE_ID)
          : f.controller.loadSchedule(SCHEDULE_IDS[0]);
      expect(f.controller.getSnapshot().reads[channel]).toBe('loading');
      f.controller.setContext(1, !background, false, true);
      expect(Object.values(f.controller.getSnapshot().reads)).not.toContain('loading');
      f.controller.setContext(1, true, true, true);
      await tick();
      release({ kind: 'success', value: channel === 'course' ? courseDetail() : scheduleDetail() });
      await reading;
      expect(Object.values(f.controller.getSnapshot().reads)).not.toContain('loading');
      expect(f.controller.getSnapshot().view.kind).toBe('home');
      f.controller.dispose();
    },
  );

  it.each(['course', 'schedule'] as const)(
    'evicts all known-missing %s projections even when home reads fail',
    async (target) => {
      const f = webCourseFixture();
      await tick();
      await f.controller.loadCourse(COURSE_ID);
      for (const id of SCHEDULE_IDS) await f.controller.loadSchedule(id);
      f.store.nextRead.set(target, featureProblem('COURSE_NOT_FOUND'));
      for (const channel of ['courses', 'schedules', 'calendar'] as const)
        f.store.nextRead.set(channel, featureProblem('COURSE_INTERNAL_ERROR'));
      if (target === 'course') await f.controller.loadCourse(COURSE_ID);
      else await f.controller.loadSchedule(SCHEDULE_IDS[0]);
      await f.controller.refreshHome();
      const state = f.controller.getSnapshot();
      expect(state.courses.some((row) => row.courseId === COURSE_ID)).toBe(false);
      expect(state.courseDetails[COURSE_ID]).toBeUndefined();
      expect(state.calendar).toBeNull();
      expect(
        Object.values(state.scheduleDetails).some((row) => row.course.courseId === COURSE_ID),
      ).toBe(false);
      expect(state.schedules.map((row) => row.scheduleId)).toEqual(
        target === 'course' ? [] : [SCHEDULE_IDS[1]],
      );
      expect(f.mutate).not.toHaveBeenCalled();
      f.controller.dispose();
    },
  );

  it.each(['course', 'schedule'] as const)(
    'rejects late home reads after exact %s 404',
    async (target) => {
      const f = webCourseFixture();
      await tick();
      await f.controller.loadCourse(COURSE_ID);
      for (const id of SCHEDULE_IDS) await f.controller.loadSchedule(id);
      const original = f.read.getMockImplementation()!;
      const releases: Array<() => void> = [];
      f.read.mockImplementation(async (request, signal) => {
        if (request.kind === target) return featureProblem('COURSE_NOT_FOUND');
        if (['courses', 'schedules', 'calendar'].includes(request.kind)) {
          const old = await original(request, signal);
          return new Promise((resolve) => {
            releases.push(() => resolve(old));
          });
        }
        return original(request, signal);
      });
      const refreshing = f.controller.refreshHome();
      await tick();
      expect(releases).toHaveLength(3);
      if (target === 'course') await f.controller.loadCourse(COURSE_ID);
      else await f.controller.loadSchedule(SCHEDULE_IDS[0]);
      releases.forEach((release) => release());
      await refreshing;
      expect(f.controller.getSnapshot().courseDetails[COURSE_ID]).toBeUndefined();
      expect(
        f.controller
          .getSnapshot()
          .schedules.some((row) =>
            target === 'course'
              ? row.course.courseId === COURSE_ID
              : row.scheduleId === SCHEDULE_IDS[0],
          ),
      ).toBe(false);
      expect(f.controller.getSnapshot().calendar).toBeNull();
      f.controller.dispose();
    },
  );
});

describe('Web confirmed aggregate and course-row freshness', () => {
  it.each([false, true])(
    'invalidates confirmed schedule-create aggregates with receipt replay=%s',
    async (replay) => {
      const f = webCourseFixture();
      await tick();
      await f.controller.loadCourse(COURSE_ID);
      await f.controller.loadSchedule(SCHEDULE_IDS[0]);
      f.controller.registerCourse(COURSE_ID);
      await tick();
      for (const kind of ['course', 'schedule', 'courses', 'schedules', 'calendar'] as const)
        f.store.nextRead.set(kind, featureProblem('COURSE_INTERNAL_ERROR'));
      if (replay) f.store.nextMutation.push('lost-success');
      await f.controller.saveSchedule();
      const snapshot = f.controller.getSnapshot().operation.snapshot;
      if (replay) {
        expect(f.controller.getSnapshot().operation.phase).toBe('unknown');
        await f.controller.retryMutation();
      }
      await tick();
      const state = f.controller.getSnapshot();
      expect(state.operation).toMatchObject({
        phase: 'saved',
        receipt: { action: 'CREATE_SCHEDULE' },
      });
      expect(state.scheduleDraft).toBeNull();
      expect(state.calendar).toBeNull();
      expect(state.schedules).toEqual([]);
      expect(state.courseDetails[COURSE_ID]).toBeUndefined();
      expect(state.courses.some((row) => row.courseId === COURSE_ID)).toBe(false);
      expect(
        Object.values(state.scheduleDetails).some((row) => row.course.courseId === COURSE_ID),
      ).toBe(false);
      expect(f.store.schedules).toHaveLength(3);
      expect(f.key).toHaveBeenCalledOnce();
      expect(f.mutate).toHaveBeenCalledTimes(replay ? 2 : 1);
      if (replay) expect(f.mutate.mock.calls[1]![0]).toBe(snapshot);
      f.store.nextRead.clear();
      await f.controller.refresh();
      expect(f.controller.getSnapshot().courses[0]?.linkedScheduleCount).toBe(3);
      expect(f.controller.getSnapshot().schedules).toHaveLength(3);
      expect(
        f.controller.getSnapshot().calendar?.days.find((day) => day.date === TODAY)?.scheduleCount,
      ).toBe(3);
      f.controller.dispose();
    },
  );

  it.each([false, true])(
    'clears cascade-deleted calendar counts with receipt replay=%s',
    async (replay) => {
      const f = webCourseFixture();
      await tick();
      await f.controller.askDeleteCourse(COURSE_ID);
      expect(
        f.controller.getSnapshot().calendar?.days.find((day) => day.date === TODAY)?.scheduleCount,
      ).toBe(2);
      for (const kind of ['courses', 'schedules', 'calendar'] as const)
        f.store.nextRead.set(kind, featureProblem('COURSE_INTERNAL_ERROR'));
      if (replay) f.store.nextMutation.push('lost-success');
      await f.controller.confirmDeletion();
      const snapshot = f.controller.getSnapshot().operation.snapshot;
      if (replay) {
        expect(f.controller.getSnapshot().operation.phase).toBe('unknown');
        await f.controller.retryMutation();
      }
      await tick();
      const state = f.controller.getSnapshot();
      expect(state.operation).toMatchObject({
        phase: 'saved',
        receipt: { action: 'DELETE_COURSE' },
      });
      expect(state.calendar).toBeNull();
      expect(state.schedules).toEqual([]);
      expect(state.courses).toEqual([]);
      expect(f.store.schedules).toEqual([]);
      expect(f.mutate).toHaveBeenCalledTimes(replay ? 2 : 1);
      if (replay) expect(f.mutate.mock.calls[1]![0]).toBe(snapshot);
      f.store.nextRead.clear();
      await f.controller.refreshHome();
      expect(
        f.controller.getSnapshot().calendar?.days.every((day) => day.scheduleCount === 0),
      ).toBe(true);
      f.controller.dispose();
    },
  );

  it.each([
    ['course', 'revision', 'exact-first', 'refresh'],
    ['schedule', 'revision', 'list-first', 'refresh'],
    ['course', 'count', 'list-first', 'refresh'],
    ['schedule', 'place', 'exact-first', 'refresh'],
    ['course', 'count', 'exact-first', 'append'],
    ['schedule', 'place', 'list-first', 'append'],
  ] as const)(
    'keeps the current course row from %s %s with %s %s',
    async (target, part, order, channel) => {
      const f = webCourseFixture();
      await tick();
      if (channel === 'append') {
        f.store.nextRead.set('courses', {
          kind: 'success',
          value: {
            schemaVersion: 'pinpop-saved-place-courses.v1',
            items: f.controller.getSnapshot().courses,
            page: { limit: 20, nextCursor: 'next' },
          },
        });
        await f.controller.refreshHome();
        f.store.nextRead.delete('courses');
      }
      const old = {
        kind: 'success' as const,
        value: {
          schemaVersion: 'pinpop-saved-place-courses.v1' as const,
          items: f.controller.getSnapshot().courses,
          page: { limit: 20, nextCursor: null },
        },
      };
      const original = f.read.getMockImplementation()!;
      let release!: (value: Awaited<ReturnType<typeof f.read>>) => void;
      f.read.mockImplementation((request, signal) =>
        request.kind === 'courses'
          ? new Promise((resolve) => {
              release = resolve;
            })
          : original(request, signal),
      );
      const loading =
        channel === 'refresh' ? f.controller.refreshHome() : f.controller.appendCourses();
      await tick();
      if (part === 'revision') f.store.course = courseDetail({ name: '수정된 코스', revision: 2 });
      else if (part === 'count') f.store.schedules = f.store.schedules.slice(0, 1);
      else
        f.store.course = courseDetail({
          canSchedule: false,
          stops: [
            { ordinal: 0, cardId: CARD_IDS[0], availability: 'REMOVED', place: null },
            courseDetail().stops[1]!,
          ],
        });
      const exact = () =>
        target === 'course'
          ? f.controller.loadCourse(COURSE_ID)
          : f.controller.loadSchedule(SCHEDULE_IDS[0]);
      if (order === 'list-first') {
        release(old);
        await loading;
        await exact();
      } else {
        await exact();
        release(old);
        await loading;
      }
      const row = f.controller.getSnapshot().courses.find((row) => row.courseId === COURSE_ID);
      expect(row).toMatchObject({
        name: part === 'revision' ? '수정된 코스' : '성수 코스',
        revision: part === 'revision' ? 2 : 1,
        stopCount: 2,
        hasRemovedStops: part === 'place',
        linkedScheduleCount: part === 'count' ? 1 : 2,
      });
      expect(f.mutate).not.toHaveBeenCalled();
      f.controller.dispose();
    },
  );

  it('preserves a newer equal-revision course-list count after an earlier exact GET', async () => {
    const f = webCourseFixture();
    await tick();
    const original = f.read.getMockImplementation()!;
    let release!: (value: Awaited<ReturnType<typeof f.read>>) => void;
    f.read.mockImplementation((request, signal) =>
      request.kind === 'course'
        ? new Promise((resolve) => {
            release = resolve;
          })
        : original(request, signal),
    );
    const loading = f.controller.loadCourse(COURSE_ID);
    f.store.schedules.push(scheduleDetail('19500000-0000-4000-8000-000000000023'));
    f.store.nextRead.set('schedules', featureProblem('COURSE_INTERNAL_ERROR'));
    await f.controller.refreshHome();
    expect(f.controller.getSnapshot().courses[0]?.linkedScheduleCount).toBe(3);
    release({ kind: 'success', value: courseDetail({ linkedScheduleCount: 2 }) });
    await loading;
    expect(f.controller.getSnapshot().courses[0]?.linkedScheduleCount).toBe(3);
    f.controller.dispose();
  });
});

describe('Web late exact date/time collection invariants', () => {
  it.each(['date', 'time'] as const)(
    're-filters and re-sorts selected-date rows after a late exact %s update',
    async (change) => {
      const f = webCourseFixture();
      await tick();
      f.store.schedules = [
        scheduleDetail(SCHEDULE_IDS[0], { startTime: '09:00' }),
        scheduleDetail(SCHEDULE_IDS[1], { startTime: '10:00' }),
      ];
      await f.controller.refreshHome();
      f.controller.openSchedule(SCHEDULE_IDS[0]);
      await tick();
      const current = scheduleDetail(SCHEDULE_IDS[0], {
        revision: 2,
        plannedForDate: change === 'date' ? '2026-10-05' : TODAY,
        startTime: '11:00',
      });
      const original = f.read.getMockImplementation()!;
      let release!: (value: Awaited<ReturnType<typeof f.read>>) => void;
      f.read.mockImplementation((request, signal) =>
        request.kind === 'schedule'
          ? new Promise((resolve) => {
              release = resolve;
            })
          : original(request, signal),
      );
      const refreshing = f.controller.refresh();
      await tick();
      expect(f.controller.getSnapshot().schedules.map((row) => row.scheduleId)).toEqual([
        ...SCHEDULE_IDS,
      ]);
      release({ kind: 'success', value: current });
      await refreshing;
      const state = f.controller.getSnapshot();
      expect(state.selectedDate).toBe(TODAY);
      expect(state.scheduleDetails[SCHEDULE_IDS[0]]).toMatchObject({
        revision: 2,
        plannedForDate: current.plannedForDate,
        startTime: '11:00',
      });
      expect(state.schedules.map((row) => row.scheduleId)).toEqual(
        change === 'date' ? [SCHEDULE_IDS[1]] : [SCHEDULE_IDS[1], SCHEDULE_IDS[0]],
      );
      expect(f.mutate).not.toHaveBeenCalled();
      f.controller.dispose();
    },
  );
});

describe('Web reconciled course-list ordering', () => {
  it.each(
    (['course', 'schedule'] as const).flatMap((target) =>
      [false, true].map((tie) => ({ target, tie })),
    ),
  )(
    'reorders after an exact $target projection and a late stale list; timestamp tie $tie',
    async ({ target, tie }) => {
      const f = webCourseFixture();
      await tick();
      f.store.schedules = [];
      const otherId = '19500000-0000-4000-8000-000000000000';
      const row = (courseId: string, name: string, revision: number, updatedAt: string) => ({
        courseId,
        name,
        revision,
        updatedAt,
        stopCount: 2,
        hasRemovedStops: false,
        linkedScheduleCount: 0,
        representativeThumbnail: null,
      });
      const old = {
        kind: 'success' as const,
        value: {
          schemaVersion: 'pinpop-saved-place-courses.v1' as const,
          items: [
            row(otherId, '다른 코스', 1, '2026-10-04T10:00:00.000000Z'),
            row(COURSE_ID, '수정 전 코스', 2, '2026-10-04T09:00:00.000000Z'),
          ],
          page: { limit: 20, nextCursor: 'next' },
        },
      };
      f.store.nextRead.set('courses', old);
      await f.controller.refreshHome();
      expect(f.controller.getSnapshot().courses.map((course) => course.courseId)).toEqual([
        otherId,
        COURSE_ID,
      ]);
      const original = f.read.getMockImplementation()!;
      let release!: (value: Awaited<ReturnType<typeof f.read>>) => void;
      f.read.mockImplementation((request, signal) =>
        request.kind === 'courses'
          ? new Promise((resolve) => {
              release = resolve;
            })
          : original(request, signal),
      );
      const loading = f.controller.refreshHome();
      await tick();
      f.store.course = courseDetail({
        revision: 3,
        name: '수정된 코스',
        updatedAt: tie ? '2026-10-04T10:00:00.000000Z' : '2026-10-04T11:00:00.000000Z',
      });
      if (target === 'course') await f.controller.loadCourse(COURSE_ID);
      else await f.controller.loadSchedule(SCHEDULE_IDS[0]);
      expect(f.controller.getSnapshot().courses.map((course) => course.courseId)).toEqual([
        COURSE_ID,
        otherId,
      ]);
      release(old);
      await loading;
      const state = f.controller.getSnapshot();
      expect(state.courses.map((course) => course.courseId)).toEqual([COURSE_ID, otherId]);
      expect(state.courses[0]).toMatchObject({
        revision: 3,
        name: '수정된 코스',
        updatedAt: f.store.course.updatedAt,
      });
      expect(state.courseCursor).toBe('next');
      expect(f.mutate).not.toHaveBeenCalled();
      f.controller.dispose();
    },
  );
});
