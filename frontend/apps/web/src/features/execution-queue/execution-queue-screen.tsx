'use client';

import { useEffect, useId, useRef, useState, type ReactNode } from 'react';
import Image from 'next/image';
import { savedPlaceCourseWeekDates } from '@pinpop/shared/saved-place-course';
import type { WebCourseDetail, WebCourseStop, WebScheduleDetail } from '../auth';
import { SAVED_PLACE_LIBRARY_QUERY_CATEGORIES } from '@pinpop/shared/saved-place-library-ux';
import { usePrimaryNavigationHidden } from '../../components/layout/primary-navigation-presentation';
import { DotoLinkLogo, FeatureHeader } from '../../components/layout/feature-header';
import { Button } from '../../components/ui';
import {
  webCourseToday,
  webCourseWeekStart,
  type CourseDraft,
  type CourseView,
} from './course-controller';
import { useWebCourseFlow, type WebCourseFlow } from './use-web-course-flow';
import squirrel from './assets/create-course-squirrel.webp';
import chevron from './assets/chevron-right.png';
import reorder from './assets/chevrons-up-down.png';
import edit from './assets/edit.png';
import check from './assets/check.png';
import search from './assets/search.png';
import s from './course-flow.module.css';

const icons = { chevron, reorder, edit, check, search };
const categories = {
  ALL: '전체',
  CAFE: '카페',
  FOOD: '맛집',
  EXHIBITION: '전시',
  POPUP: '팝업',
} as const;
const weekLabels = ['월', '화', '수', '목', '금', '토', '일'];
const dateLabel = (date: string) =>
  new Intl.DateTimeFormat('ko-KR', {
    timeZone: 'Asia/Seoul',
    month: 'long',
    day: 'numeric',
    weekday: 'long',
  }).format(new Date(date + 'T12:00:00+09:00'));
function Icon({
  name,
  reverse = false,
}: Readonly<{ name: keyof typeof icons; reverse?: boolean }>) {
  return (
    <Image
      src={icons[name]}
      width={name === 'check' ? 18 : 24}
      height={name === 'check' ? 18 : 24}
      alt=""
      aria-hidden="true"
      className={reverse ? s.reverse : undefined}
      unoptimized
    />
  );
}
function Thumbnail({
  url,
  removed = false,
  size = 44,
}: Readonly<{ url: string | null; removed?: boolean; size?: number }>) {
  const [failed, setFailed] = useState<string | null>(null);
  return (
    <span className={s.thumbnail} style={{ width: size, height: size }} aria-hidden="true">
      {url !== null && url !== failed && !removed ? (
        <Image
          src={url}
          width={size}
          height={size}
          unoptimized
          alt=""
          onError={() => setFailed(url)}
        />
      ) : removed ? (
        <span>삭제</span>
      ) : (
        <Image
          src="/branding/dotolink-logo.png"
          width={size - 8}
          height={size - 8}
          unoptimized
          alt=""
          className={s.fallback}
        />
      )}
    </span>
  );
}
export function CourseStopList({
  stops,
  compact = false,
}: Readonly<{ stops: readonly WebCourseStop[]; compact?: boolean }>) {
  return (
    <ol className={compact ? s.previewList : s.stopList}>
      {stops.map((stop) => (
        <li key={stop.cardId} className={compact ? s.previewRow : s.stopRow}>
          <span className={s.ordinal}>{String(stop.ordinal + 1).padStart(2, '0')}</span>
          <Thumbnail
            url={stop.availability === 'ACTIVE' ? (stop.place.thumbnail?.url ?? null) : null}
            removed={stop.availability === 'REMOVED'}
          />
          <div className={s.grow}>
            <p className={s.placeTitle}>
              {stop.availability === 'REMOVED'
                ? '삭제된 장소'
                : 'name' in stop.place
                  ? stop.place.name
                  : stop.place.displayName}
            </p>
            <p className={s.meta}>
              {stop.availability === 'REMOVED'
                ? '코스 편집에서 교체하거나 제거할 수 있어요.'
                : (('roadAddress' in stop.place
                    ? (stop.place.roadAddress ?? stop.place.lotAddress)
                    : stop.place.address.displayLabel) ?? '주소 정보 없음')}
            </p>
            {stop.availability === 'ACTIVE' &&
            'primarySource' in stop.place &&
            stop.place.primarySource?.platform === 'TIKTOK' ? (
              <p className={s.meta}>TikTok</p>
            ) : null}
          </div>
        </li>
      ))}
    </ol>
  );
}
export function CourseScheduleCard({
  schedule,
  onOpen,
  onEdit,
  disabled,
}: Readonly<{
  schedule: WebScheduleDetail;
  onOpen: () => void;
  onEdit: () => void;
  disabled: boolean;
}>) {
  return (
    <article className={s.card} data-schedule-id={schedule.scheduleId}>
      <div className={s.row}>
        <button
          type="button"
          className={s.cardHeading}
          disabled={disabled}
          onClick={onOpen}
          aria-label={
            schedule.course.name +
            ', ' +
            (schedule.startTime ?? '시간 미정') +
            ', ' +
            schedule.course.stops.length +
            '곳'
          }
        >
          <h3 className={s.cardTitle}>{schedule.course.name}</h3>
          <p className={s.meta}>
            {schedule.startTime ?? '시간 미정'} · {schedule.course.stops.length}곳
          </p>
        </button>
        <button
          type="button"
          className={s.iconButton}
          disabled={disabled}
          onClick={onEdit}
          aria-label={schedule.course.name + ' 코스 이름·순서 편집'}
        >
          <Icon name="edit" />
        </button>
      </div>
      <CourseStopList stops={schedule.course.stops.slice(0, 3)} compact />
      <button type="button" className={s.detailAction} disabled={disabled} onClick={onOpen}>
        <span>
          동선 상세 보기
          {schedule.course.stops.length > 3 ? ' · ' + schedule.course.stops.length + '곳' : ''}
        </span>
        <Icon name="chevron" />
      </button>
    </article>
  );
}

