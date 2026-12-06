import { DayItineraryScreen } from './day-itinerary-screen';
import { FeedbackModal as Modal, FeedbackPanel } from '../../components/ui/feedback-modal';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import type {ClientCourseDetail, ClientCourseStop, ClientScheduleDetail} from '@pinpop/shared';
import { usePageBack, type PageNavigation, type PageStackComponent } from '../../components/layout/page-navigation';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import {
  AccessibilityInfo, ActivityIndicator, Alert, BackHandler, findNodeHandle, Image,
  InteractionManager, Keyboard, KeyboardAvoidingView, Platform,
  Pressable, RefreshControl, ScrollView, StyleSheet, TextInput, View,
} from 'react-native';
import { nativePlaceCandidateTokens as c, resolveNativeKakaoOtfFamily } from '@pinpop/design-system/native';
import { parseSavedPlaceCourseWriteRequest, savedPlaceCourseWeekDates, type CourseListPreviewStop } from '@pinpop/shared/saved-place-course';
import { LibraryPickerSheet } from './library-picker-sheet';
import { OrderedPlaces } from './ordered-places';
import { DatePickerSheet, TimePickerSheet } from './date-time-sheet';
import { DotoLinkLogo, FeatureHeader } from '../../components/layout/feature-header';
import { Surface, Text } from '../../components/ui';
import { DpIcon } from '../../components/ui/dp-icon';
import { CourseButton as Button } from './course-button';
import { nativeCourseShiftDate, nativeCourseToday, nativeCourseWeekStart, type CoursePreview, type CourseView, type DayTimetableEntry, type NativeCoursePetSeed } from './course-controller';
import { CourseMosaic } from './course-mosaic';
import { useNativeCourseFlow, type NativeCourseFlow } from './use-native-course-flow';
import { CourseIcon } from './course-icon';
import { CourseLoading } from './course-loading';
import { CourseThumbnail } from './course-thumbnail';
import { PreferenceScreen, PreferenceSummary } from './preference-screen';
import { RecommendationScreen } from './recommendation-screen';
import { CreationMethodTabs } from './creation-method-tabs';
import squirrel from '../../../assets/app-launch/squirrel.png';
import { ActionList, ActionRow, Notice, Pill, RoundIcon, Segmented, StopRow, StopsCover, elevation, stopName, tone, useCourseCoverUrl } from './schedule-ui';
import { CoursePlaceImages, useCoursePhotosPending } from './course-place-images';
import { displayLocale, translateText } from '../../components/ui/localization';

const weekLabels = ['월', '화', '수', '목', '금', '토', '일'];
const viewTitle = (view: CourseView, editing: boolean): string => view.kind === 'home' ? '일정' :
  view.kind.startsWith('recommendation') ? '일정 만들기' :
  view.kind === 'places' || view.kind === 'order' ? editing ? '내 코스 편집' : view.kind === 'places' ? '일정 만들기' : '코스 확인' :
  view.kind === 'date' ? editing ? '일정 편집' : '일정에 담기' : view.kind === 'course' ? '내 코스' : '내 일정';

const formatDate = (date: string) => new Intl.DateTimeFormat(displayLocale(), { timeZone: 'Asia/Seoul', month: 'long', day: 'numeric', weekday: 'long' }).format(new Date(date + 'T12:00:00+09:00'));
const monthDay = (date: string) => Number(date.slice(5, 7)) + '월 ' + Number(date.slice(8)) + '일';
/** "11월 3주": a Monday-first week belongs to the month of its Thursday, so a lone Sunday never opens a month. */
const weekOfMonth = (date: string) => {
  const thursday = nativeCourseShiftDate(nativeCourseWeekStart(date), 3);
  return Number(thursday.slice(5, 7)) + '월 ' + Math.ceil(Number(thursday.slice(8)) / 7) + '주';
};
const startLabel = (startTime: string | null) => startTime === null ? '시간 미정' : startTime + ' 시작';
const linkedLabel = (count: number) => count > 0 ? '일정 ' + count + '개에서 쓰는 중' : '아직 일정 없음';

function CourseDeleteButton({ label, caption, disabled, onPress }: Readonly<{ label: string; caption: string; disabled: boolean; onPress: () => void }>) {
  const [focused, setFocused] = useState(false);
  return <Pressable accessibilityRole="button" accessibilityLabel={translateText(label) + ', ' + translateText(caption)} accessibilityState={{ disabled }} disabled={disabled}
    onPress={onPress} onFocus={() => setFocused(true)} onBlur={() => setFocused(false)}
    cssInterop={false} style={({ pressed }) => [styles.dangerButton, focused && styles.focusedDanger, disabled && styles.disabled, pressed && styles.pressedAction]}>
    <Text textRole="label" style={styles.dangerLabel}>{caption}</Text>
  </Pressable>;
}

function isTikTokSource(source: unknown): boolean {
  return typeof source === 'object' && source !== null && 'platform' in source && source.platform === 'TIKTOK';
}

export function CourseStopList({ stops, compact = false, arrivalTimes }: Readonly<{ stops: readonly ClientCourseStop[]; compact?: boolean; arrivalTimes?: ReadonlyMap<string, string> }>) {
  return <View style={compact ? styles.previewList : styles.stopList}>
    {stops.map((stop, index) => <StopRow key={stop.cardId} index={index} stop={stop} arrivalTime={arrivalTimes?.get(stop.cardId) ?? null} />)}
  </View>;
}

/** Arrival time per card from the echoed list timetable, only while it still describes this schedule revision. */
export function scheduleArrivalTimes(schedule: ClientScheduleDetail, entry: DayTimetableEntry | undefined): ReadonlyMap<string, string> | undefined {
  if (entry === undefined || entry.timetable === null || entry.revision !== schedule.revision) return undefined;
  return new Map(entry.timetable.stops.map(stop => [stop.cardId, stop.arrivalTime]));
}

/** Day card. Every schedule of a day shows its cover, leading stops and route-detail entry the same way. */
export function CourseScheduleCard({ schedule, onOpen, onEdit, disabled, arrivalTimes }: Readonly<{
  schedule: ClientScheduleDetail; onOpen: () => void; onEdit: () => void; disabled: boolean;
  arrivalTimes?: ReadonlyMap<string, string>;
}>) {
  const { course } = schedule, stops = course.stops;
  const label = course.name + ', ' + (schedule.startTime ?? translateText('시간 미정')) + ', ' + translateText(stops.length + '곳');
  const removed = stops.filter(stop => stop.availability === 'REMOVED').length;
  return <View testID={'schedule-row-' + schedule.scheduleId} style={[styles.dayCard, elevation.raised, disabled && styles.disabled]}>
    <View style={styles.dayCardClip}>
      <View>
        <Pressable accessibilityRole="button" accessibilityLabel={label} accessibilityState={{ disabled }} disabled={disabled} onPress={onOpen}>
          <StopsCover stops={stops} title={course.name} meta={startLabel(schedule.startTime) + ' · ' + stops.length + '곳'} />
        </Pressable>
        <Pressable accessibilityRole="button" accessibilityLabel={course.name + ' ' + translateText('코스 이름·순서 편집')} disabled={disabled} onPress={onEdit}
          style={styles.coverAction}><RoundIcon name="edit" size={32} iconSize={16} background={tone.surface} color={tone.ink} /></Pressable>
      </View>
      <View style={styles.dayStops}>
        <CourseStopList stops={stops.slice(0, 3)} compact arrivalTimes={arrivalTimes} />
        {stops.length > 3 && <Text style={styles.meta}>외 {stops.length - 3}곳</Text>}
        {removed > 0 && <Pill variant="error" label={'삭제된 장소 ' + removed + '곳 · 교체가 필요해요'} />}
      </View>
      <Pressable accessibilityRole="button" accessibilityLabel={translateText('동선 상세 보기')} disabled={disabled} onPress={onOpen} style={styles.detailAction}>
        <View style={styles.grow}>
          <Text style={styles.brandLabel}>동선 상세 보기</Text>
          <Text style={styles.meta}>영업시간은 방문 전에 확인해 주세요</Text>
        </View>
        <CourseIcon name="chevron" size={18} color={tone.brand} />
      </Pressable>
    </View>
  </View>;
}

