import { useEffect, useRef, useState, type ReactNode } from 'react';
import { AccessibilityInfo, ActivityIndicator, Alert, findNodeHandle, Image, InteractionManager, Keyboard, KeyboardAvoidingView, Platform, Pressable, ScrollView, StyleSheet, TextInput, View } from 'react-native';
import { GestureHandlerRootView } from 'react-native-gesture-handler';
import { BottomSheetScrollView, BottomSheetTextInput } from '@gorhom/bottom-sheet';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { inspectDayTimetable, type DayRecommendationItem, type DayTimetableStop } from '@pinpop/shared/day-itinerary';
import { nativePlaceCandidateTokens as c, resolveNativeKakaoOtfFamily } from '@pinpop/design-system/native';
import squirrel from '../../../assets/app-launch/squirrel.png';
import disappointed from '../../../assets/placeholders/squirrel-acorn-disappointed.png';
import { FeatureHeader } from '../../components/layout/feature-header';
import { Text } from '../../components/ui';
import { DpIcon } from '../../components/ui/dp-icon';
import { CourseButton as Button } from './course-button';
import { CourseIcon, type CourseIconName } from './course-icon';
import { DatePickerSheet, TimePickerSheet } from './date-time-sheet';
import { DragHandle, useDragReorder } from './drag-reorder';
import { PreferenceSummary } from './preference-screen';
import { CoursePlaceImages, CoursePlacePhoto } from './course-place-images';
import { LibraryPickerSheet } from './library-picker-sheet';
import { ScheduleSheet } from './schedule-sheet';
import { RoutePreviewMap } from '../map';
import { ActionList, ActionRow, Pill, RoundIcon, StopsCover, elevation, tone } from './schedule-ui';
import type { NativeCourseFlow } from './use-native-course-flow';
import { displayLocale, translateText } from '../../components/ui/localization';
import { BoardToast, type ToastNotice } from '../community-board/ui/board-toast';

const EXAMPLES = ['을지로 노포 저녁', '비 오는 날 실내 데이트', '연남 브런치 코스'] as const;
const STAY_PRESETS = [30, 60, 90, 120] as const;
const CATEGORY: Partial<Record<DayRecommendationItem['category'], string>> = { CAFE: '카페', FOOD: '맛집', EXHIBITION: '전시', POPUP: '팝업' };
const LONG_TRAVEL = 30;

/** 머무는 시간. 표시 언어의 문구로 돌려주므로 공통 `Text`에 다시 번역시키지 않아도 된다. */
const duration = (minutes: number) => {
  const hours = Math.floor(minutes / 60), rest = minutes % 60;
  return translateText(minutes < 60 ? `${minutes}분` : rest ? `${hours}시간 ${rest}분` : `${hours}시간`);
};
/** 삭제된 장소와 직접 고른 장소에는 앱이 이름·이유 자리에 안내를 넣는다. 그 안내만 번역하고 나머지는 콘텐츠로 둔다. */
const APP_PLACEHOLDERS: ReadonlySet<string> = new Set(['삭제된 장소', '직접 고른 장소', '저장한 일정의 장소']);
const displayContent = (value: string) => APP_PLACEHOLDERS.has(value) ? translateText(value) : value;
const monthDay = (date: string) => new Intl.DateTimeFormat(displayLocale(), { timeZone: 'Asia/Seoul', month: 'long', day: 'numeric', weekday: 'short' }).format(new Date(date + 'T12:00:00+09:00'));
const longDate = (date: string) => new Intl.DateTimeFormat(displayLocale(), { timeZone: 'Asia/Seoul', month: 'long', day: 'numeric', weekday: 'long' }).format(new Date(date + 'T12:00:00+09:00'));
const addMinutes = (time: string, minutes: number) => {
  const total = Number(time.slice(0, 2)) * 60 + Number(time.slice(3, 5)) + minutes;
  return String(Math.floor(total / 60) % 24).padStart(2, '0') + ':' + String(total % 60).padStart(2, '0');
};
/** Arrival of the first stop to the end of the last stay, from the timetable the screen already holds. */
function span(stops: readonly Pick<DayTimetableStop, 'arrivalTime' | 'stayMinutes'>[]): string | null {
  const first = stops[0]?.arrivalTime, last = stops.at(-1);
  if (!first || !last?.arrivalTime || last.stayMinutes === null) return first ?? null;
  return first + ' – ' + addMinutes(last.arrivalTime, last.stayMinutes);
}
const travelTotal = (stops: readonly Pick<DayTimetableStop, 'travelMinutesToNext'>[]) =>
  stops.slice(0, -1).reduce((sum, stop) => sum + (stop.travelMinutesToNext ?? 0), 0);

