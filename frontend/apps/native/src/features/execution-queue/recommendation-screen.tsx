import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { useEffect, useRef, useState } from 'react';
import {
  AccessibilityInfo, findNodeHandle, Image, InteractionManager, Keyboard, KeyboardAvoidingView, Platform, Pressable,
  ScrollView, StyleSheet, TextInput, View,
} from 'react-native';
import { nativePlaceCandidateTokens as c, resolveNativeKakaoOtfFamily } from '@pinpop/design-system/native';
import { FeatureHeader } from '../../components/layout/feature-header';
import { Text } from '../../components/ui';
import { DpIcon } from '../../components/ui/dp-icon';
import { CourseButton as Button } from './course-button';
import { RegionSheet } from './region-sheet';
import { SavedPlaceImagesQuery, type NativeRecommendationValue } from '../auth';
import { CourseIcon } from './course-icon';
import { PreferenceSummary } from './preference-screen';
import { CreationMethodTabs } from './creation-method-tabs';
import { recommendationCanCreateCourse, recommendationError } from './course-recommendation';
import type { NativeCourseFlow } from './use-native-course-flow';
import acorn from '../../../assets/map-theme/pinpop-saved-place-acorn-round-badge.png';
import { translateText } from '../../components/ui/localization';

const categories = [['CAFE', '카페'], ['FOOD', '맛집']] as const;
const scopeLabels = { MY_PLACES: '내 저장 장소', ALL_PLACES: '전체 장소' } as const;

function RecommendationAction({ label, onPress, disabled = false, busy = false, secondary = false, testID }: {
  label: string; onPress: () => void; disabled?: boolean; busy?: boolean; secondary?: boolean; testID?: string;
}) {
  return <Button size="lg" testID={testID} label={label} accessibilityLabel={translateText(label)} accessibilityState={{ busy }}
    disabled={disabled} onPress={onPress} variant={secondary ? 'tertiary' : 'primary'} />;
}

export function RecommendationPhoto({ url, onFailure }: { url: string | null; onFailure: () => void }) {
  const [failed, setFailed] = useState<string | null>(null);
  const photo = url !== null && failed !== url;
  return <View style={styles.photo}><Image accessible={false} source={photo ? { uri: url } : acorn}
    resizeMode={photo ? 'cover' : 'contain'} style={styles.photo}
    onError={() => { setFailed(url); if (photo) onFailure(); }} /></View>;
}

export function RecommendationCards({ value, generation, ownerEpoch, active }: {
  value: NativeRecommendationValue; generation: number; ownerEpoch: number; active: boolean;
}) {
  const cardIds = [...new Set(value.items.flatMap(item => item.cardId === null ? [] : [item.cardId]))];
  return <SavedPlaceImagesQuery key={ownerEpoch + ':' + generation} cardIds={cardIds} generation={generation}
    ownerEpoch={ownerEpoch} active={active} projection="SUMMARY">
    {(images, onDecodeFailure, context) => <View style={styles.cards}>
      {value.items.map((item, index) => {
        const photo = active && item.cardId !== null ? images[item.cardId]?.images[0] : undefined;
        return <View key={item.placeId} testID={'recommendation-place-' + index} style={styles.card}>
          <RecommendationPhoto key={(context?.revisionByCardId[item.cardId ?? ''] ?? '') + ':' + (photo?.id ?? '')}
            url={photo?.url ?? null} onFailure={() => { if (active && item.cardId && photo) onDecodeFailure?.(item.cardId, photo.id); }} />
          <View style={styles.cardText}>
            <Text style={styles.placeName} translate={false}>{index + 1}  {item.placeName}</Text>
            {item.address !== null && <Text style={styles.address} translate={false}>{item.address}</Text>}
            <Text style={styles.reason} translate={false}>{item.reason}</Text>
          </View>
        </View>;
      })}
    </View>}
  </SavedPlaceImagesQuery>;
}