// The root mounts this feature once; hidden routes suspend requests, not its memory draft.
export type CoursePlaceDetailRenderer = (props: { cardId: string; initialPrincipalEpoch: number; active: boolean; onClose: () => void; navigation?: PageNavigation }) => ReactNode;
export function ExecutionQueueScreen({ visible, retainPresentation = false, selected = visible, onOpenAuth, onHomePresentationChange, PageStack, renderPlaceDetail,
  petSeed = null, onPetSeedResult, onPetScheduleCreated }: Readonly<{
  PageStack?: PageStackComponent; retainPresentation?: boolean; visible: boolean; selected?: boolean; onOpenAuth: () => void; onHomePresentationChange?: (home: boolean) => void;
  renderPlaceDetail?: CoursePlaceDetailRenderer;
  /** Pet handoff (squirrel-pet-companion R11). Absent props keep the existing flow unchanged. */
  petSeed?: NativeCoursePetSeed | null;
  onPetSeedResult?: (key: string, status: 'applied' | 'busy') => void;
  onPetScheduleCreated?: (key: string) => void;
}>) {
  const flow = useNativeCourseFlow({ visible, selected });
  const petCallbacks = useRef({ onPetSeedResult, onPetScheduleCreated });
  petCallbacks.current = { onPetSeedResult, onPetScheduleCreated };
  const appliedPetSeed = useRef<string | null>(null);
  useEffect(() => {
    if (!onPetScheduleCreated) return;
    flow.controller.setPetScheduleCreatedListener((key) => petCallbacks.current.onPetScheduleCreated?.(key));
    return () => flow.controller.setPetScheduleCreatedListener(null);
  }, [flow.controller, onPetScheduleCreated]);
  useEffect(() => {
    if (petSeed === null || appliedPetSeed.current === petSeed.key || !visible || !flow.available) return;
    const status = flow.controller.applyPetSeed(petSeed);
    if (status === 'not-ready') return;
    appliedPetSeed.current = petSeed.key;
    petCallbacks.current.onPetSeedResult?.(petSeed.key, status);
  }, [flow.available, flow.controller, flow.state.ownerGeneration, petSeed, visible]);
  useEffect(() => { onHomePresentationChange?.(flow.state.view.kind === 'home' && flow.state.operation.phase !== 'unknown' && flow.state.day.phase !== 'unknown'); },
    [onHomePresentationChange, flow.state.view.kind, flow.state.operation.phase, flow.state.day.phase]);
  return visible || retainPresentation ? <NativeCoursePages flow={flow} PageStack={PageStack} onOpenAuth={onOpenAuth} renderPlaceDetail={renderPlaceDetail} /> : null;
}

export function NativeCoursePages({ flow, PageStack, onOpenAuth, renderPlaceDetail }: { flow: NativeCourseFlow; PageStack?: PageStackComponent; onOpenAuth: () => void; renderPlaceDetail?: CoursePlaceDetailRenderer }) {
  const detail = flow.state.placeDetail;
  const renderDetail = (navigation?: PageNavigation) => detail && renderPlaceDetail?.({ cardId: detail.cardId, initialPrincipalEpoch: detail.principalEpoch,
    active: flow.available && flow.visible !== false, onClose: () => flow.controller.closePlaceDetail(detail, flow.state.ownerGeneration), navigation });
  if (!PageStack || flow.authMode !== 'authenticated') return <View style={{ flex: 1 }}>
    <View style={{ flex: 1, display: detail && renderPlaceDetail ? 'none' : 'flex' }}><CourseScheduleScreen flow={flow} onOpenAuth={onOpenAuth} active={!detail} /></View>
    {detail && renderPlaceDetail && renderDetail()}
  </View>;
  const pages: CourseView[] = [{ kind: 'home' }];
  const { view, courseDraft, scheduleDraft } = flow.state;
  if (view.kind === 'preference' && flow.state.preference.editing) pages.push({ kind: flow.state.preference.returnView });
  if (view.kind === 'recommendation-result') pages.push({ kind: 'recommendation' });
  if ((view.kind === 'places' || view.kind === 'order' || view.kind === 'date') && flow.controller.backKind() !== 'pending') {
    const scheduleId = courseDraft?.returnScheduleId ?? scheduleDraft?.scheduleId;
    const courseId = courseDraft?.courseId ?? scheduleDraft?.courseId;
    if (scheduleId) pages.push({ kind: 'schedule', scheduleId });
    else if (courseId) pages.push({ kind: 'course', courseId });
    if (view.kind === 'order') pages.push({ kind: 'places' });
  }
  if (view.kind !== 'home') pages.push(view);
  return <PageStack key={flow.state.ownerGeneration} active={flow.available} pages={[...pages.map(page => ({
    id: page.kind,
    render: (navigation?: PageNavigation) => <CourseScheduleScreen flow={flow} onOpenAuth={onOpenAuth} page={page}
      navigation={navigation} active={page.kind === view.kind && !detail} />,
  })), ...(detail && renderPlaceDetail ? [{ id: 'course-place-detail', render: renderDetail }] : [])]} />;
}