function CourseDialog({
  title,
  onClose,
  children,
  footer,
}: Readonly<{ title: string; onClose: () => void; children: ReactNode; footer: ReactNode }>) {
  const ref = useRef<HTMLDialogElement>(null),
    titleId = useId();
  useEffect(() => {
    const dialog = ref.current;
    if (dialog === null) return;
    const trigger = document.activeElement;
    dialog.showModal();
    dialog.querySelector<HTMLHeadingElement>('h2')?.focus();
    return () => {
      dialog.close();
      if (trigger instanceof HTMLElement && trigger.isConnected)
        trigger.focus({ preventScroll: true });
    };
  }, []);
  return (
    <dialog
      ref={ref}
      className={s.dialog}
      aria-labelledby={titleId}
      onKeyDown={(event) => {
        if (event.key !== 'Tab') return;
        const dialog = event.currentTarget;
        const targets = Array.from(
          dialog.querySelectorAll<HTMLElement>(
            'button:not([disabled]), [href], input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])',
          ),
        ).filter((target) => target.getClientRects().length > 0);
        const first = targets[0],
          last = targets.at(-1);
        if (first === undefined || last === undefined) {
          event.preventDefault();
          dialog.querySelector<HTMLHeadingElement>('h2')?.focus();
        } else if (
          event.shiftKey &&
          (document.activeElement === first ||
            document.activeElement === dialog.querySelector('h2'))
        ) {
          event.preventDefault();
          last.focus();
        } else if (!event.shiftKey && document.activeElement === last) {
          event.preventDefault();
          first.focus();
        }
      }}
      onCancel={(event) => {
        event.preventDefault();
        onClose();
      }}
    >
      <h2 id={titleId} className={s.dialogTitle} tabIndex={-1}>
        {title}
      </h2>
      <div className={s.dialogScroll}>{children}</div>
      <div className={s.dialogFooter}>{footer}</div>
    </dialog>
  );
}

export function ExecutionQueueScreen() {
  const flow = useWebCourseFlow();
  return <CourseScheduleScreen flow={flow} />;
}