export function RecommendationScreen({ flow, onBack, onOpenAuth, active = true, onOverlayChange }: {
  flow: NativeCourseFlow; onBack: () => void; onOpenAuth: () => void; active?: boolean; onOverlayChange?: (open: boolean) => void;
}) {
  const { controller, state, authMode } = flow;
  const insets = useSafeAreaInsets();
  const recommendation = state.recommendation;
  const { input, invalid, retryAt, value } = recommendation;
  const queryRef = useRef<TextInput | null>(null), regionRef = useRef<View | null>(null);
  const [regionOpen, setRegionOpen] = useState(false);
  const [clock, setClock] = useState(Date.now);
  const [queryFocused, setQueryFocused] = useState(false);
  const phase = authMode !== 'authenticated' ? 'auth' : state.view.kind === 'recommendation' ? 'input' : recommendation.phase;
  const current = active && flow.visible !== false;
  const ready = current && flow.available;
  const limited = retryAt !== null && retryAt > Math.max(clock, Date.now());
  useEffect(() => { onOverlayChange?.(regionOpen); return () => onOverlayChange?.(false); }, [regionOpen, onOverlayChange]);
  useEffect(() => { if (!current) setRegionOpen(false); }, [current, state.ownerGeneration]);
  const closeRegion = () => { Keyboard.dismiss(); setRegionOpen(false); InteractionManager.runAfterInteractions(() => {
    const handle = regionRef.current ? findNodeHandle(regionRef.current) : null;
    if (handle !== null) AccessibilityInfo.setAccessibilityFocus(handle);
  }); };
  useEffect(() => {
    if (!current || retryAt === null || retryAt <= Date.now()) return;
    // Only re-enable the explicit button. Expiry never submits another request.
    const timer = setTimeout(() => setClock(Date.now()), Math.min(retryAt - Date.now(), 2_147_483_647));
    return () => clearTimeout(timer);
  }, [current, retryAt, clock]);
  useEffect(() => {
    if (!current || phase !== 'input' || invalid === null) return;
    if (invalid === 'region') setRegionOpen(true); else queryRef.current?.focus();
    AccessibilityInfo.announceForAccessibility(translateText(recommendationError(invalid)));
  }, [current, phase, invalid, recommendation.validationAttempt]);
  useEffect(() => {
    if (!current) return;
    const message = phase === 'loading' ? '어울리는 장소를 고르고 있어요.' :
      phase === 'ready' ? `${value?.items.length ?? 0}곳을 추천했어요.` :
      phase === 'empty' ? '조건에 맞는 장소를 찾지 못했어요.' :
      phase === 'limited' ? '추천 요청이 많아요. 잠시 후 다시 시도해주세요.' :
      phase === 'unavailable' ? '지금은 추천을 이용할 수 없어요.' :
      phase === 'error' ? '추천을 가져오지 못했어요.' : phase === 'auth' ? '로그인이 필요해요.' : null;
    if (message) AccessibilityInfo.announceForAccessibility(translateText(message));
  }, [current, phase, value]);

  const submit = () => { Keyboard.dismiss(); void controller.requestRecommendation(); };
  const conditions = () => {
    Keyboard.dismiss(); controller.recommendationConditions(); controller.setRecommendationFiltersExpanded(true);
  };
  const manual = () => { Keyboard.dismiss(); controller.switchCreationMethod('manual'); };
  const linked = recommendationCanCreateCourse(value);
  const filtersExpanded = recommendation.filtersExpanded || invalid === 'region';
  const header = <FeatureHeader appearance="my-room" title="일정 만들기" leading={<Pressable accessibilityRole="button" accessibilityLabel={translateText('뒤로가기')}
    onPress={onBack} disabled={!current || regionOpen} style={styles.back}><DpIcon name="back" /></Pressable>} />;
  const methods = <CreationMethodTabs selected="recommendation" disabled={!ready || controller.isLocked()}
    onSelect={method => { Keyboard.dismiss(); controller.switchCreationMethod(method); }} />;
  const question = <View style={[styles.question, queryFocused && styles.focused, invalid === 'query' && styles.invalid]}>
    <TextInput ref={queryRef} testID="recommendation-query" accessibilityLabel={translateText('오늘 원하는 점, 선택 입력')}
      accessibilityHint={translateText('비워 두어도 저장한 취향으로 추천해요. 최대 500자')} multiline textAlignVertical="top" editable={ready && phase === 'input'}
      placeholder={translateText('오늘만 반영하고 싶은 점이 있나요?\n예) 달콤한 디저트를 먹고 싶어요.')} placeholderTextColor={c.textSecondary}
      value={input.query} onChangeText={query => controller.setRecommendationInput({ query })}
      onFocus={() => setQueryFocused(true)} onBlur={() => setQueryFocused(false)} style={[styles.queryInput, input.query.length > 0 && styles.filledQuery]} />
    <View style={styles.queryActions}>
      {input.query.length > 0 && <Pressable testID="recommendation-query-clear" accessibilityRole="button"
        accessibilityLabel={translateText('오늘 원하는 점 지우기')} disabled={!ready || phase !== 'input'}
        style={styles.clearQuery} onPress={() => controller.setRecommendationInput({ query: '' })}>
        <Text style={styles.conditionLabel}>지우기</Text>
      </Pressable>}
      <Text style={styles.counter}>{[...input.query].length} / 500</Text>
    </View>
  </View>;
  let body, footer;
  if (phase === 'input') {
    body = <ScrollView keyboardShouldPersistTaps="handled" keyboardDismissMode="on-drag" contentContainerStyle={styles.inputBody}>
      {methods}
      <View style={styles.intro}><Text style={styles.title}>내 취향에 맞는 하루</Text><Text style={styles.subtitle}>취향과 오늘 원하는 점으로 코스를 추천받아요.</Text></View>
      {state.preference.saved && <PreferenceSummary text={state.preference.saved} disabled={!ready}
        onEdit={() => { Keyboard.dismiss(); controller.editPreference(); }} />}
      <View style={styles.intro}><Text style={styles.optionalTitle}>오늘 원하는 점 · 선택</Text>
        <Text style={styles.subtitle}>비워 두어도 저장한 취향으로 추천해요.</Text></View>
      {question}
      {invalid !== null && invalid !== 'region' && <Text accessibilityRole="alert" style={styles.error}>{recommendationError(invalid)}</Text>}
      <View style={styles.conditions}>
        <Pressable testID="recommendation-filters" accessibilityRole="button" accessibilityLabel={translateText(filtersExpanded ? '조건 접기' : '조건 추가')}
          accessibilityState={{ expanded: filtersExpanded, disabled: !ready }} disabled={!ready} style={styles.conditionAction}
          onPress={() => { Keyboard.dismiss(); controller.setRecommendationFiltersExpanded(!filtersExpanded); }}>
          <CourseIcon name="filter" /><View style={styles.conditionSummary}><Text style={styles.conditionLabel}>추천 조건</Text>
            <Text style={styles.summary} translate={false}>{[translateText(scopeLabels[input.scope]), input.region.trim() || translateText('지역 상관없음'), translateText(input.category === 'ALL' ? '전체 카테고리' : categories.find(([key]) => key === input.category)?.[1] ?? '')].filter(Boolean).join(' · ')}</Text>
          </View><View style={!filtersExpanded ? { transform: [{ rotate: '180deg' }] } : undefined}><CourseIcon name="up" /></View>
        </Pressable>
      {filtersExpanded && <View testID="recommendation-options" style={styles.options}>
        <View style={styles.fieldGroup}><Text style={styles.label}>추천받을 장소</Text>
          <View style={styles.scopes}>{(['MY_PLACES', 'ALL_PLACES'] as const).map(scope =>
          <Pressable key={scope} accessibilityRole="radio" accessibilityLabel={translateText(scopeLabels[scope])}
            accessibilityState={{ checked: input.scope === scope, disabled: !ready }} disabled={!ready}
            onPress={() => controller.setRecommendationInput({ scope })} style={styles.scopeTouch}>
            <View style={[styles.chip, styles.scopeChip, input.scope === scope && styles.selectedChip]}>
              <Text style={[styles.chipLabel, input.scope === scope && styles.selectedLabel]}>{scopeLabels[scope]}</Text>
            </View>
          </Pressable>)}</View></View>
        <Pressable ref={regionRef} testID="recommendation-region-trigger" accessibilityRole="button" accessibilityLabel={translateText('지역 선택')}
          accessibilityValue={{ text: input.region.trim() || translateText('지역 상관없음') }} disabled={!ready}
          onPress={() => { Keyboard.dismiss(); setRegionOpen(true); }} style={styles.regionRow}>
          <View style={styles.regionValue}><Text style={styles.note}>지역 · 선택</Text><Text style={styles.label} translate={false}>{input.region.trim() || translateText('지역 상관없음')}</Text></View>
          <CourseIcon name="chevron" />
        </Pressable>
        <View style={styles.fieldGroup}>
          <Text style={styles.label}>카테고리</Text>
          <View style={styles.categories}>{categories.map(([category, label]) =>
            <Pressable key={category} accessibilityRole="radio" accessibilityLabel={translateText(label)}
              accessibilityState={{ checked: input.category === category, disabled: !ready }} disabled={!ready}
              onPress={() => controller.setRecommendationInput({ category })} style={styles.categoryTouch}>
              <View style={[styles.chip, input.category === category && styles.selectedChip]}>
                <Text style={[styles.chipLabel, input.category === category && styles.selectedLabel]}>{label}</Text>
              </View>
            </Pressable>)}</View>
        </View>
        <Text style={styles.note}>지역과 카테고리는 선택한 조건으로 좁혀져요. 영업 여부는 방문 전에 확인해 주세요.</Text>
      </View>}
      </View>
      <Text style={styles.note}>오늘 원하는 점은 이번 추천에만 반영돼요.</Text>
      {input.scope === 'ALL_PLACES' && <Text testID="recommendation-all-places-guidance" style={styles.note}>
        새로운 장소도 추천받을 수 있어요.{'\n'}코스는 내 저장 장소로만 만들 수 있어요.</Text>}
    </ScrollView>;
    footer = <View style={[styles.inputFooter, { paddingBottom: Math.max(28, insets.bottom) }]}><RecommendationAction testID="submit-recommendation" label={limited ? '잠시 후 다시 시도' : input.query.trim() ? '이 조건으로 추천받기' : '내 취향으로 추천받기'}
      disabled={!ready || limited || !state.preference.saved} onPress={submit} /></View>;
  } else if (phase === 'ready' && value?.status === 'READY') {
    body = <ScrollView contentContainerStyle={styles.resultBody}>
      {methods}
      <View style={styles.intro}><Text style={styles.title}>{linked ? '이렇게 다녀오면 어때요?' : '새로운 장소를 둘러보세요'}</Text>
        <Text style={styles.subtitle}>{scopeLabels[value.scope]}에서 찾은 {value.items.length}곳이에요.</Text></View>
      <RecommendationCards value={value} generation={recommendation.generation} ownerEpoch={recommendation.ownerEpoch!} active={ready} />
      <Text style={styles.footnote}>{linked ? '다음 화면에서 이름과 순서를 정해요.\n영업 여부는 방문 전에 확인해 주세요.' :
        value.items.some(item => item.cardId === null) ? '아직 저장하지 않은 장소가 포함되어 있어요.\n코스는 내 저장 장소로 만들 수 있어요.' :
          '같은 저장 장소가 중복되어 코스로 만들 수 없어요.\n내 저장 장소에서 다시 추천받아 보세요.'}</Text>
    </ScrollView>;
    footer = <View style={[styles.resultFooter, { paddingBottom: Math.max(20, insets.bottom) }]}><RecommendationAction label={linked ? '이 코스로 계속' : '내 저장 장소로 조건 바꾸기'}
      disabled={!ready} onPress={() => linked ? controller.createCourseFromRecommendation() : controller.recommendationConditions('MY_PLACES')} />
      <RecommendationAction label={linked ? '조건 바꾸기' : '직접 고르기'} onPress={linked ? conditions : manual} disabled={!ready} secondary /></View>;
  } else {
    const messages = {
      loading: ['어울리는 장소를 고르고 있어요', '저장한 취향과 준비된 장소 정보를\n살펴보고 있어요. 잠시만 기다려 주세요.'],
      empty: ['조건을 조금 바꿔볼까요?', '지금 조건에 맞는 장소를 찾지 못했어요.\n지역이나 카테고리를 넓혀보세요.'],
      error: ['추천을 가져오지 못했어요', '입력한 내용은 그대로예요.\n연결을 확인하고 다시 시도해 주세요.'],
      unavailable: ['지금은 추천을 이용할 수 없어요', '입력한 내용은 그대로예요.\n저장한 장소를 직접 골라 이어갈 수 있어요.'],
      limited: ['잠시 쉬었다 다시 만나요', '추천 요청이 많아 잠시 기다려야 해요.\n잠시 후 다시 요청해 주세요.'],
      auth: ['나에게 맞는 코스를\n추천받아 보세요', '로그인하면 저장한 장소를 바탕으로\n나만의 코스를 만들 수 있어요.'],
    } as const;
    const mode = phase in messages ? phase as keyof typeof messages : 'error';
    const fallback = mode !== 'loading' && mode !== 'auth';
    body = mode !== 'auth' ? <ScrollView keyboardShouldPersistTaps="handled" contentContainerStyle={styles.resultBody}>
      {methods}{state.preference.saved && <PreferenceSummary text={state.preference.saved} disabled onEdit={() => undefined} />}
      {input.query.trim() ? <><Text style={styles.optionalTitle}>오늘 원하는 점 · 선택</Text>{question}</> : <Text style={styles.note}>저장한 취향으로 추천받고 있어요.</Text>}
      <View style={styles.feedback}><Text style={styles.feedbackTitle}>{messages[mode][0]}</Text>
        <Text style={styles.feedbackMessage}>{messages[mode][1]}</Text></View>
      {mode !== 'empty' && mode !== 'loading' && <RecommendationAction label="입력·조건 수정" onPress={conditions} disabled={!ready} secondary />}
    </ScrollView> : <ScrollView contentContainerStyle={styles.stateBody}>
      {methods}<View style={styles.stateContent}>
      <Image accessible={false} source={acorn} style={styles.stateAcorn} resizeMode="contain" />
      <Text style={[styles.title, styles.stateTitle]}>{messages[mode][0]}</Text>
      <Text style={[styles.subtitle, styles.stateSubtitle]}>{messages[mode][1]}</Text>
      </View>
    </ScrollView>;
    const primary = mode === 'loading' ? '추천받는 중' : mode === 'empty' ? '조건 바꾸기' : mode === 'auth' ?
      authMode === 'policy' ? '정책 확인하기' : '로그인하기' : limited ? '잠시 후 다시 시도' : '다시 시도';
    footer = fallback ? <View style={[styles.stateFooter, { paddingBottom: Math.max(28, insets.bottom) }]}>
      <RecommendationAction label="저장한 장소 직접 고르기" onPress={manual} disabled={!ready} />
      <RecommendationAction label={primary} disabled={!ready || limited} onPress={mode === 'empty' ? conditions : submit} secondary />
    </View> : <View style={[styles.stateFooter, { paddingBottom: Math.max(28, insets.bottom) }]}><RecommendationAction label={primary} busy={mode === 'loading'}
      disabled={!current || mode === 'loading' || (mode !== 'auth' && (!flow.available || limited)) || authMode === 'loading'}
      onPress={mode === 'auth' ? onOpenAuth : submit} />
      <RecommendationAction label={mode === 'loading' ? '조건으로 돌아가기' : '일정으로 돌아가기'}
        onPress={mode === 'auth' ? () => controller.discardAndReturn() : conditions}
        disabled={!current} secondary /></View>;
  }
  return <KeyboardAvoidingView testID="recommendation-screen" style={styles.root} behavior={Platform.OS === 'ios' ? 'padding' : 'height'}>
    <View style={styles.root} accessibilityElementsHidden={regionOpen} importantForAccessibility={regionOpen ? 'no-hide-descendants' : 'auto'}>{header}{body}{footer}</View>
    {current && regionOpen && <RegionSheet value={input.region} onClose={closeRegion} onApply={region => {
      if (ready) controller.setRecommendationInput({ region }); closeRegion();
    }} />}
  </KeyboardAvoidingView>;
}