export function CourseScheduleScreen({ flow, onOpenAuth, page, navigation, active = true }: Readonly<{
  flow: NativeCourseFlow; onOpenAuth: () => void; page?: CourseView; navigation?: PageNavigation; active?: boolean;
}>) {
  const { controller, authMode, available } = flow;
  const insets = useSafeAreaInsets();
  const [pressedHomeAction, setPressedHomeAction] = useState<'create' | 'courses' | null>(null);
  const retained = useRef({ ...flow.state, view: page ?? flow.state.view });
  if (!page || page.kind === flow.state.view.kind) retained.current = flow.state;
  else if (retained.current.preference.ownerEpoch !== flow.state.preference.ownerEpoch)
    retained.current = { ...retained.current, preference: flow.state.preference };
  const state = page ? retained.current : flow.state;
  const loaded = useRef({ owner: state.ownerGeneration, date: '', courses: false });
  if (loaded.current.owner !== state.ownerGeneration) loaded.current = { owner: state.ownerGeneration, date: '', courses: false };
  if (state.reads.schedules === 'ready') loaded.current.date = state.selectedDate;
  if (state.reads.courses === 'ready') loaded.current.courses = true;
  const [pullRefreshing, setPullRefreshing] = useState(false);
  const refreshToken = useRef(0);
  useEffect(() => { refreshToken.current++; setPullRefreshing(false); return () => { refreshToken.current++; }; },
    [active, state.ownerGeneration, state.view.kind, state.selectedDate]);
  const refreshFromPull = async () => {
    if (!active || !available || pullRefreshing) return;
    const token = ++refreshToken.current; setPullRefreshing(true);
    try { await controller.refresh(); } finally { if (refreshToken.current === token) setPullRefreshing(false); }
  };
  const titleRef = useRef<View | null>(null);
  const nameRef = useRef<TextInput | null>(null);
  const dateTrigger = useRef<View>(null), timeTrigger = useRef<View>(null);
  const [dateSheet, setDateSheet] = useState<'date' | 'time' | null>(null);
  const [recommendationOverlayOpen, setRecommendationOverlayOpen] = useState(false);
  useEffect(() => { setDateSheet(null); }, [state.ownerGeneration, state.view.kind]);
  const closeDateSheet = () => { const target = dateSheet === 'date' ? dateTrigger.current : timeTrigger.current; setDateSheet(null); InteractionManager.runAfterInteractions(() => { const handle = target ? findNodeHandle(target) : null; if (handle !== null) AccessibilityInfo.setAccessibilityFocus(handle); }); };
  const [nameTouched, setNameTouched] = useState(false);
  useEffect(() => { setNameTouched(false); }, [state.ownerGeneration, state.view.kind]);
  const isLocked = controller.isLocked() || !available;
  const courseDraft = state.courseDraft, dateDraft = state.scheduleDraft;
  const nameLength = [...(courseDraft?.name.trim() ?? '')].length;
  let nameError: string | null = null;
  if (courseDraft !== null && courseDraft.cardIds.length > 0) {
    try { parseSavedPlaceCourseWriteRequest({ name: courseDraft.name, cardIds: courseDraft.cardIds }); }
    catch { nameError = '코스 이름을 1~80자로 입력해주세요.'; }
  }
  const visibleNameError = nameTouched || nameLength > 80 ? nameError : null;
  const deferringDate = state.view.kind === 'date' && dateDraft?.scheduleId === null;
  const discardTitle = deferringDate ? '날짜와 시간 입력을 그만둘까요?' : '작성 내용을 버릴까요?';
  const discardMessage = deferringDate ? '코스는 내 코스에 그대로 남아요. 날짜는 나중에 정할 수 있어요.' : '저장하지 않은 내용이 사라져요.';
  const editing = state.view.kind === 'date' ? dateDraft?.scheduleId !== null : courseDraft?.courseId !== null;
  const title = viewTitle(state.view, editing);
  const commitBack = () => {
    Keyboard.dismiss();
    const kind = controller.backKind();
    if (kind === 'discard') Alert.alert(translateText(discardTitle), translateText(discardMessage), [
      { text: translateText('계속 작성'), style: 'cancel' }, { text: translateText('버리고 돌아가기'), style: 'destructive', onPress: () => controller.discardAndReturn() },
    ]);
    else if (kind === 'pending') Alert.alert(translateText('처리 중인 요청이 있어요'), translateText('돌아가도 작성 내용과 같은 요청으로 재시도할 수 있는 상태를 보관해요.'), [
      { text: translateText('머무르기'), style: 'cancel' }, { text: translateText('돌아가기'), onPress: () => controller.returnFromOperation() },
    ]);
    else controller.back();
  };
  // Editing a day itinerary happens inside its schedule page. Back there only leaves the editor, so it must not pop
  // the page: a native pop would show the list while the flow still holds the schedule view.
  const dayEditing = navigation !== undefined && state.view.kind === 'schedule' && !!state.day.draft;
  const back = usePageBack(navigation, { onBack: navigation ? () => controller.back() : commitBack,
    confirmBack: (accept, cancel) => {
      Keyboard.dismiss();
      if (controller.backKind() === 'discard') Alert.alert(translateText(discardTitle), translateText(discardMessage), [
        { text: translateText('계속 작성'), style: 'cancel', onPress: cancel },
        { text: translateText('버리고 돌아가기'), style: 'destructive', onPress: () => accept(() => controller.discardAndReturn()) },
      ], { onDismiss: cancel });
      else Alert.alert(translateText('처리 중인 요청이 있어요'), translateText('돌아가도 작성 내용과 같은 요청으로 재시도할 수 있는 상태를 보관해요.'), [
        { text: translateText('머무르기'), style: 'cancel', onPress: cancel },
        { text: translateText('돌아가기'), onPress: () => accept(() => controller.returnFromOperation()) },
      ], { onDismiss: cancel });
    },
    guarded: controller.backKind() === 'discard' || controller.backKind() === 'pending',
    disabled: !active || dayEditing || controller.preferenceBackBlocked() || state.deletion !== null || state.picker.open || dateSheet !== null || recommendationOverlayOpen,
  });
  useEffect(() => {
    if (navigation && !dayEditing || !active || state.view.kind === 'home' || state.picker.open || dateSheet !== null || recommendationOverlayOpen) return;
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => { (dayEditing ? commitBack : back)(); return true; });
    return () => subscription.remove();
  }, [active, navigation, dayEditing, controller, state.view.kind, state.courseDraft, state.scheduleDraft, state.operation.phase, state.picker.open, dateSheet, recommendationOverlayOpen]);
  useEffect(() => {
    if (!active) return;
    const interaction = InteractionManager.runAfterInteractions(() => {
      const handle = titleRef.current === null ? null : findNodeHandle(titleRef.current);
      if (handle !== null) AccessibilityInfo.setAccessibilityFocus(handle);
    });
    return () => interaction.cancel();
  }, [active, state.view.kind, title]);
  const restoreDeletionFocus = () => {
    if (!active || controller.getSnapshot().deletion !== null) return;
    const handle = titleRef.current === null ? null : findNodeHandle(titleRef.current);
    if (handle !== null) AccessibilityInfo.setAccessibilityFocus(handle);
  };
  useEffect(() => {
    if (active && state.operation.message !== null) AccessibilityInfo.announceForAccessibility(translateText(state.operation.message));
  }, [active, state.operation.message]);


  const publicMessage = authMode === 'login' ? '로그인하면 내 코스와 일정을 보관할 수 있어요.' :
    authMode === 'policy' ? '계속하려면 로그인 정책을 확인해주세요.' :
    authMode === 'terminal' ? '로그인 상태를 확인할 수 없어요. 다시 확인해주세요.' : '로그인 상태를 확인하고 있어요.';
  if (state.view.kind === 'preference') return <PreferenceScreen flow={{ ...flow, state }} active={active}
    onBack={() => { Keyboard.dismiss(); back(); }} onOpenAuth={onOpenAuth} />;
  if (controller.day.enabled() && !state.day.legacy && (state.view.kind.startsWith('recommendation') ||
    state.view.kind === 'schedule' && state.day.detail?.kind === 'DAY_ITINERARY' && state.day.detail.schedule.scheduleId === state.view.scheduleId))
    return <DayItineraryScreen flow={{...flow, state}} active={active} onBack={() => {Keyboard.dismiss(); (dayEditing ? commitBack : back)();}} onOpenAuth={onOpenAuth} onOverlayChange={setRecommendationOverlayOpen} />;
  if (state.view.kind === 'schedule' && controller.day.enabled() && !state.day.legacy && state.day.phase === 'error') return <View style={styles.root}>
    <FeatureHeader appearance="my-room" title="내 일정" leading={<Button label="뒤로" onPress={() => back()} />} />
    <View style={styles.publicState}><Text accessibilityRole="alert">{state.day.message}</Text><Button label="다시 불러오기" onPress={() => {if (state.view.kind === 'schedule') void controller.loadSchedule(state.view.scheduleId);}} />
      <Button variant="tertiary" label="기존 일정 화면으로 돌아가기" onPress={() => {if (state.view.kind === 'schedule') controller.useLegacySchedule(state.view.scheduleId);}} /></View>
  </View>;
  if (state.view.kind.startsWith('recommendation')) return <RecommendationScreen flow={{ ...flow, state }}
    active={active} onBack={() => { Keyboard.dismiss(); back(); }} onOpenAuth={onOpenAuth} onOverlayChange={setRecommendationOverlayOpen} />;
  if (authMode !== 'authenticated') return <View style={styles.root} testID="execution-queue-screen">
    <FeatureHeader appearance="my-room" leading={<DotoLinkLogo />} title="일정" />
    <View style={styles.publicState}><Text style={styles.meta}>{publicMessage}</Text>
      {authMode === 'loading' ? <ActivityIndicator color={c.cta} accessibilityLabel={translateText('로그인 상태 확인 중')} /> :
        <Button label={authMode === 'policy' ? '정책 확인' : '로그인 확인'} onPress={onOpenAuth} />}
      {authMode !== 'loading' && <Button label="일정 만들기" variant="secondary" onPress={() => controller.openRecommendation()} />}
    </View>
  </View>;

  const currentCourse = courseDraft?.courseId ? state.courseDetails[courseDraft.courseId] :
    dateDraft?.scheduleId === null ? state.courseDetails[dateDraft.courseId] : undefined;
  const currentSchedule = dateDraft?.scheduleId ? state.scheduleDetails[dateDraft.scheduleId] : undefined;
  const retryReadAsPrimary = state.operation.phase === 'saved' && state.readMessage !== null && (
    state.view.kind === 'date' && dateDraft !== null && state.courseDetails[dateDraft.courseId] === undefined ||
    state.view.kind === 'course' && state.courseDetails[state.view.courseId] === undefined ||
    state.view.kind === 'schedule' && state.scheduleDetails[state.view.scheduleId] === undefined);
  const hasNotice = ['preparing', 'pending'].includes(state.operation.phase) || state.operation.conflict || state.operation.message !== null || state.readMessage !== null || !available;
  const formNotice = ['places', 'order', 'date'].includes(state.view.kind);
  const notice = <View style={styles.stack}>
    {state.operation.phase === 'preparing' || state.operation.phase === 'pending' ?
      <Surface style={[styles.notice, elevation.soft]}><View style={styles.row}><ActivityIndicator color={c.cta} /><Text style={styles.noticeTitle}>저장 처리 중이에요.</Text></View>
        <Button label="돌아가기" variant="secondary" onPress={() => controller.returnFromOperation()} /></Surface> : null}
    {state.operation.message !== null ? <Surface style={[styles.notice, elevation.soft, state.operation.phase === 'unknown' && styles.warningNotice]}>
      <View style={styles.row}>
        {state.operation.phase === 'unknown' && <CourseIcon name="alert" size={18} color={tone.warnInk} />}
        <Text accessibilityRole="alert" style={[styles.grow, state.operation.phase === 'saved' ? styles.brandLabel : state.operation.phase === 'unknown' ? styles.warningTitle : styles.noticeBody]}>{state.operation.message}</Text>
      </View>
      {state.operation.phase === 'unknown' && state.view.kind !== 'home' ? <Button label="돌아가기" variant="secondary" onPress={() => controller.returnFromOperation()} /> : null}
    </Surface> : null}
    {state.readMessage !== null ? <View style={styles.readBanner}>
      <CourseIcon name="alert" size={20} color={tone.warnInk} />
      <Text accessibilityRole="alert" style={styles.readBannerText}>{state.operation.phase === 'saved' ? translateText(String(state.operation.message)) + ' ' + translateText('최신 정보만 다시 불러와주세요.') : state.readMessage}</Text>
      {!retryReadAsPrimary && <Button compact label="조회 다시 시도" variant="secondary" disabled={!available} onPress={() => void controller.refresh()} />}
    </View> : null}
    {state.operation.conflict && currentCourse !== undefined && state.reads.course === 'ready' ?
      <Surface style={[styles.notice, elevation.soft]}><Text style={styles.label}>현재 저장된 코스</Text>
        <Text style={styles.placeTitle} translate={false}>{currentCourse.name}</Text><CourseStopList stops={currentCourse.stops} /></Surface> : null}
    {state.operation.conflict && currentSchedule !== undefined && state.reads.schedule === 'ready' ?
      <Surface style={[styles.notice, elevation.soft]}><Text style={styles.label}>현재 저장된 일정</Text>
        <Text style={styles.meta}>{currentSchedule.plannedForDate} · {currentSchedule.startTime ?? '시간 미정'}</Text></Surface> : null}
    {!available ? <Text style={styles.footnote}>로그인 상태가 복구되면 계속할 수 있어요. 작성 내용은 보관돼요.</Text> : null}
  </View>;

  let primaryAction: ReactNode = null;
  const stopCard = (course: ClientCourseDetail, heading?: string) => <View style={[styles.sectionCard, elevation.soft]}>
    {heading && <Text style={styles.label}>{heading}</Text>}
    <CourseStopList stops={course.stops} />
  </View>;
  const editCourseRow = (course: ClientCourseDetail, scheduleId: string | null, last = false) => <ActionRow icon="edit"
    label="코스 이름·순서 편집" accessibilityLabel={translateText('코스 이름·순서 편집')} disabled={isLocked} last={last}
    onPress={() => controller.editCourse(course.courseId, scheduleId)} />;

  let content;
  if (state.view.kind === 'home') {
    const weekStart = nativeCourseWeekStart(state.selectedDate);
    const dates = savedPlaceCourseWeekDates(weekStart);
    const today = nativeCourseToday(Date.now());
    const emptySchedule = (state.reads.schedules === 'ready' || state.reads.schedules === 'loading' && loaded.current.date === state.selectedDate) && state.schedules.length === 0;
    const firstScheduleLoad = state.reads.schedules === 'loading' && state.schedules.length === 0 && loaded.current.date !== state.selectedDate;
    const creationDisabled = isLocked || courseDraft !== null || dateDraft !== null || state.day.draft !== null;
    const coursesKnown = state.reads.courses === 'ready' && state.courseCursor === null;
    content = <View style={styles.homeStack}>
      {courseDraft !== null || dateDraft !== null || state.day.draft !== null ? <Button label="작성 이어가기" variant="secondary" onPress={() => controller.resumeDraft()} /> : null}
      <Segmented options={[['calendar', '내 일정'], ['courses', '내 코스']]} selected={state.tab} onSelect={tab => controller.setTab(tab)} />
      {state.tab === 'calendar' ? <>
        <View style={[styles.weekCard, elevation.raised]}>
          <View style={styles.row}>
            <Text style={styles.weekTitle}>{weekOfMonth(state.selectedDate)}</Text>
            {state.selectedDate === today ? <View style={styles.todayTarget}><Pill label="오늘" /></View> :
              <Pressable accessibilityRole="button" accessibilityLabel={translateText('오늘로 돌아가기')} onPress={() => controller.today()} style={styles.todayTarget}><Pill label="오늘" /></Pressable>}
            <View style={styles.grow} />
            <Pressable accessibilityRole="button" accessibilityLabel={translateText('이전 주')} style={styles.weekNav} onPress={() => controller.shiftWeek(-7)}><RoundIcon name="previous" size={30} iconSize={16} background={tone.page} color={tone.muted} /></Pressable>
            <Pressable accessibilityRole="button" accessibilityLabel={translateText('다음 주')} style={styles.weekNav} onPress={() => controller.shiftWeek(7)}><RoundIcon name="next" size={30} iconSize={16} background={tone.page} color={tone.muted} /></Pressable>
          </View>
          <View style={styles.week}>
            {dates.map((date, index) => {
              const count = state.calendar?.weekStart === weekStart ? state.calendar.days[index]?.scheduleCount : undefined;
              const selected = date === state.selectedDate;
              return <Pressable key={date} accessibilityRole="button" accessibilityLabel={date + ', ' + translateText(count === undefined ? '일정 확인 중' : `일정 ${count}개`)}
                accessibilityState={{ selected }} style={styles.day} onPress={() => controller.selectDate(date)}>
                <Text style={[styles.weekday, selected && styles.weekdaySelected]}>{weekLabels[index]}</Text>
                <View style={[styles.dayNumber, selected && styles.selectedDay]}><Text style={[styles.dayLabel, selected && styles.selectedDayLabel]}>{Number(date.slice(8))}</Text></View>
                <View style={[styles.scheduleDot, count !== undefined && count > 0 && (selected ? styles.scheduledDotSelected : styles.scheduledDot)]} />
              </Pressable>;
            })}
          </View>
        </View>
        {!emptySchedule && <View style={styles.dayHeading}>
          <View style={styles.grow}>
            <Text style={styles.dayTitle}>{formatDate(state.selectedDate)}</Text>
            <Text style={styles.meta}>{state.schedules.length > 0 ? '일정 ' + state.schedules.length + '개 · ' + startLabel(state.schedules[0]!.startTime) : ' '}</Text>
          </View>
          <Pressable accessibilityRole="button" accessibilityLabel={translateText('일정 만들기')} testID="create-schedule"
            accessibilityState={{ disabled: creationDisabled }} disabled={creationDisabled} onPress={() => controller.openRecommendation()}
            onPressIn={() => setPressedHomeAction('create')} onPressOut={() => setPressedHomeAction(null)}
            style={[styles.createAction, creationDisabled && styles.disabled, pressedHomeAction === 'create' && styles.pressedAction]}>
            <Text style={styles.createActionLabel}>+ 새 일정</Text>
          </Pressable>
        </View>}
        <View style={styles.scheduleResults} accessibilityState={{ busy: state.reads.schedules === 'loading' }}>
          {firstScheduleLoad ? <CourseLoading kind="schedule" label="선택한 날짜의 일정 불러오는 중" active={active} /> : null}
          {state.schedules.map((schedule) => <CourseScheduleCard key={schedule.scheduleId} schedule={schedule} disabled={isLocked}
            arrivalTimes={scheduleArrivalTimes(schedule, state.dayTimetables[schedule.scheduleId])}
            onOpen={() => controller.openSchedule(schedule.scheduleId)}
            onEdit={() => void controller.editCourseFromSchedule(schedule.scheduleId)} />)}
          {emptySchedule ? <>
            <View style={styles.emptyCard} testID="schedule-empty">
              <Image accessible={false} source={squirrel} resizeMode="contain" style={styles.emptyMark} />
              <View style={styles.grow}>
                <Text style={styles.emptyTitle}>{monthDay(state.selectedDate) + '은 아직 비어 있어요'}</Text>
                <Text style={styles.meta}>어떻게 채울지 골라주세요</Text>
              </View>
            </View>
            <Pressable accessibilityRole="button" accessibilityLabel={translateText('하루 일정 추천받기')} testID="create-schedule"
              accessibilityState={{ disabled: creationDisabled }} disabled={creationDisabled} onPress={() => controller.openRecommendation()}
              onPressIn={() => setPressedHomeAction('create')} onPressOut={() => setPressedHomeAction(null)}
              style={[styles.recommendCta, elevation.raised, creationDisabled && styles.disabled, pressedHomeAction === 'create' && styles.pressedAction]}>
              <RoundIcon name="zap" size={44} iconSize={20} background="rgba(255,255,255,0.16)" color={tone.onBrand} />
              <View style={styles.grow}>
                <Text style={styles.recommendTitle}>하루 일정 추천받기</Text>
                <Text style={styles.recommendBody}>가고 싶은 곳과 분위기를 말하면 순서까지 짜드려요</Text>
              </View>
              <CourseIcon name="chevron" size={18} color={tone.onBrand} />
            </Pressable>
            <MethodRow icon="bookmark" title="보관한 장소로 직접 짜기" body="저장한 장소에서 골라 순서를 정해요" disabled={creationDisabled}
              onPress={() => controller.createCourse()} />
            <MethodRow icon="map" title="저장한 코스 불러오기" body={coursesKnown ? '내 코스 ' + state.courses.length + '개' : '만들어 둔 코스를 일정에 담아요'}
              accessibilityLabel={translateText('보관한 코스에서 고르기')} accessibilityHint={translateText('내 코스 목록을 열어요')} disabled={isLocked}
              onPress={() => controller.setTab('courses')} />
            <Text style={styles.footnote}>만든 코스는 내 코스에 보관돼, 다른 날짜에도 다시 담을 수 있어요</Text>
          </> : null}
        </View>
        {state.scheduleCursor !== null ? <Button label={state.reads.schedules === 'loading' ? '불러오는 중' : '일정 더 보기'} variant="secondary" disabled={state.reads.schedules === 'loading'} onPress={() => void controller.appendSchedules()} /> : null}
      </> : <>
        <View style={styles.dayHeading}>
          <View style={styles.grow}><Text style={styles.dayTitle}>언제든 꺼내 쓰는 코스</Text><Text style={styles.meta}>마음에 드는 장소와 순서를 보관해요</Text></View>
          {coursesKnown && <Text style={styles.countLabel}>{state.courses.length}개</Text>}
        </View>
        {state.reads.courses === 'loading' && state.courses.length === 0 && !loaded.current.courses ? <CourseLoading label="보관한 코스 불러오는 중" active={active} /> : null}
        {state.courses.map((course) => <Pressable key={course.courseId} cssInterop={false} style={({ pressed }) => [styles.courseCard, elevation.soft, pressed && styles.pressedAction]} accessibilityRole="button" testID={'course-row-' + course.courseId}
          accessibilityLabel={course.name + ', ' + translateText(course.stopCount + '곳') + ', ' + translateText(`연결 일정 ${course.linkedScheduleCount}개`)} disabled={isLocked} onPress={() => controller.openCourse(course.courseId)}>
          <View>
            {(() => {
              const preview = coursePreviewStops(course, state.coursePreviews[course.courseId], state.courseDetails[course.courseId]);
              return preview === null
                ? <CourseCoverThumbnail stops={state.courseDetails[course.courseId]?.stops} fallback={course.representativeThumbnail?.url ?? null} size={72} />
                : <CourseMosaic stops={preview} size={72} />;
            })()}
            <View style={styles.countBadge}><Text style={styles.countBadgeLabel}>{course.stopCount}곳</Text></View>
          </View>
          <View style={styles.grow}>
            <Text numberOfLines={2} style={styles.courseTitle} translate={false}>{course.name}</Text>
            <Text style={styles.meta}>{course.stopCount}곳 · {linkedLabel(course.linkedScheduleCount)}</Text>
            {'representativeSource' in course && isTikTokSource(course.representativeSource) ? <Text style={styles.small}>TikTok</Text> : null}
            {course.hasRemovedStops ? <Pill variant="error" label="삭제된 장소 포함 · 교체가 필요해요" /> : null}
          </View>
          <CourseIcon name="chevron" size={18} color={tone.muted} />
        </Pressable>)}
        {(state.reads.courses === 'ready' || state.reads.courses === 'loading' && loaded.current.courses) && state.courses.length === 0 ? <Surface style={[styles.notice, elevation.soft]}><Text style={styles.noticeTitle}>보관한 코스가 없어요.</Text>
          <Text style={styles.meta}>일정 만들기에서 원하는 코스를 만들어 보세요.</Text></Surface> : null}
        {state.courseCursor !== null ? <Button label={state.reads.courses === 'loading' ? '불러오는 중' : '코스 더 보기'} variant="secondary" disabled={state.reads.courses === 'loading'} onPress={() => void controller.appendCourses()} /> : null}
        <Pressable accessibilityRole="button" accessibilityLabel={translateText('새 코스 만들기')} testID="create-schedule"
          accessibilityState={{ disabled: isLocked || courseDraft !== null || dateDraft !== null }} disabled={isLocked || courseDraft !== null || dateDraft !== null}
          onPress={() => controller.openRecommendation()} cssInterop={false} style={({ pressed }) => [styles.dashedAction, (isLocked || courseDraft !== null || dateDraft !== null) && styles.disabled, pressed && styles.pressedAction]}>
          <CourseIcon name="plus" size={16} color={tone.brand} /><Text style={styles.brandLabelLarge}>새 코스 만들기</Text>
        </Pressable>
        <Text style={styles.footnote}>저장한 코스는 여러 날짜에 다시 담을 수 있어요</Text>
      </>}
    </View>;
  } else if (state.view.kind === 'places' && courseDraft !== null) {
    primaryAction = <Button size="lg" label={'선택한 ' + courseDraft.cardIds.length + '곳으로 계속'} accessibilityLabel={translateText('방문 순서 정하기')}
      testID="course-next" disabled={isLocked || courseDraft.cardIds.length < 1} onPress={() => { Keyboard.dismiss(); controller.showOrder(); }} />;
    content = <View style={styles.creationBody}>
      {courseDraft.courseId === null && <CreationMethodTabs selected="manual" disabled={isLocked || !active}
        onSelect={method => { Keyboard.dismiss(); controller.switchCreationMethod(method); }} />}
      {courseDraft.courseId === null && state.preference.saved && <PreferenceSummary text={state.preference.saved}
        disabled={isLocked || !active} onEdit={() => { Keyboard.dismiss(); controller.editPreference(); }} />}
      <View style={styles.intro}><Text style={styles.title}>{courseDraft.cardIds.length ? '이 순서로 가볼까요?' : '가고 싶은 곳을 담아봐요'}</Text>
        <Text style={styles.subtitle}>내 보관함에서 고르고, 손잡이를 끌어 순서를 바꿔요.</Text></View>
      {hasNotice ? notice : null}
      <OrderedPlaces flow={{ ...flow, state }} active={active && !state.picker.open} />
    </View>;
  } else if (state.view.kind === 'order' && courseDraft !== null) {
    primaryAction = <Button size="lg" label={state.operation.phase === 'definite' || state.operation.conflict ? '확인하고 다시 저장' : '코스 저장하기'}
      disabled={isLocked || courseDraft.cardIds.length < 1 || state.operation.conflict && courseDraft.courseId !== null && state.reads.course !== 'ready'}
      onPress={() => {
        setNameTouched(true);
        if (nameError !== null) { nameRef.current?.focus(); AccessibilityInfo.announceForAccessibility(translateText(nameError)); return; }
        Keyboard.dismiss(); void controller.saveCourse();
      }} />;
    content = <View style={styles.formStack}>
      <View style={styles.intro}><Text style={styles.title}>{state.operation.phase === 'unknown' ? '작성한 내용은 그대로예요' : '코스 이름과 순서를 정해요'}</Text>
        <Text style={styles.subtitle}>{state.operation.phase === 'unknown' ? '저장 결과를 확인하지 못했어요.' : '손잡이를 길게 눌러 방문 순서를 바꿔요.'}</Text></View>
      {hasNotice ? notice : null}
      <View style={styles.field}><Text style={styles.fieldLabel}>코스 이름</Text>
        <TextInput ref={nameRef} accessibilityLabel={translateText('코스 이름')} accessibilityHint={translateText('앞뒤 공백을 제외하고 1자에서 80자까지 입력해주세요')} value={courseDraft.name} editable={!isLocked}
          style={[styles.nameInput, visibleNameError !== null && styles.invalidInput, isLocked && styles.lockedInput]}
          placeholder={translateText('나만의 코스 이름')} placeholderTextColor={c.textSecondary} maxLength={160} returnKeyType="done" onBlur={() => setNameTouched(true)} onChangeText={(text) => controller.setCourseName(text)} />
        <View testID="course-name-counter" style={styles.counterRow}>
          <Text style={visibleNameError === null ? styles.fieldHint : styles.fieldError}>1~80자</Text>
          <Text style={visibleNameError === null ? styles.fieldHint : styles.fieldError}>{nameLength} / 80</Text>
        </View>
        {visibleNameError !== null && <Text testID="course-name-error" accessibilityRole="alert" style={styles.fieldError}>{visibleNameError}</Text>}</View>
      <OrderedPlaces flow={{ ...flow, state }} active={active && !state.picker.open} />
      <Notice text={courseDraft.courseId === null ? '저장한 코스는 여러 일정에 담을 수 있어요.' : '이 코스를 사용하는 모든 일정에 변경이 반영돼요.'} />
    </View>;
  } else if (state.view.kind === 'date' && dateDraft !== null) {
    const course = state.courseDetails[dateDraft.courseId];
    content = <View style={styles.formStack}>
      <View style={styles.intro}><Text style={styles.title}>{dateDraft.scheduleId === null ? '언제 떠나볼까요?' : '날짜와 시간을 바꿔요'}</Text>
        <Text style={styles.subtitle}>{dateDraft.scheduleId === null ? '코스는 저장됐어요. 날짜를 정하면 일정에 담겨요.' : '이 일정의 날짜와 시간만 변경돼요.'}</Text></View>
      {hasNotice ? notice : null}
      {course !== undefined ? <View style={[styles.summaryCard, elevation.soft]}>
        <CourseCoverThumbnail stops={course.stops} fallback={null} size={64} />
        <View style={styles.grow}><Text numberOfLines={2} style={styles.courseTitle} translate={false}>{course.name}</Text>
          <Text numberOfLines={2} style={styles.meta} translate={false}>{course.stops.map(stopName).join(' → ')}</Text></View>
      </View> : <Text style={styles.placeTitle}>저장한 코스</Text>}
      <View style={[styles.whenCard, elevation.soft]}>
        <Pressable ref={dateTrigger} accessibilityRole="button" accessibilityLabel={translateText('일정 날짜 고르기')} disabled={isLocked} style={[styles.whenRow, styles.whenDivider]} onPress={() => setDateSheet('date')}>
          <RoundIcon name="calendar" /><View style={styles.grow}><Text style={styles.meta}>날짜</Text><Text style={styles.whenValue}>{formatDate(dateDraft.plannedForDate)}</Text></View>
          <CourseIcon name="chevron" size={16} color={tone.muted} />
        </Pressable>
        <Pressable ref={timeTrigger} accessibilityRole="button" accessibilityLabel={translateText('시작 시간 고르기')} disabled={isLocked} style={styles.whenRow} onPress={() => setDateSheet('time')}>
          <RoundIcon name="clock" /><View style={styles.grow}><Text style={styles.meta}>시작 시간 · 선택</Text><Text style={styles.whenValue}>{dateDraft.startTime ?? '시간 미정'}</Text></View>
          <CourseIcon name="chevron" size={16} color={tone.muted} />
        </Pressable>
      </View>
      <Text style={styles.footnote}>시간을 정하지 않아도 괜찮아요.</Text>
      {course !== undefined && !course.canSchedule && dateDraft.scheduleId === null ? <><Notice variant="warning" icon="alert" text="삭제된 장소를 교체하거나 제거한 뒤 등록해주세요." />
        <Button label="코스 편집으로 돌아가기" variant="secondary" disabled={isLocked} onPress={() => {
          const edit = () => { controller.discardAndReturn(); controller.editCourse(course.courseId); };
          if (controller.hasUnsavedChanges()) Alert.alert(translateText('작성 내용을 버릴까요?'), translateText('날짜와 시간 변경을 버리고 코스를 편집해요.'), [
            { text: translateText('계속 작성'), style: 'cancel' }, { text: translateText('버리고 편집하기'), style: 'destructive', onPress: edit },
          ]);
          else edit();
        }} /></> : null}
      {dateDraft.scheduleId === null ? <><Button label="날짜는 나중에 정할게요" variant="secondary" disabled={isLocked} onPress={back} />
        <Text style={styles.footnote}>날짜를 나중에 정해도 코스는 내 코스에 남아요.</Text></> : null}
    </View>;
    primaryAction = <Button size="lg" label={state.operation.phase === 'definite' || state.operation.conflict ? '확인하고 다시 저장' : dateDraft.scheduleId === null ? '일정에 담기' : '변경 저장'}
      disabled={isLocked || course === undefined || dateDraft.scheduleId === null && !course.canSchedule || state.operation.conflict && state.reads[dateDraft.scheduleId === null ? 'course' : 'schedule'] !== 'ready'}
      onPress={() => { Keyboard.dismiss(); void controller.saveSchedule(); }} />;
  } else if (state.view.kind === 'course') {
    const course = state.courseDetails[state.view.courseId];
    if (course !== undefined && course.canSchedule) primaryAction = <Button size="lg" label="이 코스로 일정 만들기" disabled={isLocked}
      onPress={() => controller.registerCourse(course.courseId)} />;
    // While loading, reserve the detail layout and its bottom action so the page does not grow when it arrives.
    if (course === undefined && state.reads.course === 'loading') primaryAction = <Button size="lg" label="불러오는 중" disabled onPress={() => undefined} />;
    content = course === undefined ? state.reads.course === 'loading' ? <CourseLoading kind="detail" label="코스 불러오는 중" active={active} /> : <Text style={styles.meta}>코스 정보를 확인해주세요.</Text> : <View style={styles.stack}>
      <View style={[styles.heroCard, elevation.raised]}><StopsCover stops={course.stops} height={152} eyebrow="내 코스" title={course.name}
        meta={course.stops.length + '곳 · ' + linkedLabel(course.linkedScheduleCount)} /></View>
      {stopCard(course)}
      <Notice text="이 코스를 사용하는 모든 일정에 변경이 반영돼요." />
      {!course.canSchedule ? <Notice variant="warning" icon="alert" text="삭제된 장소를 교체하거나 제거한 뒤 등록해주세요." /> : null}
      <ActionList>
        {editCourseRow(course, null)}
        <ActionRow icon="trash" label="코스 삭제" danger last disabled={isLocked || state.reads.course === 'loading'}
          onPress={() => void controller.askDeleteCourse(course.courseId)} />
      </ActionList>
    </View>;
  } else if (state.view.kind === 'schedule') {
    const schedule = state.scheduleDetails[state.view.scheduleId];
    // Until the day read says which kind this schedule is, show the detail skeleton instead of the saved-course
    // layout, so a day itinerary never flashes the wrong screen, height or bottom action first.
    const kindPending = controller.day.enabled() && !state.day.legacy && state.day.phase !== 'error'
      && state.day.detail?.schedule.scheduleId !== state.view.scheduleId;
    if (kindPending || schedule === undefined && state.reads.schedule === 'loading') {
      content = <CourseLoading kind="detail" label="일정 불러오는 중" active={active} />;
      primaryAction = <Button size="lg" label="불러오는 중" disabled onPress={() => undefined} />;
    } else if (schedule === undefined) content = <Text style={styles.meta}>일정 정보를 확인해주세요.</Text>;
    else {
      const stops = schedule.course.stops;
      content = <View style={styles.stack}>
        <View style={[styles.dayCard, elevation.raised]}><View style={styles.dayCardClip}>
          <StopsCover stops={stops} height={152} eyebrow={formatDate(schedule.plannedForDate)} title={schedule.course.name}
            chips={[startLabel(schedule.startTime), stops.length + '곳']} />
        </View></View>
        <View style={[styles.sectionCard, elevation.soft]}>
          <View style={styles.row}><Text style={[styles.label, styles.grow]}>{'방문할 곳 ' + stops.length + '곳'}</Text>
            <Text style={styles.small}>저장한 코스라 시간표가 없어요</Text></View>
          <CourseStopList stops={stops} />
        </View>
        <Notice text="이 일정의 날짜와 시간만 바뀌어요. 코스는 그대로 보관돼요." />
        <ActionList>
          {editCourseRow(schedule.course, schedule.scheduleId)}
          <ActionRow icon="trash" label="이 일정 삭제" danger last disabled={isLocked || state.reads.schedule === 'loading'}
            onPress={() => void controller.askDeleteSchedule(schedule.scheduleId)} />
        </ActionList>
      </View>;
      primaryAction = <Button size="lg" label="날짜·시간 편집" disabled={isLocked} onPress={() => controller.editSchedule(schedule.scheduleId)} />;
    }
  }
  // Saved-place photos for the stops this view shows; the place and order editors read their own.
  const photoCards = [...new Set(photoCardIds(state))].slice(0, 50);
  if (retryReadAsPrimary) primaryAction = <Button size="lg" label="조회 다시 시도" disabled={!available} onPress={() => void controller.refresh()} />;
  if (state.operation.phase === 'unknown') primaryAction = <Button size="lg" label="같은 요청으로 다시 시도" disabled={!available} onPress={() => void controller.retryMutation()} />;

  return <KeyboardAvoidingView style={styles.root} behavior={Platform.OS === 'ios' ? 'padding' : undefined} testID="execution-queue-screen">
    <View style={styles.root} accessibilityElementsHidden={state.picker.open || dateSheet !== null} importantForAccessibility={state.picker.open || dateSheet !== null ? 'no-hide-descendants' : 'auto'}>
    <FeatureHeader title={title} appearance="my-room" leading={state.view.kind === 'home' ? <DotoLinkLogo /> :
      <Pressable accessibilityRole="button" accessibilityLabel={translateText('뒤로')} onPress={back} style={styles.backButton}><DpIcon name="back" /></Pressable>} />
    <ScrollView style={styles.scroll} keyboardShouldPersistTaps="handled" keyboardDismissMode="on-drag" contentContainerStyle={styles.content}
      refreshControl={<RefreshControl refreshing={pullRefreshing} enabled={active && available} onRefresh={() => void refreshFromPull()} tintColor={c.cta} />}>
      <View ref={titleRef} style={styles.srOnly} accessible accessibilityRole="header" accessibilityLabel={translateText(title)}><Text style={styles.srTitle}>{title}</Text></View>
      {hasNotice && !formNotice ? notice : null}
      <CoursePlaceImages flow={{ ...flow, state }} cardIds={photoCards} active={active && photoCards.length > 0}>{content}</CoursePlaceImages>
    </ScrollView>
    {primaryAction !== null ? <View style={[styles.stickyAction, { paddingBottom: Math.max(12, insets.bottom) }]} testID="course-primary-action">{primaryAction}</View> : null}
    </View>
    <Modal transparent visible={active && state.deletion !== null} motion="dialog" active={active} onDismiss={restoreDeletionFocus} onRequestClose={() => controller.cancelDeletion()}>
      <View style={styles.scrim}><FeedbackPanel surface="panel" style={styles.dialog} accessibilityViewIsModal>
        <View style={styles.dialogCopy}>
          <Text accessibilityRole="header" style={styles.dialogTitle}>{state.deletion?.kind === 'course' ? '이 코스를 삭제할까요?' : '이 일정만 삭제할까요?'}</Text>
          <Text style={styles.subtitle}>{state.deletion?.kind === 'course' ? '연결 일정 ' + state.deletion.count + '개도 함께 삭제돼요. 삭제하면 되돌릴 수 없어요.' : '이 일정만 삭제돼요. 코스는 보관돼요.'}</Text>
        </View>
        <CourseDeleteButton label="삭제 확인" caption={state.deletion?.kind === 'course' ? '코스와 일정 ' + state.deletion.count + '개 삭제' : '이 일정 삭제'} disabled={isLocked} onPress={() => void controller.confirmDeletion()} />
        <Button label="취소" variant="tertiary" onPress={() => controller.cancelDeletion()} />
      </FeedbackPanel></View>
    </Modal>
    {active && state.picker.open && courseDraft && <LibraryPickerSheet flow={{ ...flow, state }} />}
    {active && dateSheet === 'date' && dateDraft && <DatePickerSheet value={dateDraft.plannedForDate} onClose={closeDateSheet} onApply={date => { controller.setScheduleDate(date); closeDateSheet(); }} />}
    {active && dateSheet === 'time' && dateDraft && <TimePickerSheet value={dateDraft.startTime} onClose={closeDateSheet} onApply={time => { controller.setScheduleTime(time); closeDateSheet(); }} />}
  </KeyboardAvoidingView>;
}