export function DayItineraryScreen({flow, onBack, onOpenAuth, active = true, onOverlayChange}: {
  flow: NativeCourseFlow; onBack(): void; onOpenAuth(): void; active?: boolean; onOverlayChange?: (open: boolean) => void;
}) {
  const {controller, state} = flow, day = controller.day, value = state.day, draft = value.draft;
  const insets = useSafeAreaInsets(), inputRef = useRef<TextInput>(null), messageRef = useRef<TextInput>(null);
  const errorRef = useRef<View>(null);
  const [sheet, setSheet] = useState<'date' | 'start' | number | null>(null), [search, setSearch] = useState('');
  const [clock, setClock] = useState(Date.now);
  const [mode, setMode] = useState<'overview' | 'order'>('overview');
  const [editing, setEditing] = useState<number | null>(null);
  const [orderBaseline, setOrderBaseline] = useState<{ end: string | null; travel: number } | null>(null);
  const [toast, setToast] = useState<ToastNotice | null>(null);
  const current = active && flow.visible !== false && flow.available;
  const parentBlocked = ['preparing', 'pending', 'unknown'].includes(state.operation.phase);
  const busy = !current || parentBlocked || value.phase === 'loading' || value.phase === 'saving' || value.phase === 'unknown';
  const disabledRetry = value.retryAt !== null && value.retryAt > Math.max(clock, Date.now());
  const editingItem = editing !== null ? draft?.items[editing] : undefined;
  useEffect(() => {onOverlayChange?.(sheet !== null || state.picker.open || editingItem !== undefined); return () => onOverlayChange?.(false);}, [sheet, state.picker.open, editingItem, onOverlayChange]);
  useEffect(() => {if (!current) {setSheet(null); setEditing(null);}}, [current, value.owner]);
  useEffect(() => {if (draft === null) {setMode('overview'); setEditing(null);}}, [draft === null]);
  useEffect(() => {
    if (!current || !value.message) return;
    AccessibilityInfo.announceForAccessibility(translateText(value.message));
    const task = InteractionManager.runAfterInteractions(() => {if (value.phase === 'error') {inputRef.current?.focus(); const handle = errorRef.current ? findNodeHandle(errorRef.current) : null; if (handle !== null) AccessibilityInfo.setAccessibilityFocus(handle);}});
    return () => task.cancel();
  }, [current, value.message, value.phase]);
  useEffect(() => {
    if (!current || !value.retryAt || value.retryAt <= Date.now()) return;
    const timer = setTimeout(() => setClock(Date.now()), Math.min(2147483647, value.retryAt - Date.now())); return () => clearTimeout(timer);
  }, [current, value.retryAt, clock]);
  const reorder = useDragReorder({ ids: draft?.items.map(item => item.candidateId) ?? [], locked: busy,
    onCommit: (id, to) => { const from = draft?.items.findIndex(item => item.candidateId === id) ?? -1; if (from >= 0) day.move(from, to); } });
  const closeSheet = () => {Keyboard.dismiss(); setSheet(null); InteractionManager.runAfterInteractions(() => messageRef.current?.focus());};
  const action = (work: () => void) => {Keyboard.dismiss(); work();};
  const detail = value.detail;
  const readonly = state.view.kind === 'schedule' && detail?.kind === 'DAY_ITINERARY' && !draft;
  const placeOnly = value.result?.kind === 'PLACE';
  const status = value.result?.status;
  let overlaps = false;
  try {overlaps = !!draft?.stops.length && inspectDayTimetable(draft.stops).length > 0;} catch {overlaps = true;}
  const knownCards = draft?.items.flatMap(item => (value.savedCards[item.candidateId] ?? item.cardId) ? [value.savedCards[item.candidateId] ?? item.cardId!] : []) ?? [];
  const duplicateCards = new Set(knownCards).size !== knownCards.length;
  const stopIds = draft?.items.flatMap(item => item.cardId && item.name !== '삭제된 장소' ? [item.cardId] : []) ?? [];
  const contentHidden = sheet !== null || state.picker.open || editingItem !== undefined;
  const ordering = mode === 'order' && !!draft && !placeOnly && !readonly && value.screen !== 'input';
  const enterOrder = () => { if (!draft) return; setOrderBaseline({ end: span(draft.stops)?.split(' – ')[1] ?? null, travel: travelTotal(draft.stops) }); setMode('order'); };
  const header = <FeatureHeader appearance="my-room" title={readonly ? '내 하루 일정' : ordering ? '순서 편집' : '일정 만들기'} leading={<Pressable accessibilityRole="button" accessibilityLabel={translateText('뒤로가기')}
    disabled={!active || contentHidden} onPress={() => action(ordering ? () => setMode('overview') : onBack)} style={styles.target}><DpIcon name="back" /></Pressable>} />;
  if (!flow.available) return <View style={styles.root}>{header}<View style={styles.body}><Text style={styles.subtitle}>로그인하면 나의 장소와 하루 일정을 추천받을 수 있어요.</Text><Button label="로그인 확인" onPress={onOpenAuth} /></View></View>;

  const inputScreen = !readonly && value.screen === 'input';
  const loading = value.phase === 'loading';
  const topNotices = <>
    {state.operation.message && <View style={[styles.banner, state.operation.phase === 'unknown' && styles.bannerWarning]}>
      {state.operation.phase === 'unknown' && <CourseIcon name="alert" size={18} color={tone.warnInk} />}
      <Text accessibilityRole="alert" style={[styles.bannerText, state.operation.phase === 'unknown' && styles.bannerTextWarning]}>{state.operation.message}</Text>
    </View>}
    {state.operation.phase === 'unknown' && <Button label="같은 요청으로 삭제 결과 확인" disabled={!current} onPress={() => void controller.retryMutation()} />}
    {value.message && <View ref={errorRef} accessible accessibilityRole="alert" style={[styles.banner, value.phase === 'unknown' && styles.bannerWarning]}>
      {value.phase === 'unknown' && <CourseIcon name="alert" size={18} color={tone.warnInk} />}
      <Text testID="day-message" style={[styles.bannerText, value.phase === 'unknown' && styles.bannerTextWarning]}>{value.message}</Text>
    </View>}
  </>;

  // ── N4 · input ─────────────────────────────────────────────────
  const renderInput = () => <>
    <View style={styles.intro}>
      <Text style={styles.display}>{'어떤 하루를\n보내고 싶나요?'}</Text>
      <Text style={styles.subtitle}>장소 하나도, 여러 곳을 도는 하루도 괜찮아요</Text>
    </View>
    <View style={styles.queryBox}>
      <TextInput ref={inputRef} testID="day-query" accessibilityLabel={translateText('추천받고 싶은 장소나 하루 일정')} multiline maxLength={1000} editable={!busy}
        value={value.input.query} onChangeText={query => day.input({query})} placeholder={translateText('예: 성수에서 점심 먹고 서울숲과 책방을 들르는 하루')}
        placeholderTextColor={Platform.OS === 'android' ? c.textSecondary : undefined} style={styles.queryInput} />
      <Text style={styles.counter}>{[...value.input.query].length} / 1000</Text>
    </View>
    <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={styles.examples} keyboardShouldPersistTaps="handled">
      {EXAMPLES.map(example => <Pressable key={example} accessibilityRole="button" accessibilityLabel={translateText(`${example} 예시로 채우기`)} disabled={busy}
        // 칩에는 표시 언어의 예시를 보여 주고, 입력에는 언어와 무관하게 같은 원문을 넣는다.
        onPress={() => day.input({query: example})} cssInterop={false} style={({pressed}) => [styles.example, pressed && styles.pressed]}>
        <Text style={styles.exampleText}>{example}</Text>
      </Pressable>)}
    </ScrollView>
    {state.preference.saved && <PreferenceSummary text={state.preference.saved} onEdit={() => controller.editPreference()} disabled={busy} />}
    <View style={styles.field}>
      <Text style={styles.fieldLabel}>지역 <Text style={styles.fieldOptional}>· 선택</Text></Text>
      <TextInput testID="day-region" accessibilityLabel={translateText('추천 지역')} value={value.input.region ?? ''} editable={!busy} maxLength={80}
        onChangeText={region => day.input({region})} placeholder={translateText('지역 · 지정한 장소에서 알 수 있으면 생략 가능')}
        placeholderTextColor={Platform.OS === 'android' ? c.textSecondary : undefined} style={styles.textField} />
    </View>
    <View style={styles.field}>
      <Text style={styles.fieldLabel}>어디서 찾을까요?</Text>
      <View style={styles.segment}>{(['MY_PLACES', 'ALL_PLACES'] as const).map(scope =>
        <ScopeOption key={scope} label={scope === 'MY_PLACES' ? '내 저장 장소' : '전체 장소'} selected={value.input.scope === scope}
          disabled={busy} onPress={() => day.input({scope})} />)}</View>
      <Text style={styles.note}>내 저장 장소 밖의 후보는 동의 후에 찾아요. 질문을 비우면 저장한 취향을 사용해요.</Text>
    </View>
  </>;

  // ── N10 · recommending ─────────────────────────────────────────
  const renderLoading = () => <View style={styles.loading}>
    <Image accessible={false} source={squirrel} resizeMode="contain" style={styles.loadingArt} />
    <Text accessibilityLiveRegion="polite" style={styles.loadingTitle}>어울리는 하루를 찾고 있어요</Text>
    <Text style={[styles.subtitle, styles.center]}>{'저장한 취향과 장소 정보를 살펴보고 있어요\n잠시만 기다려 주세요'}</Text>
    <ActivityIndicator color={c.cta} accessibilityLabel={translateText('장소와 일정을 확인하고 있어요.')} />
    <View style={styles.steps}>{['저장한 장소와 취향 살펴보기', '조건에 맞는 곳 고르기', '동선과 시간 짜기'].map(step =>
      <View key={step} style={styles.stepRow}><View style={styles.stepDot} /><Text style={styles.stepText}>{step}</Text></View>)}</View>
  </View>;

  // ── timeline pieces (N6 · N7) — plain render helpers so the whole tree stays inspectable ──
  const rail = (first: boolean, last: boolean) => <View style={styles.railColumn}>
    <View style={[styles.railLine, first && styles.railHidden]} /><View style={styles.railDot} /><View style={[styles.railLine, last && styles.railHidden]} />
  </View>;
  const leg = (minutes: number | null, key: string) => <View key={key} style={styles.legRow}>
    <View style={styles.legSpacer} />
    <View style={styles.railColumn}><View style={styles.railLine} /></View>
    <CourseIcon name="route" size={12} color={minutes !== null && minutes > LONG_TRAVEL ? tone.warnInk : tone.muted} />
    <Text style={[styles.legText, minutes !== null && minutes > LONG_TRAVEL && styles.legLong]} translate={false}>
      {translateText(minutes === null ? '예상 이동 미정' : `예상 이동 ${minutes}분`) + (minutes !== null && minutes > LONG_TRAVEL ? ' · ' + translateText('이동이 길어요') : '')}
    </Text>
  </View>;
  const photo = (cardId: string | null) => cardId ? <CoursePlacePhoto cardId={cardId} fallbackUri={null} size={46} /> :
    <View style={styles.photoBlank}><CourseIcon name="pin" size={18} color={tone.brand} /></View>;

  const renderDraftStop = (item: DayRecommendationItem, index: number, items: readonly DayRecommendationItem[]) => {
    const stop = draft!.stops[index], last = index === items.length - 1;
    const category = CATEGORY[item.category];
    const meta = [category ? translateText(category) : null, stop?.stayMinutes ? duration(stop.stayMinutes) + ' ' + translateText('머무름') : null, item.cardId ? null : translateText('저장하면 보관함에 추가')].filter(Boolean).join(' · ');
    return <View key={item.candidateId} testID={'day-stop-' + index}>
      <Pressable accessibilityRole="button" accessibilityLabel={displayContent(item.name) + ' ' + translateText('시간·머무는 시간 편집')} disabled={busy || placeOnly}
        onPress={() => { Keyboard.dismiss(); setEditing(index); }} cssInterop={false} style={({pressed}) => [styles.stopRow, pressed && styles.pressed]}>
        {!placeOnly && <Text style={styles.stopTime}>{stop?.arrivalTime ?? '정하기'}</Text>}
        {!placeOnly && rail(index === 0, last)}
        {photo(item.cardId)}
        <View style={styles.grow}>
          <Text numberOfLines={1} style={styles.stopName} translate={false}>{displayContent(item.name)}</Text>
          <Text numberOfLines={placeOnly ? 3 : 1} style={styles.stopMeta} translate={false}>{placeOnly ? displayContent(item.reason) : meta || (item.address ?? translateText('주소 정보 없음'))}</Text>
        </View>
        {!placeOnly && <CourseIcon name="chevron" size={16} color={tone.muted} />}
      </Pressable>
      {value.result?.issues.some(issue => issue.code === 'PLACE_SELECTION_REQUIRED') && <View style={styles.inlineAction}>
        <Button compact variant="secondary" contentLabel label={displayContent(item.name) + ' ' + translateText(day.isConfirmed(item) ? '확정 해제' : '이 장소로 확정')} accessibilityState={{selected: day.isConfirmed(item)}} disabled={busy} onPress={() => day.confirm(item)} />
      </View>}
      {!placeOnly && !last && leg(stop?.travelMinutesToNext ?? null, 'leg')}
    </View>;
  };

  // ── N6 · N11 · N12 · result overview ────────────────────────────
  const statusLabel = status === 'READY' ? placeOnly ? '추천 장소' : '하루 일정 초안' : status === 'PARTIAL' ? '아직 완성되지 않은 추천' : status === 'EMPTY' ? '조건에 맞는 장소가 없어요' : '조건을 확인해주세요';
  const backToConditions = () => { day.conditions(); controller.recommendationConditions(); };
  const timesMissing = () => {
    try {return !draft || inspectDayTimetable(draft.stops).some(issue => issue.code === 'TIME_REQUIRED');} catch {return true;}
  };
  // Missing or overlapping visit times keep the save button pressable; pressing it says what to fix instead.
  const askForTimes = () => setToast({icon: 'clock', revision: (toast?.revision ?? 0) + 1, ...(timesMissing()
    ? {message: '방문 시각을 정해주세요', detail: '시작 시각을 정하면 다음 장소 시각이 이어서 채워져요.', action: {label: '시작 시각 정하기'}}
    : {message: '방문 시각이 겹쳐요', detail: '체류·이동 시간이 겹치지 않게 맞춰주세요.', action: {label: '순서·시간 편집'}})});
  const renderResult = () => <>
    {status === 'EMPTY' && !draft ? <View style={styles.emptyHero}>
      <Image accessible={false} source={disappointed} resizeMode="contain" style={styles.emptyArt} />
      <Text testID="day-status" style={styles.loadingTitle}>{statusLabel}</Text>
      <Text style={[styles.subtitle, styles.center]}>{'지금 조건에 맞는 장소를 찾지 못했어요\n지역이나 범위를 넓혀보세요'}</Text>
    </View> : (status || draft) && <View style={styles.intro}>
      {status ? <Text testID="day-status" style={styles.eyebrow}>{statusLabel}</Text> : <Text style={styles.eyebrow}>하루 일정 수정</Text>}
      {draft && !placeOnly ? <View style={styles.titleRow}>
        <TextInput ref={messageRef} accessibilityLabel={translateText('일정 이름')} value={draft.name} maxLength={80} editable={!busy} onChangeText={name => day.edit({name})} style={styles.titleInput} />
        <CourseIcon name="edit" size={16} color={tone.muted} />
      </View> : <Text style={styles.title}>{placeOnly ? '이 장소들은 어때요?' : '조건을 조금만 더 알려주세요'}</Text>}
    </View>}
    {draft && !placeOnly && <View style={styles.metaRow}>
      <MetaButton icon="calendar" label={translateText('날짜') + ' ' + draft.date} text={monthDay(draft.date)} disabled={busy} onPress={() => {Keyboard.dismiss(); setSheet('date');}} />
      <MetaButton icon="clock" label={translateText(draft.stops[0]?.arrivalTime ? '시작 시각' : '시작 시각 정하기') + (draft.stops[0]?.arrivalTime ? ' ' + draft.stops[0].arrivalTime : '')} text={span(draft.stops) ?? translateText('시작 시각 정하기')}
        disabled={busy || !draft.stops.length} onPress={() => {Keyboard.dismiss(); setSheet('start');}} />
      <Pill icon="pin" label={draft.items.length + '곳'} />
    </View>}
    {value.result?.issues.map((issue, i) => <View key={i} style={styles.issueCard}>
      <CourseIcon name={issue.code === 'SCOPE_CONFIRMATION_REQUIRED' ? 'globe' : 'info'} size={16} color={tone.brand} />
      <View style={styles.grow}><Text style={styles.issueText} translate={false}>{issue.message}</Text>
        {issue.code === 'SCOPE_CONFIRMATION_REQUIRED' && <>
          <Text style={styles.note}>전체 장소에서 찾은 곳은 일정을 저장할 때 내 보관함에도 함께 추가돼요.</Text>
          <View style={styles.issueAction}><Button compact label="내 장소 밖에서도 찾아보기" disabled={busy || disabledRetry || day.locked()}
            onPress={() => action(() => void day.recommend(undefined, true))} /></View>
        </>}
      </View>
    </View>)}
    {draft && !placeOnly && current && <RoutePreviewMap stops={draft.items.map(item => ({ id: item.candidateId, coordinate: item.coordinate }))}
      selectedId={editingItem?.candidateId ?? null} />}
    {draft && <CoursePlaceImages flow={flow} cardIds={stopIds}>
      <View style={[styles.timelineCard, elevation.soft]}>{draft.items.map((item, i, items) => renderDraftStop(item, i, items))}</View>
    </CoursePlaceImages>}
    {!placeOnly && draft && <>
      {duplicateCards && <Text accessibilityRole="alert" style={styles.error}>같은 장소가 중복됐어요. 하나를 빼주세요.</Text>}
      {overlaps && <Text accessibilityRole="alert" style={styles.error}>방문 시각을 정하고 체류·이동 시간이 겹치지 않게 맞춰주세요.</Text>}
      <View style={styles.hintRow}><CourseIcon name="info" size={14} color={tone.muted} /><Text style={styles.hintText}>이동 시간은 예상값이고 영업시간은 확인되지 않았어요</Text></View>
      <Text testID="day-save-progress" style={styles.note}>새 장소 {draft.items.filter(item => !item.cardId && !value.savedCards[item.candidateId]).length}곳을 내 보관함에 추가하고 일정을 저장합니다. 완료한 장소 {Object.keys(value.savedCards).length}곳은 다시 저장하지 않아요.</Text>
    </>}
    {value.choice && <View style={[styles.choiceCard, elevation.soft]}><Text style={styles.stopName}>장소의 이름과 주소를 확인해주세요</Text>
      <TextInput accessibilityLabel={translateText('저장할 장소 다시 검색')} value={search} onChangeText={setSearch} style={styles.textField} />
      <Button compact label="다시 찾기" disabled={busy} onPress={() => void day.find(value.choice!.targetId, search)} />
      {value.choice.candidates.map(candidate => <View key={candidate.candidateId} style={styles.candidate}>
        <Text style={styles.stopName} translate={false}>{candidate.name}</Text><Text style={styles.stopMeta} translate={false}>{candidate.roadAddress ?? candidate.lotAddress}</Text>
        <Button compact variant="secondary" contentLabel label={candidate.name + ' ' + translateText('선택')} disabled={busy} onPress={() => day.choose(candidate)} />
        {candidate.identityOptions.map(option => <Button compact variant="secondary" key={option.placeId} contentLabel label={option.name + ' ' + translateText('기존 장소에 연결')} disabled={busy} onPress={() => day.choose(candidate, {kind: 'EXISTING', placeId: option.placeId, cardId: option.cardId, expectedRevision: option.revision})} />)}
      </View>)}<Button variant="tertiary" label="장소 확인 닫기" onPress={() => day.closeChoice()} /></View>}
    {status === 'EMPTY' && !draft && <View style={styles.suggestions}>
      <SuggestionRow icon="pin" title="지역·조건 바꾸기" body="질문이나 지역을 넓혀서 다시 찾아요" disabled={!current || day.locked()} onPress={backToConditions} />
      <SuggestionRow icon="globe" title="전체 장소에서 찾기" body="내 저장 장소 밖도 포함해요" disabled={!current || day.locked()}
        onPress={() => { backToConditions(); day.input({scope: 'ALL_PLACES'}); }} />
      {state.preference.saved && <SuggestionRow icon="sliders" title="취향 다시 고르기" body="저장한 취향을 바꿔요" disabled={!current || day.locked()} onPress={() => controller.editPreference()} />}
    </View>}
    {value.phase === 'unavailable' && <Button variant="secondary" label="기존 추천 화면으로 돌아가기" disabled={!current || parentBlocked} onPress={() => controller.useLegacyRecommendation()} />}
    {value.phase === 'error' && draft?.scheduleId && <Button variant="secondary" label="작성 내용을 유지하고 최신 일정 확인" disabled={!current || parentBlocked} onPress={() => void day.reconcile()} />}
    {['error', 'unavailable'].includes(value.phase) && !draft?.scheduleId && <Button label="추천 다시 요청" disabled={!current || disabledRetry || day.locked()} onPress={() => void day.recommend()} />}
    {!(status === 'EMPTY' && !draft) && <Button variant="tertiary" label="입력·조건 다시 보기" disabled={!current || day.locked()} onPress={backToConditions} />}
  </>;

  // ── N8 · order editing ──────────────────────────────────────────
  const renderOrder = () => {
    const nowEnd = span(draft!.stops)?.split(' – ')[1] ?? null, nowTravel = travelTotal(draft!.stops);
    const endChanged = orderBaseline !== null && orderBaseline.end !== nowEnd, travelChanged = orderBaseline !== null && orderBaseline.travel !== nowTravel;
    return <GestureHandlerRootView style={styles.orderStack}>
      <View style={styles.hintCard}><CourseIcon name="info" size={14} color={tone.brand} /><Text style={styles.hintCardText}>길게 눌러 끌면 순서가 바뀌고, 뒤 방문 시각은 체류·이동 시간에 맞춰 다시 계산돼요</Text></View>
      <CoursePlaceImages flow={flow} cardIds={stopIds}>
        <View ref={reorder.viewport} {...reorder.viewportProps}>
          <ScrollView ref={reorder.scroll} nestedScrollEnabled contentContainerStyle={styles.orderList} {...reorder.scrollProps}>
            {reorder.order.map(id => {
              const index = draft!.items.findIndex(item => item.candidateId === id), item = draft!.items[index]!, stop = draft!.stops[index];
              return <View key={id} testID={'day-order-' + index} onLayout={event => reorder.rowLayout(id)(event.nativeEvent.layout)}
                style={[styles.orderRow, elevation.soft, reorder.dragging === id && styles.orderRowDragging]}>
                <Pressable accessibilityRole="button" accessibilityLabel={displayContent(item.name) + ' ' + translateText('빼기')} disabled={busy} onPress={() => day.remove(item.candidateId)} style={styles.orderRemove}>
                  <RoundIcon name="minus" size={26} iconSize={14} background={tone.errorSoft} color={tone.errorInk} />
                </Pressable>
                {photo(item.cardId)}
                <View style={styles.grow}>
                  <Text numberOfLines={1} style={styles.stopName} translate={false}>{displayContent(item.name)}</Text>
                  <Text numberOfLines={1} style={styles.stopMeta} translate={false}>{[stop?.arrivalTime, stop?.stayMinutes ? duration(stop.stayMinutes) : null].filter(Boolean).join(' · ') || translateText('시간 미정')}</Text>
                </View>
                <DragHandle enabled={!busy} {...reorder.handle(id)}><View style={styles.handle} accessible accessibilityRole="adjustable" accessibilityLabel={displayContent(item.name) + ' ' + translateText('방문 순서')}
                  accessibilityValue={{ min: 1, max: draft!.items.length, now: index + 1 }} accessibilityHint={translateText('길게 눌러 끌거나 위·아래 이동 동작을 사용하세요.')}
                  accessibilityActions={[{ name: 'increment', label: translateText('다음 순서로') }, { name: 'decrement', label: translateText('이전 순서로') }]}
                  onAccessibilityAction={event => { if (busy) return; const to = index + (event.nativeEvent.actionName === 'increment' ? 1 : -1); day.move(index, to); AccessibilityInfo.announceForAccessibility(translateText('방문 순서를 변경했어요.')); }}>
                  <CourseIcon name="handle" size={20} color={tone.muted} /></View></DragHandle>
              </View>;
            })}
          </ScrollView>
        </View>
      </CoursePlaceImages>
      {reorder.dragging && <Pressable accessibilityRole="button" accessibilityLabel={translateText('순서 이동 취소')} style={styles.cancelDrag} onPress={() => reorder.finish(false)}><Text style={styles.note}>이동 취소</Text></Pressable>}
      <Pressable accessibilityRole="button" accessibilityLabel={translateText('보관함 장소 추가·교체')} disabled={busy || draft!.items.length >= 10}
        onPress={() => controller.openLibraryPicker()} cssInterop={false} style={({pressed}) => [styles.dashed, (busy || draft!.items.length >= 10) && styles.disabled, pressed && styles.pressed]}>
        <CourseIcon name="plus" size={16} color={tone.brand} /><Text style={styles.dashedText}>보관함에서 장소 추가</Text>
      </Pressable>
      {(endChanged || travelChanged) && <View style={styles.changeSummary}>
        <CourseIcon name="clock" size={14} color={tone.warnInk} />
        <Text style={styles.changeText} translate={false}>{[endChanged ? translateText('끝나는 시각') + ' ' + (orderBaseline!.end ?? translateText('미정')) + ' → ' + (nowEnd ?? translateText('미정')) : null,
          travelChanged ? translateText(`이동 ${orderBaseline!.travel}분`) + ' → ' + translateText(`${nowTravel}분`) : null].filter(Boolean).join(' · ')}</Text>
      </View>}
      {duplicateCards && <Text accessibilityRole="alert" style={styles.error}>같은 장소가 중복됐어요. 하나를 빼주세요.</Text>}
    </GestureHandlerRootView>;
  };

  // ── N7 · saved day detail ───────────────────────────────────────
  const renderDetail = () => {
    const stops = detail!.timetable!.stops, course = detail!.schedule.course;
    return <CoursePlaceImages flow={flow} cardIds={stops.map(stop => stop.cardId)}>
      <View style={[styles.heroCard, elevation.raised]}>
        <StopsCover stops={course.stops} height={152} eyebrow={longDate(detail!.schedule.plannedForDate)} title={course.name}
          chips={[span(stops), stops.length + '곳', `이동 ${travelTotal(stops)}분`].filter((chip): chip is string => chip !== null)} />
      </View>
        <View style={[styles.timelineCard, elevation.soft]}>
          {stops.map((stop, i) => {
            const place = course.stops[i]!, removed = place.availability === 'REMOVED';
            const name = removed ? translateText('삭제된 장소') : 'name' in place.place ? place.place.name : place.place.displayName;
            return <View key={stop.cardId}>
              <Pressable accessibilityRole="button" accessibilityLabel={name + ' ' + translateText('상세 보기')} disabled={!current || removed} onPress={() => controller.openPlaceDetail(stop.cardId)}
                cssInterop={false} style={({pressed}) => [styles.stopRow, pressed && styles.pressed]}>
                <Text style={styles.stopTime}>{stop.arrivalTime}</Text>
                {rail(i === 0, i === stops.length - 1)}
                {removed ? <View style={styles.photoBlank}><CourseIcon name="minus" size={18} color={tone.muted} /></View> : photo(stop.cardId)}
                <View style={styles.grow}>
                  <Text numberOfLines={1} style={[styles.stopName, removed && styles.removed]} translate={false}>{name}</Text>
                  <Text numberOfLines={1} style={styles.stopMeta} translate={false}>{translateText('체류') + ' ' + duration(stop.stayMinutes)}</Text>
                </View>
                {!removed && <CourseIcon name="chevron" size={16} color={tone.muted} />}
              </Pressable>
              {i < stops.length - 1 && leg(stop.travelMinutesToNext, 'leg')}
            </View>;
          })}
          <View style={styles.cardFoot}><CourseIcon name="info" size={14} color={tone.brand} /><Text style={styles.cardFootText}>영업시간과 휴무는 방문 전에 확인해 주세요</Text></View>
        </View>
      <ActionList>
        <ActionRow icon="refresh" label="이 일정으로 다시 만들기" disabled={!current || parentBlocked} onPress={() => day.editDetail(true)} />
        <ActionRow icon="trash" label="일정 삭제" danger last disabled={!current || parentBlocked} onPress={() => {void controller.askDeleteSchedule(detail!.schedule.scheduleId).then(() => {
          if (controller.getSnapshot().deletion) Alert.alert(translateText('일정을 삭제할까요?'), translateText('저장한 장소는 보관함에 남아요.'), [{text: translateText('취소'), style: 'cancel', onPress: () => controller.cancelDeletion()}, {text: translateText('삭제'), style: 'destructive', onPress: () => void controller.confirmDeletion()}]);
        });}} />
      </ActionList>
    </CoursePlaceImages>;
  };

  let body: ReactNode, footer: ReactNode = null, light = false;
  if (inputScreen) {
    light = true; body = renderInput();
    footer = <>
      <Button testID="day-recommend" label={disabledRetry ? '잠시 후 다시 시도' : '추천받기'} disabled={busy || disabledRetry} onPress={() => action(() => void day.recommend())} />
      <Button variant="tertiary" label="보관한 장소로 직접 고를래요" disabled={busy} onPress={() => controller.switchCreationMethod('manual')} />
    </>;
  } else if (loading && !readonly) {
    light = true; body = renderLoading();
    footer = <>
      <Button label="추천받는 중" disabled onPress={() => undefined} />
      <Button variant="tertiary" label="조건으로 돌아가기" disabled={!current || day.locked()} onPress={backToConditions} />
    </>;
  } else if (readonly && detail?.timetable) {
    body = renderDetail();
    footer = <Button label="일정·시간표 수정" disabled={!current || parentBlocked} onPress={() => day.editDetail()} />;
  } else if (ordering) {
    body = renderOrder();
    footer = <Button label="완료" disabled={!current} onPress={() => setMode('overview')} />;
  } else if (!readonly) {
    body = renderResult();
    if (placeOnly && draft) footer = <Button label="이 장소들로 일정 만들기" disabled={busy || !draft.items.length} onPress={() => day.toDay()} />;
    else if (draft) footer = <View style={styles.footerRow}>
      <View style={styles.grow}><Button variant="secondary" label="순서·시간 편집" disabled={busy || !draft.items.length} onPress={enterOrder} /></View>
      <View style={styles.grow}><Button testID="day-save" label={value.phase === 'saving' ? '저장 중' : value.phase === 'unknown' ? '같은 요청으로 저장 결과 확인' : '일정 저장'}
        disabled={!current || value.phase === 'loading' || value.phase === 'saving' || value.choice !== null || value.phase !== 'unknown' && !day.canSave() && !day.needsTimes()}
        accessibilityState={{busy: value.phase === 'saving'}} onPress={() => action(() => value.phase !== 'unknown' && day.needsTimes() ? askForTimes() : void day.save())} /></View>
    </View>;
  }

  const editStop = editingItem && draft ? draft.stops[editing!] : undefined;
  return <KeyboardAvoidingView testID="day-itinerary-screen" style={[styles.root, light && styles.rootLight]} behavior={Platform.OS === 'ios' ? 'padding' : 'height'}>
    <View style={styles.fill} accessibilityElementsHidden={contentHidden} importantForAccessibility={contentHidden ? 'no-hide-descendants' : 'auto'}>
    {header}<ScrollView keyboardShouldPersistTaps="handled" contentContainerStyle={[styles.body, light && styles.bodyLight]} scrollEnabled={!reorder.dragging}>
      {topNotices}
      {body}
    </ScrollView>
    {footer !== null && <View style={[styles.footer, light && styles.footerLight, {paddingBottom: Math.max(20, insets.bottom)}]}>{footer}</View>}
    <BoardToast testID="day-toast" notice={current ? toast : null} bottom={Math.max(20, insets.bottom) + 12 + 52 + 8} onHide={() => setToast(null)}
      onAction={() => { setToast(null); if (!draft?.stops.length) return; if (timesMissing()) { Keyboard.dismiss(); setSheet('start'); } else enterOrder(); }} />
    </View>
    {current && sheet === 'date' && draft && <DatePickerSheet value={draft.date} onClose={closeSheet} onApply={date => {day.edit({date}); closeSheet();}} />}
    {current && (sheet === 'start' || typeof sheet === 'number') && draft && <TimePickerSheet value={draft.stops[typeof sheet === 'number' ? sheet : 0]?.arrivalTime ?? null} onClose={closeSheet}
      onApply={time => {if (sheet === 'start') {if (time) day.start(time);} else if (typeof sheet === 'number') day.arrival(sheet, time); closeSheet();}} />}
    {current && editingItem && editStop !== undefined && <ScheduleSheet contentTitle title={(editing! + 1) + '. ' + displayContent(editingItem.name)} detent={0} snapPoints={['60%', '94%']}
      onClose={() => { Keyboard.dismiss(); setEditing(null); }} footer={<Button label="완료" onPress={() => { Keyboard.dismiss(); setEditing(null); }} />}>
      <BottomSheetScrollView enableFooterMarginAdjustment keyboardShouldPersistTaps="handled" contentContainerStyle={styles.sheetBody}>
        <View style={styles.sheetPlace}>
          <View style={styles.grow}><Text style={styles.stopMeta} translate={false}>{[CATEGORY[editingItem.category] ? translateText(String(CATEGORY[editingItem.category])) : null, editingItem.address].filter(Boolean).join(' · ') || translateText('주소 정보 없음')}</Text>
            {editingItem.reason ? <Text style={styles.reason} translate={false}>{displayContent(editingItem.reason)}</Text> : null}</View>
        </View>
        <Pressable accessibilityRole="button" accessibilityLabel={editStop.arrivalTime ? translateText('방문 시각') + ' ' + editStop.arrivalTime : translateText('방문 시각 정하기')} disabled={busy}
          onPress={() => { const index = editing!; setEditing(null); setSheet(index); }} style={[styles.sheetRow, styles.sheetDivider]}>
          <Text style={[styles.sheetLabel, styles.grow]}>도착 시각</Text><Text style={styles.sheetValue}>{editStop.arrivalTime ?? '정하기'}</Text>
          <CourseIcon name="chevron" size={16} color={tone.muted} />
        </Pressable>
        <View style={[styles.sheetSection, styles.sheetDivider]}>
          <Text style={styles.sheetLabel}>머무는 시간</Text>
          <View style={styles.presets}>{STAY_PRESETS.map(minutes => {
            const selected = editStop.stayMinutes === minutes;
            return <Pressable key={minutes} accessibilityRole="radio" accessibilityLabel={duration(minutes)} accessibilityState={{checked: selected, disabled: busy}} disabled={busy}
              onPress={() => day.duration(editing!, {stayMinutes: minutes})} style={[styles.preset, selected && styles.presetOn]}>
              <Text style={[styles.presetText, selected && styles.presetTextOn]}>{duration(minutes)}</Text>
            </Pressable>;
          })}</View>
          <View style={styles.inlineField}><Text style={[styles.note, styles.grow]}>직접 입력</Text>
            <BottomSheetTextInput accessibilityLabel={displayContent(editingItem.name) + ' ' + translateText('체류 시간 분')} keyboardType="number-pad" editable={!busy}
              value={editStop.stayMinutes === null ? '' : String(editStop.stayMinutes)}
              onChangeText={text => day.duration(editing!, {stayMinutes: /^\d+$/.test(text) ? Number(text) : null})} style={styles.numberInput} />
            <Text style={styles.note}>분</Text></View>
        </View>
        {editing! < draft!.items.length - 1 && <View style={[styles.sheetSection, styles.sheetDivider]}>
          <View style={styles.inlineField}><Text style={[styles.sheetLabel, styles.grow]}>다음 장소까지 예상 이동</Text>
            <BottomSheetTextInput accessibilityLabel={displayContent(editingItem.name) + ' ' + translateText('다음 장소까지 예상 이동 분')} keyboardType="number-pad" editable={!busy}
              value={editStop.travelMinutesToNext === null ? '' : String(editStop.travelMinutesToNext)}
              onChangeText={text => day.duration(editing!, {travelMinutesToNext: /^\d+$/.test(text) ? Number(text) : null})} style={styles.numberInput} />
            <Text style={styles.note}>분</Text></View>
          {(editStop.travelMinutesToNext ?? 0) > LONG_TRAVEL && <Text style={styles.warnText}>이동이 길어요. 가까운 장소로 바꾸거나 시간을 조정할 수 있어요.</Text>}
        </View>}
        <SheetAction icon="refresh" label="보관함에서 바꾸기" disabled={busy} onPress={() => { setEditing(null); controller.openLibraryPicker(); }} />
        {editingItem.cardId && <SheetAction icon="info" label="장소 상세 보기" disabled={busy || editingItem.name === '삭제된 장소'}
          onPress={() => { const id = editingItem.cardId!; setEditing(null); controller.openPlaceDetail(id); }} />}
        <SheetAction icon="trash" label="일정에서 빼기" danger disabled={busy} onPress={() => { const id = editingItem.candidateId; setEditing(null); day.remove(id); }} />
      </BottomSheetScrollView>
    </ScheduleSheet>}
    {current && state.picker.open && draft && <LibraryPickerSheet flow={flow} selection={{cardIds: draft.items.flatMap(item => item.cardId ? [item.cardId] : []), total: draft.items.length,
      toggle: id => {const item = draft.items.find(p => p.cardId === id); if (item) day.remove(item.candidateId); else {const added = state.library.find(p => p.cardId === id); if (added) day.add(added);}}}} />}
  </KeyboardAvoidingView>;
}