const font = resolveNativeKakaoOtfFamily(Platform.OS === 'ios' ? 'ios' : 'android', '400');
const styles = StyleSheet.create({
  regionRow: { flexDirection: 'row', alignItems: 'center', gap: 12, minHeight: 64 },
  regionValue: { flex: 1, gap: 2 },
  root: { flex: 1, backgroundColor: c.page },
  back: { minWidth: 48, minHeight: 48, alignItems: 'center', justifyContent: 'center' },
  inputBody: { paddingHorizontal: 20, paddingVertical: 16, gap: 16 }, resultBody: { paddingHorizontal: 20, paddingVertical: 16, gap: 16 },
  optionalTitle: { fontSize: 18, lineHeight: 26, fontWeight: '700', color: c.textPrimary },
  intro: { gap: 8 }, title: { fontSize: 22, lineHeight: 32, fontWeight: '700', color: c.textPrimary },
  subtitle: { fontSize: 13, lineHeight: 20, color: c.textSecondary },
  conditions: { padding: 16, gap: 16, borderRadius: 20, backgroundColor: c.surface },
  conditionSummary: { flex: 1, gap: 4 },
  summary: { fontSize: 12, lineHeight: 18, color: c.textSecondary },
  conditionAction: { minHeight: 44, flexDirection: 'row', alignItems: 'center', gap: 8 },
  conditionLabel: { fontSize: 15, lineHeight: 23, fontWeight: '700', color: c.textPrimary },
  options: { gap: 16 },
  fieldGroup: { gap: 8 }, label: { fontSize: 13, lineHeight: 20, fontWeight: '700', color: c.textSecondary },
  scopes: { flexDirection: 'row', gap: 8 }, scopeTouch: { flex: 1, minHeight: 44, justifyContent: 'center' },
  categories: { flexDirection: 'row', flexWrap: 'wrap', gap: 8 }, categoryTouch: { minWidth: 54, minHeight: 44, justifyContent: 'center' },
  chip: { minHeight: 44, borderWidth: 1, borderColor: c.border, borderRadius: 99, paddingHorizontal: 12, paddingVertical: 8, alignItems: 'center', justifyContent: 'center' },
  scopeChip: { minHeight: 52, borderRadius: 16 },
  selectedChip: { backgroundColor: c.cta }, chipLabel: { fontSize: 13, lineHeight: 20, color: c.textSecondary },
  selectedLabel: { color: c.onCta, fontWeight: '700' },
  question: { minHeight: 132, borderRadius: 16, borderWidth: 1, borderColor: c.borderSubtle,
    backgroundColor: c.surface, padding: 16, gap: 8, justifyContent: 'space-between' },
  queryInput: { minHeight: 74, padding: 0, fontFamily: font, fontSize: 16, lineHeight: 24, color: c.textPrimary },
  filledQuery: { minHeight: 48 },
  queryActions: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between' },
  clearQuery: { minWidth: 64, minHeight: 44, justifyContent: 'center', paddingHorizontal: 12 },
  focused: { borderColor: c.cta },
  counter: { marginLeft: 'auto', textAlign: 'right', fontSize: 12, lineHeight: 18, color: c.textSecondary },
  regionInput: { minHeight: 56, borderRadius: 12, borderWidth: 1, borderColor: c.border, backgroundColor: c.surface,
    paddingHorizontal: 16, paddingVertical: 14, fontFamily: font, fontSize: 16, lineHeight: 24, color: c.textPrimary },
  invalid: { borderWidth: 1, borderColor: c.errorInk }, error: { fontSize: 13, lineHeight: 20, color: c.errorInk },
  note: { fontSize: 13, lineHeight: 20, color: c.textSecondary },
  inputFooter: { paddingHorizontal: 20, paddingTop: 12, paddingBottom: 28 },
  resultFooter: { paddingHorizontal: 20, paddingTop: 12, paddingBottom: 20, gap: 8 },
  stateFooter: { paddingHorizontal: 20, paddingTop: 12, paddingBottom: 28, gap: 8 },
  cards: { gap: 16 }, card: { minHeight: 116, flexDirection: 'row', alignItems: 'center', padding: 12, gap: 12,
    borderWidth: 1, borderColor: c.borderSubtle, borderRadius: 16, backgroundColor: c.surface },
  photo: { width: 72, height: 72, borderRadius: 12, overflow: 'hidden', backgroundColor: c.disabledSurface },
  cardText: { flex: 1, gap: 4 }, placeName: { fontSize: 17, lineHeight: 26, fontWeight: '700', color: c.textPrimary },
  address: { fontSize: 12, lineHeight: 18, color: c.textSecondary }, reason: { fontSize: 13, lineHeight: 20, color: c.textPrimary },
  footnote: { fontSize: 13, lineHeight: 20, color: c.textSecondary },
  feedback: { padding: 16, gap: 8, borderWidth: 1, borderColor: c.borderSubtle, borderRadius: 16, backgroundColor: c.surface },
  feedbackTitle: { fontSize: 16, lineHeight: 24, fontWeight: '700', color: c.textPrimary },
  feedbackMessage: { fontSize: 14, lineHeight: 21, color: c.textSecondary },
  stateBody: { flexGrow: 1, paddingHorizontal: 20, paddingVertical: 16, gap: 16 },
  stateContent: { flex: 1, gap: 16, alignItems: 'center', justifyContent: 'center' },
  stateAcorn: { width: 76, height: 76 }, stateTitle: { textAlign: 'center', lineHeight: 36 },
  stateSubtitle: { textAlign: 'center', maxWidth: 330 },
});