function photoCardIds(state: NativeCourseFlow['state']): readonly string[] {
  const active = (stops: readonly ClientCourseStop[]) => stops.filter(stop => stop.availability === 'ACTIVE').map(stop => stop.cardId);
  const view = state.view;
  if (view.kind === 'home') return state.tab === 'calendar' ? state.schedules.flatMap(schedule => active(schedule.course.stops))
    // List preview cards come first so the 50-card SUMMARY cap favors what the rows actually show.
    : state.courses.flatMap(course => {
      const preview = coursePreviewStops(course, state.coursePreviews[course.courseId], state.courseDetails[course.courseId]);
      return preview === null ? active(state.courseDetails[course.courseId]?.stops ?? []) : preview.map(stop => stop.cardId);
    });
  if (view.kind === 'course') return active(state.courseDetails[view.courseId]?.stops ?? []);
  if (view.kind === 'schedule') return active(state.scheduleDetails[view.scheduleId]?.course.stops ?? []);
  if (view.kind === 'date' && state.scheduleDraft !== null) return active(state.courseDetails[state.scheduleDraft.courseId]?.stops ?? []);
  return [];
}

/**
 * Up to three leading ACTIVE stops for the course row mosaic, or null when the server did not echo the list preview.
 * Only a strictly newer cached course detail (an edit) replaces the preview; at the same revision the later list read
 * is fresher, because card removals change a course without bumping its revision.
 */