export function CourseScheduleScreen({ flow }: Readonly<{ flow: WebCourseFlow }>) {
  const { controller, state, available } = flow;
  const titleRef = useRef<HTMLDivElement>(null);
  const [today, setToday] = useState(() => webCourseToday(Date.now()));
  useEffect(() => {
    const update = () => setToday(webCourseToday(Date.now()));
    window.addEventListener('focus', update);
    return () => window.removeEventListener('focus', update);
  }, []);
  const [move, setMove] = useState<Readonly<{
    owner: number;
    cardId: string;
    draft: CourseDraft;
  }> | null>(null);
  const [confirmation, setConfirmation] = useState<Readonly<{
    owner: number;
    pending: boolean;
    accept: () => void;
  }> | null>(null);
  usePrimaryNavigationHidden(state.view.kind !== 'home' || state.operation.phase === 'unknown');
  const courseDraft = state.courseDraft,
    dateDraft = state.scheduleDraft;
  const locked = controller.isLocked() || !available;
  const editing =
    state.view.kind === 'date' ? dateDraft?.scheduleId != null : courseDraft?.courseId != null;
  const title =
    state.view.kind === 'home'
      ? '일정'
      : state.view.kind === 'places' || state.view.kind === 'order'
        ? editing
          ? '내 코스 편집'
          : '내 코스 만들기'
        : state.view.kind === 'date'
          ? editing
            ? '일정 편집'
            : '일정에 담기'
          : state.view.kind === 'course'
            ? '내 코스'
            : '내 일정';
  const requestDiscard = (accept: () => void) =>
    setConfirmation({ owner: state.ownerGeneration, pending: false, accept });
  const back = () => {
    setMove(null);
    const kind = controller.backKind();
    if (kind === 'discard') requestDiscard(() => controller.discardAndReturn());
    else if (kind === 'pending')
      setConfirmation({
        owner: state.ownerGeneration,
        pending: true,
        accept: () => controller.returnFromOperation(),
      });
    else controller.back();
  };
  const viewIdentity = (view: CourseView) =>
    view.kind === 'course' ? view.courseId : view.kind === 'schedule' ? view.scheduleId : view.kind;
  const identity = viewIdentity(state.view);
  useEffect(() => {
    titleRef.current?.focus({ preventScroll: true });
  }, [identity, title]);
  const moving =
    move?.owner === state.ownerGeneration &&
    move.draft === courseDraft &&
    state.view.kind === 'order' &&
    !locked
      ? move.cardId
      : null;
  const confirming = confirmation?.owner === state.ownerGeneration ? confirmation : null;
  const currentCourse = courseDraft?.courseId
    ? state.courseDetails[courseDraft.courseId]
    : dateDraft?.scheduleId === null
      ? state.courseDetails[dateDraft.courseId]
      : undefined;
  const currentSchedule = dateDraft?.scheduleId
    ? state.scheduleDetails[dateDraft.scheduleId]
    : undefined;
  const hasNotice =
    state.operation.phase === 'preparing' ||
    state.operation.phase === 'pending' ||
    state.operation.message !== null ||
    state.readMessage !== null ||
    state.operation.conflict;
  const notice = (
    <div className={s.stack}>
      {['preparing', 'pending'].includes(state.operation.phase) ? (
        <aside className={s.notice} role="status">
          <p>저장 처리 중이에요.</p>
          <Button variant="secondary" onClick={() => controller.returnFromOperation()}>
            돌아가기
          </Button>
        </aside>
      ) : null}
      {state.operation.message !== null ? (
        <aside className={state.operation.phase === 'unknown' ? s.warning : s.notice} role="status">
          <p>{state.operation.message}</p>
          {state.operation.phase === 'unknown' && state.view.kind !== 'home' ? (
            <Button variant="secondary" onClick={() => controller.returnFromOperation()}>
              돌아가기
            </Button>
          ) : null}
        </aside>
      ) : null}
      {state.readMessage !== null ? (
        <aside className={s.notice} role="status">
          <p>
            {state.operation.phase === 'saved'
              ? '저장·삭제는 완료됐어요. 최신 정보만 다시 불러와주세요.'
              : state.readMessage}
          </p>
          <Button
            variant="secondary"
            disabled={!available}
            onClick={() => void controller.refresh()}
          >
            조회 다시 시도
          </Button>
        </aside>
      ) : null}
      {state.operation.conflict && currentCourse !== undefined && state.reads.course === 'ready' ? (
        <aside className={s.notice}>
          <p className={s.label}>현재 저장된 코스</p>
          <p>{currentCourse.name}</p>
          <CourseStopList stops={currentCourse.stops} />
        </aside>
      ) : null}
      {state.operation.conflict &&
      currentSchedule !== undefined &&
      state.reads.schedule === 'ready' ? (
        <aside className={s.notice}>
          <p className={s.label}>현재 저장된 일정</p>
          <p>
            {currentSchedule.plannedForDate} · {currentSchedule.startTime ?? '시간 미정'}
          </p>
        </aside>
      ) : null}
    </div>
  );
  let primary: ReactNode = null,
    content: ReactNode = null;
  const summary = (course: WebCourseDetail) => (
    <section className={s.summary}>
      <Thumbnail
        size={64}
        url={
          course.stops.find(
            (stop) => stop.availability === 'ACTIVE' && stop.place.thumbnail !== null,
          )?.place?.thumbnail?.url ?? null
        }
      />
      <div className={s.grow}>
        <h2 className={s.cardTitle}>{course.name}</h2>
        <p className={s.meta}>
          {course.stops.length}곳 · 연결 일정 {course.linkedScheduleCount}개
        </p>
      </div>
    </section>
  );
  const courseContent = (course: WebCourseDetail, scheduleId: string | null) => {
    if (scheduleId === null && course.canSchedule)
      primary = (
        <Button
          size="lg"
          disabled={locked}
          onClick={() => controller.registerCourse(course.courseId)}
        >
          이 코스로 일정 만들기
        </Button>
      );
    return (
      <div className={s.stack}>
        {scheduleId === null ? (
          <div>
            <h2 className={s.title}>{course.name}</h2>
            <p className={s.meta}>
              {course.stops.length}곳 · 연결 일정 {course.linkedScheduleCount}개
            </p>
          </div>
        ) : (
          summary(course)
        )}
        <Button
          variant="secondary"
          aria-label="코스 이름·순서 편집"
          disabled={locked}
          onClick={() => controller.editCourse(course.courseId, scheduleId)}
        >
          코스 이름·순서 수정
        </Button>
        <CourseStopList stops={course.stops} />
        <p className={s.info}>이 코스를 사용하는 모든 일정에 변경이 반영돼요.</p>
        {scheduleId === null ? (
          <>
            {!course.canSchedule ? (
              <p className={s.info}>삭제된 장소를 교체하거나 제거한 뒤 등록해주세요.</p>
            ) : null}
            <Button
              variant="tertiary"
              disabled={locked || state.reads.course === 'loading'}
              onClick={() => void controller.askDeleteCourse(course.courseId)}
            >
              코스 삭제
            </Button>
          </>
        ) : null}
      </div>
    );
  };
  if (state.view.kind === 'home') {
    const weekStart = webCourseWeekStart(state.selectedDate),
      dates = savedPlaceCourseWeekDates(weekStart);
    content = (
      <div className={s.homeStack}>
        {courseDraft !== null || dateDraft !== null ? (
          <Button variant="secondary" onClick={() => controller.resumeDraft()}>
            작성 이어가기
          </Button>
        ) : null}
        <button
          type="button"
          className={s.createBanner}
          aria-label="나만의 일정 만들기"
          disabled={locked || courseDraft !== null || dateDraft !== null}
          onClick={() => controller.createCourse()}
        >
          <Image src={squirrel} width={48} height={48} unoptimized alt="" className={s.squirrel} />
          <span className={s.grow}>
            <strong className={s.placeTitle}>나만의 일정 만들기</strong>
            <span className={s.meta}>저장한 장소로 나만의 코스를 만들어요.</span>
          </span>
          <Icon name="chevron" />
        </button>
        <div className={s.tabs} role="group" aria-label="일정 보기">
          {(['calendar', 'courses'] as const).map((tab) => (
            <button
              type="button"
              key={tab}
              aria-pressed={state.tab === tab}
              onClick={() => controller.setTab(tab)}
            >
              {tab === 'calendar' ? '달력' : '내 코스'}
            </button>
          ))}
        </div>
        {state.tab === 'calendar' ? (
          <>
            <div className={s.row}>
              <h2 className={s.month}>
                {Number(state.selectedDate.slice(0, 4))}년 {Number(state.selectedDate.slice(5, 7))}
                월
              </h2>
              <button
                type="button"
                className={s.today}
                aria-label="오늘로 돌아가기"
                onClick={() => controller.today()}
              >
                오늘
              </button>
              <button
                type="button"
                className={s.iconButton}
                aria-label="이전 주"
                onClick={() => controller.shiftWeek(-7)}
              >
                <Icon name="chevron" reverse />
              </button>
              <button
                type="button"
                className={s.iconButton}
                aria-label="다음 주"
                onClick={() => controller.shiftWeek(7)}
              >
                <Icon name="chevron" />
              </button>
            </div>
            <div className={s.week} aria-label="월요일부터 시작하는 주간 달력">
              {dates.map((date, index) => {
                const count =
                  state.calendar?.weekStart === weekStart
                    ? state.calendar.days[index]?.scheduleCount
                    : undefined;
                return (
                  <button
                    type="button"
                    key={date}
                    aria-label={date + ', 일정 ' + (count === undefined ? '확인 중' : count + '개')}
                    aria-pressed={date === state.selectedDate}
                    onClick={() => controller.selectDate(date)}
                  >
                    <span className={s.meta}>{weekLabels[index]}</span>
                    <strong>{Number(date.slice(8))}</strong>
                    <span className={s.meta}>{count ?? '—'}</span>
                  </button>
                );
              })}
            </div>
            <h2 className={s.placeTitle}>
              {dateLabel(state.selectedDate)} · 일정{' '}
              {state.calendar?.days.find((day) => day.date === state.selectedDate)?.scheduleCount ??
                '확인 중'}
              개
            </h2>
            {state.schedules.map((schedule) => (
              <CourseScheduleCard
                key={schedule.scheduleId}
                schedule={schedule}
                disabled={locked}
                onOpen={() => controller.openSchedule(schedule.scheduleId)}
                onEdit={() => void controller.editCourseFromSchedule(schedule.scheduleId)}
              />
            ))}
            {state.reads.schedules === 'ready' && state.schedules.length === 0 ? (
              <div className={s.empty}>
                <Image
                  src="/branding/dotolink-logo.png"
                  width={80}
                  height={27}
                  alt=""
                  unoptimized
                />
                <h3>아직 일정이 없어요</h3>
                <p className={s.meta}>저장한 장소로 나만의 코스를 만들어보세요.</p>
              </div>
            ) : null}
            {state.scheduleCursor !== null ? (
              <Button
                variant="secondary"
                disabled={state.reads.schedules === 'loading'}
                onClick={() => void controller.appendSchedules()}
              >
                일정 더 보기
              </Button>
            ) : null}
          </>
        ) : (
          <>
            {state.courses.map((course) => (
              <button
                type="button"
                key={course.courseId}
                className={s.courseRow}
                disabled={locked}
                onClick={() => controller.openCourse(course.courseId)}
              >
                <Thumbnail size={64} url={course.representativeThumbnail?.url ?? null} />
                {'representativeSource' in course &&
                  course.representativeSource?.platform === 'TIKTOK' && (
                    <span className={s.meta}>TikTok</span>
                  )}
                <span className={s.grow}>
                  <strong className={s.cardTitle}>{course.name}</strong>
                  <span className={s.meta}>
                    {course.stopCount}곳 · 연결 일정 {course.linkedScheduleCount}개
                  </span>
                  {course.hasRemovedStops ? <span className={s.meta}>삭제된 장소 포함</span> : null}
                </span>
                <Icon name="chevron" />
              </button>
            ))}
            {state.reads.courses === 'ready' && state.courses.length === 0 ? (
              <aside className={s.notice}>
                <p>보관한 코스가 없어요.</p>
                <Button disabled={locked} onClick={() => controller.createCourse()}>
                  저장한 장소로 코스 만들기
                </Button>
              </aside>
            ) : null}
            {state.courseCursor !== null ? (
              <Button
                variant="secondary"
                disabled={state.reads.courses === 'loading'}
                onClick={() => void controller.appendCourses()}
              >
                코스 더 보기
              </Button>
            ) : null}
            <p className={s.info}>코스를 수정하면 연결된 일정도 함께 바뀌어요.</p>
          </>
        )}
      </div>
    );
  } else if (state.view.kind === 'places' && courseDraft !== null) {
    primary = (
      <Button
        size="lg"
        disabled={locked || courseDraft.cardIds.length === 0}
        aria-label="방문 순서 정하기"
        onClick={() => controller.showOrder()}
      >
        선택한 {courseDraft.cardIds.length}곳으로 순서 정하기
      </Button>
    );
    content = (
      <div className={s.homeStack}>
        <div>
          <p className={s.label}>장소 선택 1 / 2</p>
          <h2 className={s.title}>가고 싶은 장소를 골라요</h2>
          <p className={s.meta}>내 저장 장소에서 1~10곳을 선택해요.</p>
        </div>
        {hasNotice ? notice : null}
        <form
          className={s.search}
          onSubmit={(event) => {
            event.preventDefault();
            void controller.loadLibrary();
          }}
        >
          <Icon name="search" />
          <input
            aria-label="저장 장소 이름 검색"
            disabled={locked}
            value={state.search}
            placeholder="저장 장소 이름 검색"
            onChange={(event) => controller.setSearch(event.target.value)}
          />
          <Button type="submit" variant="tertiary" disabled={locked}>
            검색
          </Button>
        </form>
        <div className={s.filters} role="group" aria-label="저장 장소 분류">
          {SAVED_PLACE_LIBRARY_QUERY_CATEGORIES.map((category) => (
            <button
              type="button"
              key={category}
              disabled={locked}
              aria-pressed={state.category === category}
              onClick={() => controller.setCategory(category)}
            >
              {categories[category]}
            </button>
          ))}
        </div>
        {courseDraft.cardIds.length ? (
          <div className={s.chips}>
            {courseDraft.cardIds.map((id) => (
              <button
                type="button"
                key={id}
                disabled={locked}
                aria-label={(state.previews[id]?.displayName ?? '선택한 장소') + ' 선택 해제'}
                onClick={() => controller.togglePlace(id)}
              >
                {state.previews[id]?.displayName ?? '선택한 장소'} ×
              </button>
            ))}
          </div>
        ) : null}
        {state.library.map((item) => {
          const selected = courseDraft.cardIds.includes(item.cardId);
          return (
            <button
              type="button"
              key={item.cardId}
              className={s.pickerRow}
              aria-pressed={selected}
              disabled={locked || (!selected && courseDraft.cardIds.length >= 10)}
              onClick={() => controller.togglePlace(item.cardId)}
            >
              <Thumbnail size={56} url={item.thumbnail?.url ?? null} />
              <span className={s.grow}>
                <strong className={s.placeTitle}>{item.displayName}</strong>
                <span className={s.meta}>{item.address.displayLabel ?? '주소 정보 없음'}</span>
              </span>
              <span className={s.checkbox} aria-hidden="true">
                {selected ? <Icon name="check" /> : null}
              </span>
            </button>
          );
        })}
        {state.reads.library === 'ready' && state.library.length === 0 ? (
          <p className={s.meta}>조건에 맞는 저장 장소가 없어요.</p>
        ) : null}
        {state.libraryCursor !== null ? (
          <Button
            variant="secondary"
            disabled={state.reads.library === 'loading'}
            onClick={() => void controller.loadLibrary(true)}
          >
            저장 장소 더 보기
          </Button>
        ) : null}
      </div>
    );
  } else if (state.view.kind === 'order' && courseDraft !== null) {
    primary = (
      <Button
        size="lg"
        disabled={
          locked ||
          courseDraft.cardIds.length === 0 ||
          (state.operation.conflict &&
            courseDraft.courseId !== null &&
            state.reads.course !== 'ready')
        }
        onClick={() => void controller.saveCourse()}
      >
        {state.operation.phase === 'definite' || state.operation.conflict
          ? '확인하고 다시 저장'
          : '이 코스 저장하기'}
      </Button>
    );
    content = (
      <div className={s.homeStack}>
        <div>
          <p className={s.label}>코스 편집 2 / 2</p>
          <h2 className={s.title}>
            {state.operation.phase === 'unknown'
              ? '작성한 내용은 그대로예요'
              : '방문 순서를 정해요'}
          </h2>
          <p className={s.meta}>옮길 위치를 선택해 방문 순서를 바꿔요.</p>
        </div>
        {hasNotice ? notice : null}
        <label className={s.field}>
          코스 이름
          <input
            disabled={locked}
            value={courseDraft.name}
            maxLength={160}
            placeholder="나만의 코스 이름"
            onChange={(event) => controller.setCourseName(event.target.value)}
          />
        </label>
        <div className={s.row}>
          <h3 className={s.month}>선택한 장소 · {courseDraft.cardIds.length}곳</h3>
          {state.operation.phase !== 'unknown' ? (
            <Button variant="tertiary" disabled={locked} onClick={() => controller.showPlaces()}>
              다시 선택
            </Button>
          ) : null}
        </div>
        <ol className={s.orderList}>
          {courseDraft.cardIds.map((id, index) => {
            const place = state.previews[id];
            return (
              <li key={id} className={s.orderRow} data-card-id={id}>
                <span className={s.ordinal}>{String(index + 1).padStart(2, '0')}</span>
                <Thumbnail url={place?.thumbnail ?? null} removed={place?.removed} />
                <div className={s.grow}>
                  <p className={s.placeTitle}>{place?.displayName ?? '선택한 장소'}</p>
                  {state.operation.phase === 'unknown' ? (
                    <p className={s.meta}>
                      {place?.removed ? '삭제된 장소' : (place?.address ?? '주소 정보 없음')}
                    </p>
                  ) : null}
                </div>
                {state.operation.phase !== 'unknown' ? (
                  <button
                    type="button"
                    className={s.iconButton}
                    disabled={locked}
                    aria-label={index + 1 + '번째 장소 이동'}
                    onClick={() =>
                      setMove({ owner: state.ownerGeneration, cardId: id, draft: courseDraft })
                    }
                  >
                    <Icon name="reorder" />
                  </button>
                ) : null}
              </li>
            );
          })}
        </ol>
        <p className={s.info}>
          {courseDraft.courseId === null
            ? '저장한 코스는 여러 일정에 담을 수 있어요.'
            : '이 코스를 사용하는 모든 일정에 변경이 반영돼요.'}
        </p>
      </div>
    );
  } else if (state.view.kind === 'date' && dateDraft !== null) {
    const course = state.courseDetails[dateDraft.courseId];
    primary = (
      <Button
        size="lg"
        disabled={
          locked ||
          course === undefined ||
          (dateDraft.scheduleId === null && !course.canSchedule) ||
          (state.operation.conflict &&
            state.reads[dateDraft.scheduleId === null ? 'course' : 'schedule'] !== 'ready')
        }
        onClick={() => void controller.saveSchedule()}
      >
        {state.operation.phase === 'definite' || state.operation.conflict
          ? '확인하고 다시 저장'
          : dateDraft.scheduleId === null
            ? '일정 등록'
            : '변경 저장'}
      </Button>
    );
    content = (
      <div className={s.stack}>
        <h2 className={s.title}>
          {dateDraft.scheduleId === null ? '언제 떠나볼까요?' : '날짜와 시간을 바꿔요'}
        </h2>
        {hasNotice ? notice : null}
        {course !== undefined ? summary(course) : <p>저장한 코스</p>}
        <p className={s.info}>
          {dateDraft.scheduleId === null
            ? '날짜를 정하고 일정에 담아요. 시작 시간은 선택이에요.'
            : '이 일정의 날짜와 시간만 변경돼요.'}
        </p>
        <label className={s.field}>
          날짜 · 필수
          <input
            type="date"
            aria-label="일정 날짜"
            min={today}
            value={dateDraft.plannedForDate}
            disabled={locked}
            onChange={(event) => controller.setScheduleDate(event.target.value)}
          />
        </label>
        <p className={s.meta}>오늘 이후 날짜로 등록해주세요.</p>
        <Button
          variant="secondary"
          disabled={locked}
          onClick={() => controller.setScheduleDate(webCourseToday(Date.now()))}
        >
          오늘 날짜로
        </Button>
        <label className={s.field}>
          시작 시간 · 선택
          <input
            type="time"
            step={60}
            aria-label="시작 시간 (선택)"
            value={dateDraft.startTime ?? ''}
            disabled={locked}
            onChange={(event) => controller.setScheduleTime(event.target.value || null)}
          />
        </label>
        <p className={s.meta}>
          {dateDraft.startTime === null
            ? '입력하지 않으면 시간 미정으로 저장돼요.'
            : '분 단위로 기록해요.'}
        </p>
        {dateDraft.startTime !== null ? (
          <Button
            variant="tertiary"
            disabled={locked}
            onClick={() => controller.setScheduleTime(null)}
          >
            시간 선택 해제
          </Button>
        ) : null}
        {course !== undefined && !course.canSchedule && dateDraft.scheduleId === null ? (
          <>
            <p className={s.info}>삭제된 장소를 교체하거나 제거한 뒤 등록해주세요.</p>
            <Button
              variant="secondary"
              disabled={locked}
              onClick={() => {
                const accept = () => {
                  controller.discardAndReturn();
                  controller.editCourse(course.courseId);
                };
                if (controller.hasUnsavedChanges()) requestDiscard(accept);
                else accept();
              }}
            >
              코스 편집으로 돌아가기
            </Button>
          </>
        ) : null}
        {dateDraft.scheduleId === null ? (
          <Button variant="tertiary" disabled={locked} onClick={back}>
            날짜는 나중에 정할게요
          </Button>
        ) : null}
      </div>
    );
  } else if (state.view.kind === 'course') {
    const course = state.courseDetails[state.view.courseId];
    content =
      course === undefined ? (
        <p className={s.meta}>코스 정보를 확인해주세요.</p>
      ) : (
        courseContent(course, null)
      );
  } else if (state.view.kind === 'schedule') {
    const schedule = state.scheduleDetails[state.view.scheduleId];
    if (schedule !== undefined) {
      content = (
        <div className={s.stack}>
          <div>
            <h2 className={s.title}>{dateLabel(schedule.plannedForDate)}</h2>
            <p className={s.meta}>{schedule.startTime ?? '시간 미정'}</p>
          </div>
          {courseContent(schedule.course, schedule.scheduleId)}
          <p className={s.info}>이 일정의 날짜와 시간만 변경돼요.</p>
          <Button
            variant="tertiary"
            disabled={locked || state.reads.schedule === 'loading'}
            onClick={() => void controller.askDeleteSchedule(schedule.scheduleId)}
          >
            이 일정 삭제
          </Button>
        </div>
      );
      primary = (
        <Button
          size="lg"
          disabled={locked}
          onClick={() => controller.editSchedule(schedule.scheduleId)}
        >
          날짜·시간 편집
        </Button>
      );
    } else content = <p className={s.meta}>일정 정보를 확인해주세요.</p>;
  }
  if (state.operation.phase === 'unknown')
    primary = (
      <Button size="lg" disabled={!available} onClick={() => void controller.retryMutation()}>
        같은 요청으로 다시 시도
      </Button>
    );
  const formNotice = ['places', 'order', 'date'].includes(state.view.kind);
  return (
    <main id="main-content" className={s.screen} data-course-view={state.view.kind}>
      <FeatureHeader
        title={title}
        leading={
          state.view.kind === 'home' ? (
            <DotoLinkLogo />
          ) : (
            <button type="button" className={s.iconButton} aria-label="뒤로" onClick={back}>
              <Icon name="chevron" reverse />
            </button>
          )
        }
      />
      <div className={s.content}>
        <div ref={titleRef} className="sr-only" tabIndex={-1}>
          {title}
        </div>
        {hasNotice && !formNotice ? notice : null}
        {Object.values(state.reads).includes('loading') ? (
          <p className="sr-only" role="status">
            최신 정보 조회 중
          </p>
        ) : null}
        {content}
      </div>
      {primary !== null ? <div className={s.stickyAction}>{primary}</div> : null}
      {moving !== null && courseDraft !== null ? (
        <CourseDialog
          title="옮길 위치를 선택해주세요"
          onClose={() => setMove(null)}
          footer={
            <Button variant="secondary" onClick={() => setMove(null)}>
              이동 취소
            </Button>
          }
        >
          <div className={s.positions}>
            {courseDraft.cardIds.map((_, index) => (
              <Button
                key={index}
                variant="secondary"
                onClick={() => {
                  controller.movePlace(moving, index);
                  setMove(null);
                }}
              >
                {index + 1}번째로 이동
              </Button>
            ))}
          </div>
        </CourseDialog>
      ) : null}
      {state.deletion !== null ? (
        <CourseDialog
          title={state.deletion.kind === 'course' ? '코스를 삭제할까요?' : '이 일정을 삭제할까요?'}
          onClose={() => controller.cancelDeletion()}
          footer={
            <>
              <Button variant="secondary" onClick={() => controller.cancelDeletion()}>
                취소
              </Button>
              <Button onClick={() => void controller.confirmDeletion()}>삭제하기</Button>
            </>
          }
        >
          <p>
            {state.deletion.kind === 'course'
              ? '연결된 일정 ' + state.deletion.count + '개도 모두 삭제돼요.'
              : '선택한 일정만 삭제돼요. 코스와 다른 일정은 그대로 남아요.'}
          </p>
        </CourseDialog>
      ) : null}
      {confirming !== null ? (
        <CourseDialog
          title={confirming.pending ? '처리 중인 요청이 있어요' : '작성 내용을 버릴까요?'}
          onClose={() => setConfirmation(null)}
          footer={
            <>
              <Button variant="secondary" onClick={() => setConfirmation(null)}>
                {confirming.pending ? '머무르기' : '계속 작성'}
              </Button>
              <Button
                onClick={() => {
                  confirming.accept();
                  setConfirmation(null);
                }}
              >
                {confirming.pending ? '돌아가기' : '버리고 돌아가기'}
              </Button>
            </>
          }
        >
          <p>
            {confirming.pending
              ? '돌아가도 작성 내용과 같은 요청으로 재시도할 수 있는 상태를 보관해요.'
              : '저장하지 않은 내용이 사라져요.'}
          </p>
        </CourseDialog>
      ) : null}
    </main>
  );
}