function ScopeOption({ label, selected, disabled, onPress }: Readonly<{ label: string; selected: boolean; disabled: boolean; onPress: () => void }>) {
  return <Pressable accessibilityRole="radio" accessibilityLabel={translateText(label)} accessibilityState={{checked: selected, disabled}} disabled={disabled}
    onPress={onPress} style={[styles.scope, selected && [styles.scopeOn, elevation.soft]]}>
    <Text style={[styles.scopeText, selected && styles.scopeTextOn]}>{label}</Text>
  </Pressable>;
}
function MetaButton({ icon, label, text, disabled, onPress }: Readonly<{ icon: CourseIconName; label: string; text: string; disabled: boolean; onPress: () => void }>) {
  return <Pressable accessibilityRole="button" accessibilityLabel={label} accessibilityState={{disabled}} disabled={disabled} onPress={onPress}
    cssInterop={false} style={({pressed}) => [styles.metaButton, disabled && styles.disabled, pressed && styles.pressed]}>
    <CourseIcon name={icon} size={13} color={tone.brand} /><Text style={styles.metaButtonText} translate={false}>{text}</Text>
    <View style={styles.metaChevron}><CourseIcon name="chevron" size={11} color={tone.brand} /></View>
  </Pressable>;
}
function SuggestionRow({ icon, title, body, disabled, onPress }: Readonly<{ icon: CourseIconName; title: string; body: string; disabled: boolean; onPress: () => void }>) {
  return <Pressable accessibilityRole="button" accessibilityLabel={translateText(title)} accessibilityState={{disabled}} disabled={disabled} onPress={onPress}
    cssInterop={false} style={({pressed}) => [styles.suggestion, disabled && styles.disabled, pressed && styles.pressed]}>
    <RoundIcon name={icon} size={36} iconSize={16} background={tone.surface} />
    <View style={styles.grow}><Text style={styles.suggestionTitle}>{title}</Text><Text style={styles.stopMeta}>{body}</Text></View>
    <CourseIcon name="chevron" size={16} color={tone.muted} />
  </Pressable>;
}
function SheetAction({ icon, label, danger = false, disabled, onPress }: Readonly<{ icon: CourseIconName; label: string; danger?: boolean; disabled: boolean; onPress: () => void }>) {
  const ink = danger ? tone.errorInk : tone.ink;
  return <Pressable accessibilityRole="button" accessibilityLabel={translateText(label)} accessibilityState={{disabled}} disabled={disabled} onPress={onPress}
    cssInterop={false} style={({pressed}) => [styles.sheetAction, disabled && styles.disabled, pressed && styles.pressed]}>
    <CourseIcon name={icon} size={18} color={ink} /><Text style={[styles.sheetActionText, {color: ink}]}>{label}</Text>
  </Pressable>;
}