export function coursePreviewStops(row: Readonly<{ revision: number }>, preview: CoursePreview | undefined, detail: ClientCourseDetail | undefined): readonly CourseListPreviewStop[] | null {
  if (preview === undefined) return null;
  if (detail !== undefined && detail.revision > preview.revision && detail.revision >= row.revision)
    return detail.stops.filter(stop => stop.availability === 'ACTIVE').slice(0, 3)
      .map(stop => ({ ordinal: stop.ordinal, cardId: stop.cardId, thumbnail: stop.place.thumbnail }));
  return preview.revision === row.revision ? preview.stops : null;
}

function CourseCoverThumbnail({ stops, fallback, size }: Readonly<{ stops: readonly ClientCourseStop[] | undefined; fallback: string | null; size: number }>) {
  const url = useCourseCoverUrl(stops ?? []) ?? fallback;
  const pending = useCoursePhotosPending(url === null ? (stops ?? []).map(stop => stop.cardId) : []);
  return <CourseThumbnail url={url} pending={pending} size={size} />;
}

function MethodRow({ icon, title, body, onPress, disabled, accessibilityLabel, accessibilityHint }: Readonly<{
  icon: 'bookmark' | 'map'; title: string; body: string; onPress: () => void; disabled: boolean; accessibilityLabel?: string; accessibilityHint?: string;
}>) {
  return <Pressable accessibilityRole="button" accessibilityLabel={accessibilityLabel ?? translateText(title)} accessibilityHint={accessibilityHint}
    accessibilityState={{ disabled }} disabled={disabled} onPress={onPress}
    cssInterop={false} style={({ pressed }) => [styles.methodRow, elevation.soft, disabled && styles.disabled, pressed && styles.pressedAction]}>
    <RoundIcon name={icon} size={40} />
    <View style={styles.grow}><Text style={styles.methodTitle}>{title}</Text><Text style={styles.meta}>{body}</Text></View>
    <CourseIcon name="chevron" size={18} color={tone.muted} />
  </Pressable>;
}

const font = resolveNativeKakaoOtfFamily(Platform.OS === 'ios' ? 'ios' : 'android', '400');
const styles = StyleSheet.create({
  root: { flex: 1, backgroundColor: c.page },
  scroll: { flex: 1 },
  content: { paddingHorizontal: 20, paddingTop: 4, paddingBottom: 24, gap: 12, flexGrow: 1 },
  srOnly: { position: 'absolute', width: 1, height: 1, overflow: 'hidden' },
  srTitle: { fontSize: 1, lineHeight: 1, color: c.page },
  stack: { gap: 12 }, homeStack: { gap: 10 }, formStack: { gap: 14 }, creationBody: { gap: 16 },
  stopList: { gap: 8 }, previewList: { gap: 8 },
  intro: { gap: 4 }, row: { flexDirection: 'row', alignItems: 'center', gap: 8 }, grow: { flex: 1, minWidth: 0 },
  title: { fontSize: 22, lineHeight: 32, fontWeight: '700', color: tone.ink },
  subtitle: { fontSize: 13, lineHeight: 20, color: tone.muted },
  eyebrow: { fontSize: 12, lineHeight: 18, fontWeight: '700', color: tone.brand },
  label: { fontSize: 13, lineHeight: 20, fontWeight: '700', color: tone.ink },
  placeTitle: { fontSize: 16, lineHeight: 22, fontWeight: '700', color: tone.ink },
  meta: { fontSize: 12, lineHeight: 18, color: tone.muted },
  small: { fontSize: 11, lineHeight: 16, color: tone.muted },
  footnote: { fontSize: 11, lineHeight: 17, color: tone.muted, textAlign: 'center' },
  brandLabel: { fontSize: 13, lineHeight: 20, fontWeight: '700', color: tone.brand },
  brandLabelLarge: { fontSize: 14, lineHeight: 21, fontWeight: '700', color: tone.brand },
  // home · week strip
  weekCard: { backgroundColor: tone.surface, borderRadius: 24, padding: 12, gap: 8 },
  weekTitle: { fontSize: 15, lineHeight: 22, fontWeight: '700', color: tone.ink },
  todayTarget: { minHeight: 44, justifyContent: 'center' },
  weekNav: { minWidth: 44, minHeight: 44, alignItems: 'center', justifyContent: 'center', marginHorizontal: -4 },
  week: { flexDirection: 'row', gap: 2 },
  day: { flex: 1, minWidth: 0, minHeight: 68, alignItems: 'center', gap: 4 },
  weekday: { fontSize: 11, lineHeight: 16, color: tone.muted },
  weekdaySelected: { color: tone.brand, fontWeight: '700' },
  dayNumber: { width: 36, height: 36, borderRadius: 13, alignItems: 'center', justifyContent: 'center' },
  selectedDay: { backgroundColor: tone.brand },
  dayLabel: { fontSize: 16, lineHeight: 24, color: tone.ink },
  selectedDayLabel: { color: tone.onBrand, fontWeight: '700' },
  scheduleDot: { width: 4, height: 4, borderRadius: 2 },
  scheduledDot: { backgroundColor: tone.brand, opacity: 0.45 },
  scheduledDotSelected: { backgroundColor: tone.brand },
  dayHeading: { flexDirection: 'row', alignItems: 'center', gap: 8, paddingTop: 2 },
  dayTitle: { fontSize: 20, lineHeight: 28, fontWeight: '700', color: tone.ink },
  countLabel: { fontSize: 12, lineHeight: 18, fontWeight: '700', color: tone.muted },
  createAction: { minHeight: 44, paddingHorizontal: 14, alignItems: 'center', justifyContent: 'center', borderRadius: 999, backgroundColor: tone.soft },
  createActionLabel: { fontSize: 13, lineHeight: 20, fontWeight: '700', color: tone.brand },
  scheduleResults: { gap: 10 },
  // day cards
  dayCard: { borderRadius: 24, backgroundColor: tone.surface },
  dayCardClip: { borderRadius: 24, overflow: 'hidden' },
  coverAction: { position: 'absolute', top: 6, right: 6, minWidth: 44, minHeight: 44, alignItems: 'center', justifyContent: 'center' },
  dayStops: { padding: 12, gap: 8 },
  detailAction: { flexDirection: 'row', alignItems: 'center', gap: 8, minHeight: 44, paddingHorizontal: 16, paddingVertical: 10, borderTopWidth: StyleSheet.hairlineWidth, borderTopColor: tone.line },
  // empty day
  emptyCard: { flexDirection: 'row', alignItems: 'center', gap: 12, padding: 14, borderRadius: 22, backgroundColor: tone.soft },
  emptyMark: { width: 52, height: 52 },
  emptyTitle: { fontSize: 16, lineHeight: 24, fontWeight: '700', color: tone.ink },
  recommendCta: { flexDirection: 'row', alignItems: 'center', gap: 14, padding: 16, borderRadius: 22, backgroundColor: tone.brand },
  recommendTitle: { fontSize: 16, lineHeight: 24, fontWeight: '700', color: tone.onBrand },
  recommendBody: { fontSize: 11, lineHeight: 17, color: tone.onBrand, opacity: 0.84 },
  methodRow: { flexDirection: 'row', alignItems: 'center', gap: 12, padding: 14, borderRadius: 20, backgroundColor: tone.surface },
  methodTitle: { fontSize: 15, lineHeight: 22, fontWeight: '700', color: tone.ink },
  // courses tab
  courseCard: { flexDirection: 'row', alignItems: 'center', gap: 12, padding: 12, borderRadius: 20, backgroundColor: tone.surface },
  courseTitle: { fontSize: 16, lineHeight: 24, fontWeight: '700', color: tone.ink },
  countBadge: { position: 'absolute', right: 5, bottom: 5, borderRadius: 999, paddingHorizontal: 6, paddingVertical: 2, backgroundColor: 'rgba(255,255,255,0.92)' },
  countBadgeLabel: { fontSize: 10, lineHeight: 14, fontWeight: '700', color: tone.brand },
  dashedAction: { flexDirection: 'row', alignItems: 'center', justifyContent: 'center', gap: 6, minHeight: 56, borderRadius: 20, borderWidth: 1, borderStyle: 'dashed', borderColor: tone.border },
  // detail
  heroCard: { borderRadius: 24, overflow: 'hidden', backgroundColor: tone.surface },
  sectionCard: { backgroundColor: tone.surface, borderRadius: 24, padding: 14, gap: 10 },
  summaryCard: { flexDirection: 'row', alignItems: 'center', gap: 12, padding: 14, borderRadius: 20, backgroundColor: tone.surface },
  whenCard: { backgroundColor: tone.surface, borderRadius: 20, paddingHorizontal: 14, paddingVertical: 4 },
  whenRow: { flexDirection: 'row', alignItems: 'center', gap: 12, minHeight: 64 },
  whenDivider: { borderBottomWidth: StyleSheet.hairlineWidth, borderBottomColor: tone.line },
  whenValue: { fontSize: 16, lineHeight: 24, fontWeight: '700', color: tone.ink },
  // form
  field: { gap: 8 },
  fieldLabel: { fontSize: 12, lineHeight: 18, fontWeight: '700', color: tone.muted },
  nameInput: { backgroundColor: tone.surface, borderRadius: 16, minHeight: 56, borderColor: tone.border, borderWidth: 1, paddingHorizontal: 16, paddingVertical: 12, fontSize: 16, color: tone.ink, fontFamily: font },
  lockedInput: { backgroundColor: c.disabledSurface },
  invalidInput: { borderColor: tone.errorInk },
  counterRow: { flexDirection: 'row', justifyContent: 'space-between', gap: 8 },
  fieldHint: { fontSize: 11, lineHeight: 17, color: tone.muted },
  fieldError: { fontSize: 12, lineHeight: 18, color: tone.errorInk },
  // notices
  notice: { gap: 12, padding: 14, borderRadius: 20 },
  noticeTitle: { fontSize: 14, lineHeight: 21, fontWeight: '700', color: tone.ink },
  noticeBody: { fontSize: 13, lineHeight: 20, color: tone.muted },
  warningNotice: { backgroundColor: tone.warnSoft },
  warningTitle: { fontSize: 14, lineHeight: 21, fontWeight: '700', color: tone.warnInk },
  readBanner: { flexDirection: 'row', alignItems: 'center', gap: 12, padding: 14, borderRadius: 20, backgroundColor: tone.warnSoft },
  readBannerText: { flex: 1, fontSize: 12, lineHeight: 18, fontWeight: '700', color: tone.warnInk },
  // chrome
  stickyAction: { paddingHorizontal: 20, paddingVertical: 12, minHeight: 80, backgroundColor: c.page, justifyContent: 'center' },
  backButton: { minWidth: 48, minHeight: 48, alignItems: 'center', justifyContent: 'center' },
  publicState: { flex: 1, padding: 24, alignItems: 'center', justifyContent: 'center', gap: 16 },
  // deletion dialog
  scrim: { flex: 1, backgroundColor: '#00000073', justifyContent: 'center', padding: 24 },
  dialog: { borderRadius: 24, padding: 20, gap: 14, maxHeight: '90%' },
  dialogCopy: { gap: 6 },
  dialogTitle: { fontSize: 19, lineHeight: 28, fontWeight: '700', color: tone.ink },
  dangerButton: { backgroundColor: tone.errorInk, borderRadius: 16, minHeight: 54, alignItems: 'center', justifyContent: 'center', padding: 12, borderWidth: 2, borderColor: tone.errorInk },
  focusedDanger: { borderColor: tone.ink },
  dangerLabel: { color: c.onCta },
  pressedAction: { opacity: 0.85 },
  disabled: { opacity: 0.5 },
});