const font = resolveNativeKakaoOtfFamily(Platform.OS === 'ios' ? 'ios' : 'android', '400');
const bold = resolveNativeKakaoOtfFamily(Platform.OS === 'ios' ? 'ios' : 'android', '700');
const styles = StyleSheet.create({
  root: {flex: 1, backgroundColor: tone.page}, rootLight: {backgroundColor: tone.surface}, fill: {flex: 1},
  target: {minHeight: 48, minWidth: 48, alignItems: 'center', justifyContent: 'center'},
  body: {padding: 20, paddingTop: 8, gap: 14}, bodyLight: {gap: 18},
  footer: {paddingHorizontal: 20, paddingTop: 12, gap: 8, backgroundColor: tone.page}, footerLight: {backgroundColor: tone.surface},
  footerRow: {flexDirection: 'row', gap: 10},
  grow: {flex: 1, minWidth: 0}, center: {textAlign: 'center'}, pressed: {opacity: 0.85}, disabled: {opacity: 0.5},
  intro: {gap: 6},
  display: {fontSize: 26, lineHeight: 36, fontWeight: '700', color: tone.ink},
  title: {fontSize: 22, lineHeight: 32, fontWeight: '700', color: tone.ink},
  eyebrow: {fontSize: 11, lineHeight: 16, fontWeight: '700', color: tone.brand},
  subtitle: {fontSize: 13, lineHeight: 20, color: tone.muted},
  note: {fontSize: 11, lineHeight: 17, color: tone.muted},
  error: {color: tone.errorInk, fontSize: 12, lineHeight: 18, fontWeight: '700'},
  // input
  queryBox: {borderRadius: 20, backgroundColor: tone.page, padding: 16, gap: 8},
  queryInput: {minHeight: 72, padding: 0, textAlignVertical: 'top', fontFamily: font, fontSize: 15, lineHeight: 24, color: tone.ink},
  counter: {alignSelf: 'flex-end', fontSize: 11, lineHeight: 16, color: tone.muted},
  examples: {gap: 8, paddingRight: 20},
  example: {minHeight: 36, justifyContent: 'center', paddingHorizontal: 14, borderRadius: 999, borderWidth: 1, borderColor: tone.line, backgroundColor: tone.page},
  exampleText: {fontSize: 12, lineHeight: 18, color: tone.muted},
  field: {gap: 8},
  fieldLabel: {fontSize: 12, lineHeight: 18, fontWeight: '700', color: tone.muted},
  fieldOptional: {fontSize: 12, lineHeight: 18, fontWeight: '400', color: tone.muted},
  textField: {minHeight: 52, borderRadius: 16, borderWidth: 1, borderColor: tone.border, paddingHorizontal: 16, paddingVertical: 12, fontFamily: font, fontSize: 15, color: tone.ink, backgroundColor: tone.surface},
  segment: {flexDirection: 'row', padding: 4, borderRadius: 999, backgroundColor: tone.page},
  scope: {flex: 1, minHeight: 40, alignItems: 'center', justifyContent: 'center', borderRadius: 999},
  scopeOn: {backgroundColor: tone.surface},
  scopeText: {fontSize: 14, lineHeight: 21, color: tone.muted}, scopeTextOn: {fontWeight: '700', color: tone.ink},
  // loading / empty
  loading: {alignItems: 'center', gap: 12, paddingTop: 12},
  loadingArt: {width: 80, height: 80},
  loadingTitle: {fontSize: 22, lineHeight: 32, fontWeight: '700', color: tone.ink, textAlign: 'center'},
  steps: {alignSelf: 'stretch', marginTop: 8, padding: 16, gap: 12, borderRadius: 20, backgroundColor: tone.page},
  stepRow: {flexDirection: 'row', alignItems: 'center', gap: 10}, stepDot: {width: 8, height: 8, borderRadius: 4, backgroundColor: tone.brand, opacity: 0.45},
  stepText: {fontSize: 14, lineHeight: 21, color: tone.ink},
  emptyHero: {alignItems: 'center', gap: 10, paddingTop: 8},
  emptyArt: {width: 84, height: 84},
  suggestions: {gap: 10},
  suggestion: {flexDirection: 'row', alignItems: 'center', gap: 12, padding: 14, borderRadius: 18, backgroundColor: tone.soft},
  suggestionTitle: {fontSize: 14, lineHeight: 21, fontWeight: '700', color: tone.ink},
  // overview
  titleRow: {flexDirection: 'row', alignItems: 'center', gap: 8},
  titleInput: {flex: 1, minWidth: 0, padding: 0, minHeight: 32, fontFamily: bold, fontSize: 20, lineHeight: 29, color: tone.ink},
  metaRow: {flexDirection: 'row', flexWrap: 'wrap', gap: 6},
  // Tappable chips: white with a border and a down chevron, so they read as buttons next to the flat place-count pill.
  metaButton: {flexDirection: 'row', alignItems: 'center', gap: 5, minHeight: 32, paddingLeft: 10, paddingRight: 8, borderRadius: 999, backgroundColor: tone.surface,
    borderWidth: 1, borderColor: tone.border},
  metaChevron: {transform: [{rotate: '90deg'}]},
  metaButtonText: {fontSize: 11, lineHeight: 16, fontWeight: '700', color: tone.brand},
  issueCard: {flexDirection: 'row', alignItems: 'flex-start', gap: 10, padding: 14, borderRadius: 18, backgroundColor: tone.soft},
  issueText: {fontSize: 13, lineHeight: 20, fontWeight: '700', color: tone.ink},
  issueAction: {marginTop: 10, alignSelf: 'flex-start'},
  timelineCard: {backgroundColor: tone.surface, borderRadius: 24, padding: 14},
  stopRow: {flexDirection: 'row', alignItems: 'center', gap: 10, minHeight: 52},
  stopTime: {width: 40, fontSize: 12, lineHeight: 18, fontWeight: '700', color: tone.brand},
  railColumn: {width: 12, alignSelf: 'stretch', alignItems: 'center'},
  railLine: {flex: 1, width: 2, borderRadius: 1, backgroundColor: tone.brand, opacity: 0.22}, railHidden: {opacity: 0},
  railDot: {width: 10, height: 10, borderRadius: 5, backgroundColor: tone.brand},
  photoBlank: {width: 46, height: 46, borderRadius: 14, alignItems: 'center', justifyContent: 'center', backgroundColor: tone.soft},
  stopName: {fontSize: 15, lineHeight: 22, fontWeight: '700', color: tone.ink},
  stopMeta: {fontSize: 11, lineHeight: 16, color: tone.muted},
  removed: {color: tone.muted},
  legRow: {flexDirection: 'row', alignItems: 'center', gap: 10, minHeight: 24},
  legSpacer: {width: 40},
  legText: {fontSize: 11, lineHeight: 16, color: tone.muted}, legLong: {fontWeight: '700', color: tone.warnInk},
  inlineAction: {paddingLeft: 62, paddingVertical: 6, alignItems: 'flex-start'},
  hintRow: {flexDirection: 'row', alignItems: 'center', gap: 8, padding: 12, borderRadius: 14, backgroundColor: tone.soft},
  hintText: {flex: 1, fontSize: 11, lineHeight: 17, color: tone.muted},
  choiceCard: {padding: 16, gap: 10, borderRadius: 20, backgroundColor: tone.surface},
  candidate: {gap: 6, padding: 12, borderRadius: 16, backgroundColor: tone.page},
  // order
  orderStack: {gap: 10},
  hintCard: {flexDirection: 'row', alignItems: 'center', gap: 8, padding: 12, borderRadius: 14, backgroundColor: tone.soft},
  hintCardText: {flex: 1, fontSize: 11, lineHeight: 17, color: tone.brand},
  orderList: {gap: 8, paddingBottom: 2},
  orderRow: {flexDirection: 'row', alignItems: 'center', gap: 8, paddingVertical: 10, paddingLeft: 4, paddingRight: 2, borderRadius: 18, backgroundColor: tone.surface},
  orderRowDragging: {backgroundColor: tone.soft, borderWidth: 1, borderColor: tone.brand},
  orderRemove: {width: 40, minHeight: 44, alignItems: 'center', justifyContent: 'center'},
  handle: {width: 44, minHeight: 50, alignItems: 'center', justifyContent: 'center'},
  cancelDrag: {minHeight: 44, alignItems: 'center', justifyContent: 'center'},
  dashed: {flexDirection: 'row', alignItems: 'center', justifyContent: 'center', gap: 6, minHeight: 56, borderRadius: 18, borderWidth: 1, borderStyle: 'dashed', borderColor: tone.border},
  dashedText: {fontSize: 14, lineHeight: 21, fontWeight: '700', color: tone.brand},
  changeSummary: {flexDirection: 'row', alignItems: 'center', gap: 8, padding: 12, borderRadius: 14, backgroundColor: tone.warnSoft},
  changeText: {flex: 1, fontSize: 11, lineHeight: 17, fontWeight: '700', color: tone.warnInk},
  // detail
  heroCard: {borderRadius: 24, overflow: 'hidden', backgroundColor: tone.surface},
  cardFoot: {flexDirection: 'row', alignItems: 'center', gap: 8, marginTop: 12, paddingTop: 12, borderTopWidth: StyleSheet.hairlineWidth, borderTopColor: tone.line},
  cardFootText: {flex: 1, fontSize: 11, lineHeight: 17, fontWeight: '700', color: tone.brand},
  // banners
  banner: {flexDirection: 'row', alignItems: 'center', gap: 10, padding: 14, borderRadius: 18, backgroundColor: tone.soft},
  bannerWarning: {backgroundColor: tone.warnSoft},
  bannerText: {flex: 1, fontSize: 13, lineHeight: 20, color: tone.ink}, bannerTextWarning: {fontWeight: '700', color: tone.warnInk},
  // stop sheet
  sheetBody: {paddingHorizontal: 20, paddingBottom: 16},
  sheetPlace: {flexDirection: 'row', gap: 12, paddingBottom: 14},
  reason: {marginTop: 6, fontSize: 13, lineHeight: 20, color: tone.ink},
  sheetRow: {flexDirection: 'row', alignItems: 'center', gap: 8, minHeight: 56},
  sheetDivider: {borderTopWidth: StyleSheet.hairlineWidth, borderTopColor: tone.line},
  sheetSection: {gap: 10, paddingVertical: 14},
  sheetLabel: {fontSize: 14, lineHeight: 21, color: tone.muted},
  sheetValue: {fontSize: 16, lineHeight: 24, fontWeight: '700', color: tone.ink},
  presets: {flexDirection: 'row', gap: 8},
  preset: {flex: 1, minHeight: 40, alignItems: 'center', justifyContent: 'center', borderRadius: 999, backgroundColor: tone.page, borderWidth: 1, borderColor: tone.page},
  presetOn: {backgroundColor: tone.soft, borderColor: tone.brand},
  presetText: {fontSize: 12, lineHeight: 18, color: tone.muted}, presetTextOn: {fontWeight: '700', color: tone.brand},
  inlineField: {flexDirection: 'row', alignItems: 'center', gap: 8},
  numberInput: {minWidth: 72, minHeight: 40, borderRadius: 12, borderWidth: 1, borderColor: tone.border, paddingHorizontal: 12, textAlign: 'right', fontFamily: font, fontSize: 15, color: tone.ink},
  warnText: {fontSize: 11, lineHeight: 17, fontWeight: '700', color: tone.warnInk},
  sheetAction: {flexDirection: 'row', alignItems: 'center', gap: 12, minHeight: 48, borderTopWidth: StyleSheet.hairlineWidth, borderTopColor: tone.line},
  sheetActionText: {fontSize: 14, lineHeight: 21, fontWeight: '700'},
});
