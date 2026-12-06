import { projectNaverCandidate } from '@pinpop/shared';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import {
  AccessibilityInfo,
  ActivityIndicator,
  findNodeHandle,
  Keyboard,
  type KeyboardEvent,
  Modal,
  Platform,
  Pressable,
  ScrollView,
  StyleSheet,
  TextInput,
  useWindowDimensions,
  View,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { resolveNativeKakaoOtfFamily } from '@pinpop/design-system/native';
import {
  type ClientManualSearchDraft as ManualSearchDraft,
  type ClientManualSearchEvent as ManualSearchDraftEvent,
  type PlaceEffectiveProfile,
} from '@pinpop/shared';
import { Text } from '../../components/ui';
import { DirectFindIcon } from './direct-find-icon';
import { directFindColors as c } from './direct-find-theme';
import { CandidateMap } from './candidate-map';
import { resolveManualSearchSheetMetrics } from './manual-search-sheet-layout';
import { translateText } from '../../components/ui/localization';

export function ManualSearchSheet({
  draft,
  placeProfile,
  addressHint,
  replacing,
  sourceContextAvailable = false,
  message,
  map,
  region,
  onClearRegion,
  onEditRegion,
  onEvent,
  onSearch,
  onApply,
  onClose,
}: {
  readonly draft: ManualSearchDraft;
  readonly placeProfile?: PlaceEffectiveProfile;
  readonly addressHint: string | null;
  readonly replacing: boolean;
  readonly sourceContextAvailable?: boolean;
  readonly message?: string | null;
  readonly map?: ReactNode;
  readonly region?: string | null;
  readonly onClearRegion?: () => void;
  readonly onEditRegion?: (region: string) => void;
  readonly onEvent: (event: ManualSearchDraftEvent) => void;
  readonly onSearch: () => void;
  readonly onApply: () => void;
  readonly onClose: () => void;
}) {
  const { height } = useWindowDimensions();
  const insets = useSafeAreaInsets();
  const [modalHeight, setModalHeight] = useState(height);
  const [queryFocused, setQueryFocused] = useState(false);
  const [keyboardTop, setKeyboardTop] = useState<number | null>(null);
  const heading = useRef<View>(null);
  const confirming = draft.status === 'CONFIRMING';
  const results = draft.status === 'RESULTS' || confirming;
  const selectedRaw = draft.result?.candidates.find(
    (candidate) => candidate.candidateId === draft.selectedCandidateId,
  );

  const selected = selectedRaw
    ? 'name' in selectedRaw
      ? {
          placeName: selectedRaw.name,
          roadAddressName: selectedRaw.roadAddress,
          addressName: selectedRaw.lotAddress,
        }
      : selectedRaw
    : undefined;
  useEffect(() => {
    const updateKeyboardFrame = (event: KeyboardEvent) => {
      setKeyboardTop(Math.max(0, event.endCoordinates.screenY));
    };
    const showEvent = Platform.OS === 'ios' ? 'keyboardWillShow' : 'keyboardDidShow';
    const hideEvent = Platform.OS === 'ios' ? 'keyboardWillHide' : 'keyboardDidHide';
    const show = Keyboard.addListener(showEvent, updateKeyboardFrame);
    const hide = Keyboard.addListener(hideEvent, () => setKeyboardTop(null));
    return () => {
      show.remove();
      hide.remove();
    };
  }, []);
  const metrics = resolveManualSearchSheetMetrics({
    height: modalHeight,
    topInset: insets.top,
    bottomInset: insets.bottom,
    keyboardTop,
    results,
    selected: selected !== undefined,
  });
  const close = () => {
    Keyboard.dismiss();
    if (confirming) onEvent({ type: 'BACK_TO_RESULTS' });
    else onClose();
  };
  const search = () => {
    onSearch();
  };
  const bottom = Math.max(insets.bottom, 24);
  return (
    <Modal
      transparent
      animationType="slide"
      visible
      presentationStyle="overFullScreen"
      statusBarTranslucent
      navigationBarTranslucent
      onRequestClose={close}
      onShow={() => {
        const node = findNodeHandle(heading.current);
        if (node) AccessibilityInfo.setAccessibilityFocus(node);
      }}
    >
      <View
        style={s.backdrop}
        onLayout={(event) => setModalHeight(event.nativeEvent.layout.height)}
      >
        <Pressable accessible={false} style={StyleSheet.absoluteFill} onPress={close} />
        <View
          style={[s.sheet, { height: metrics.sheetHeight, marginBottom: metrics.keyboardInset }]}
          pointerEvents={confirming ? 'none' : 'auto'}
          accessibilityViewIsModal={!confirming}
          accessibilityElementsHidden={confirming}
          importantForAccessibility={confirming ? 'no-hide-descendants' : 'auto'}
        >
          <View style={[s.handleRow, metrics.keyboardVisible && s.handleRowWithKeyboard]}>
            <View style={s.handle} />
          </View>
          <View style={[s.header, metrics.keyboardVisible && s.headerWithKeyboard]}>
            <View
              ref={heading}
              accessible
              accessibilityRole="header"
              accessibilityLabel={translateText('직접 찾기')}
            >
              <Text style={s.title}>직접 찾기</Text>
            </View>
            <Pressable
              accessibilityRole="button"
              accessibilityLabel={translateText('직접 찾기 닫기')}
              onPress={close}
              style={s.closeButton}
              hitSlop={6}
            >
              <DirectFindIcon name="close" />
            </Pressable>
          </View>
          <View style={s.form}>
            <View style={[s.inputFrame, queryFocused && s.inputFocused]}>
              <DirectFindIcon name="search" />
              <TextInput
                accessibilityLabel={translateText('상호명 또는 주소')}
                placeholder={translateText('상호명이나 주소 검색')}
                placeholderTextColor={c.muted}
                selectionColor={c.primary}
                onFocus={() => setQueryFocused(true)}
                onBlur={() => setQueryFocused(false)}
                value={draft.query}
                onChangeText={(query) => onEvent({ type: 'EDIT', query })}
                onSubmitEditing={search}
                returnKeyType="search"
                autoFocus
                submitBehavior="submit"
                autoCorrect={false}
                autoCapitalize="none"
                style={s.input}
              />
              {!!draft.query && (
                <Pressable
                  accessibilityRole="button"
                  accessibilityLabel={translateText('검색어 지우기')}
                  style={s.clearButton}
                  hitSlop={8}
                  onPress={() => onEvent({ type: 'EDIT', query: '' })}
                >
                  <DirectFindIcon name="clear" />
                </Pressable>
              )}
            </View>
            <Pressable
              accessibilityRole="button"
              accessibilityLabel={translateText('검색')}
              disabled={draft.status === 'SEARCHING'}
              accessibilityState={{ disabled: draft.status === 'SEARCHING' }}
              onPress={search}
              style={s.searchButton}
            >
              <Text style={s.searchLabel}>검색</Text>
            </Pressable>
          </View>
          {region != null && (
            <View style={s.regionRow}>
              <Text style={s.meta}>검색 지역</Text>
              <View style={s.regionChip}>
                <DirectFindIcon name="regionPin" />
                <TextInput
                  accessibilityLabel={translateText('검색 지역 조건')}
                  value={region}
                  placeholder={translateText('지역 입력')}
                  placeholderTextColor={c.muted}
                  selectionColor={c.primary}
                  onChangeText={onEditRegion}
                  onSubmitEditing={search}
                  returnKeyType="search"
                  submitBehavior="submit"
                  autoCorrect={false}
                  style={[
                    s.regionLabel,
                    { width: Math.min(180, Math.max(62, region.length * 13)) },
                  ]}
                />
                <Pressable
                  accessibilityRole="button"
                  accessibilityLabel={translateText('지역 조건 지우기')}
                  onPress={onClearRegion}
                  hitSlop={9}
                  style={s.regionClear}
                >
                  <DirectFindIcon name="regionClose" />
                </Pressable>
              </View>
            </View>
          )}
          {results ? (
            <>
              {selected && metrics.mapVisible && (
                <View style={s.map}>
                  {map ?? (
                    <CandidateMap
                      placeProfile={placeProfile}
                      draft={draft}
                      onSelect={(candidateId) => onEvent({ type: 'SELECT', candidateId })}
                    />
                  )}
                </View>
              )}
              <View style={[s.results, metrics.mapVisible && s.resultsAfterMap]}>
                <View style={s.resultHeading}>
                  <Text style={s.resultHeadingLabel}>
                    검색 결과 {draft.result?.candidates.length ?? 0}
                  </Text>
                  <Text style={s.meta}>
                    {placeProfile === 'NAVER_V1' ? '네이버 지도' : '카카오맵'}
                  </Text>
                </View>
                <ScrollView
                  style={s.resultScroll}
                  contentContainerStyle={s.resultList}
                  showsVerticalScrollIndicator={false}
                  keyboardShouldPersistTaps="handled"
                >
                  {draft.result?.candidates.map((rawCandidate, index) => {
                    const candidate =
                      'name' in rawCandidate
                        ? {
                            candidateId: rawCandidate.candidateId,
                            placeName: rawCandidate.name,
                            roadAddressName: rawCandidate.roadAddress,
                            addressName: rawCandidate.lotAddress,
                          }
                        : rawCandidate;
                    const active = candidate.candidateId === draft.selectedCandidateId;
                    return (
                      <Pressable
                        key={candidate.candidateId}
                        accessibilityRole="radio"
                        accessibilityState={{ checked: active }}
                        accessibilityLabel={`${index + 1}. ${candidate.placeName}, ${candidate.roadAddressName ?? candidate.addressName}`}
                        style={[s.resultRow, active && s.selectedRow]}
                        onPress={() => {
                          Keyboard.dismiss();
                          onEvent({ type: 'SELECT', candidateId: candidate.candidateId });
                        }}
                      >
                        <View style={[s.number, active && s.selectedNumber]}>
                          <Text style={[s.smallBold, active && s.white]}>{index + 1}</Text>
                        </View>
                        <View style={s.placeCopy}>
                          <Text style={s.placeName} numberOfLines={1} translate={false}>
                            {candidate.placeName}
                          </Text>
                          <Text style={s.address} translate={false}>
                            {candidate.roadAddressName ?? candidate.addressName}
                          </Text>
                          {'name' in rawCandidate &&
                            (() => {
                              const view = projectNaverCandidate(rawCandidate);
                              return 'safetyWarnings' in view
                                ? view.safetyWarnings.map((warning) => (
                                    <Text key={warning} style={s.address}>
                                      {warning}
                                    </Text>
                                  ))
                                : null;
                            })()}
                        </View>
                        <View style={[s.radio, active && s.activeRadio]}>
                          {active && <DirectFindIcon name="check" />}
                        </View>
                      </Pressable>
                    );
                  })}
                </ScrollView>
              </View>
              <View style={[s.footer, { paddingBottom: metrics.footerBottom }]}>
                <Pressable
                  accessibilityRole="button"
                  accessibilityState={{ disabled: !selected }}
                  disabled={!selected}
                  onPress={() => onEvent({ type: 'CONFIRM' })}
                  style={[s.primary, !selected && s.disabled]}
                >
                  <Text style={[s.primaryLabel, !selected && s.disabledLabel]}>
                    {selected ? '이 장소 선택하기' : '장소를 선택해 주세요'}
                  </Text>
                </Pressable>
              </View>
            </>
          ) : (
            <>
              <ScrollView
                style={s.emptyScroll}
                contentContainerStyle={[
                  s.emptyContent,
                  (draft.status === 'EMPTY' || draft.status === 'ERROR') && s.centeredState,
                ]}
                keyboardShouldPersistTaps="handled"
              >
                {draft.status === 'SEARCHING' ? (
                  <View style={s.loading}>
                    <ActivityIndicator color={c.primary} />
                    <Text style={s.advice}>장소를 찾고 있어요…</Text>
                  </View>
                ) : (
                  <>
                    {(draft.status === 'EMPTY' || draft.status === 'ERROR') && (
                      <View style={s.emptyIcon}>
                        <DirectFindIcon name="emptySearch" />
                      </View>
                    )}
                    <Text
                      accessibilityRole="header"
                      style={[
                        s.stateTitle,
                        (draft.status === 'EMPTY' || draft.status === 'ERROR') && s.centeredText,
                      ]}
                    >
                      {draft.status === 'EMPTY'
                        ? '검색 결과가 없어요'
                        : draft.status === 'ERROR'
                          ? '검색을 완료하지 못했어요'
                          : '상호명으로 안 나오면\n주소로 찾아보세요'}
                    </Text>
                    <Text
                      style={[
                        s.advice,
                        (draft.status === 'EMPTY' || draft.status === 'ERROR') && s.centeredText,
                      ]}
                    >
                      {draft.status === 'EMPTY'
                        ? '상호명이나 주소를 조금 바꿔서\n다시 검색해 보세요.'
                        : draft.status === 'ERROR'
                          ? draft.error === 'SEARCH_RESULT_TOO_LARGE' ||
                            draft.error === 'RESULT_TOO_LARGE'
                            ? '검색 결과가 너무 커요. 상호명에 지역을 더해 다시 검색해 주세요.'
                            : draft.error === 'SEARCH_DISABLED' ||
                                draft.error === 'PLACE_CAPABILITY_UNAVAILABLE'
                              ? '지금은 직접 찾기를 사용할 수 없어요.'
                              : draft.error === 'PLACE_DATA_EPOCH_EXPIRED'
                                ? '이전 검색이 만료됐어요. 닫고 다시 시작해 주세요.'
                                : draft.error === 'REQUEST_INVALID' ||
                                    draft.error === 'INVALID_INPUT'
                                  ? '검색어와 지역 조건을 확인하고 다시 검색해 주세요.'
                                  : draft.error === 'IDENTITY_CONFLICT'
                                    ? '같은 장소로 보이는 기존 카드가 여러 개 있어요. 보관함에서 기존 카드를 정리해 주세요.'
                                    : draft.errorRetryable === false
                                      ? '검색 조건을 바꾸거나 닫고 다시 시작해 주세요.'
                                      : '검색어는 그대로 있어요. 잠시 후 다시 시도해 주세요.'
                          : '게시글에 나온 주소를 참고해 검색할 수 있어요.'}
                    </Text>
                    {addressHint && draft.status !== 'ERROR' && (
                      <View style={s.addressCard}>
                        <Text style={s.meta}>게시글에 나온 주소</Text>
                        <Text style={s.originalAddress} translate={false}>{addressHint}</Text>
                      </View>
                    )}
                    {draft.status === 'ERROR' &&
                      draft.errorRetryable !== false &&
                      draft.error !== 'SEARCH_DISABLED' &&
                      draft.error !== 'SEARCH_RESULT_TOO_LARGE' && (
                        <Pressable accessibilityRole="button" onPress={search} style={s.retry}>
                          <Text style={s.secondaryLabel}>다시 시도</Text>
                        </Pressable>
                      )}
                  </>
                )}
                {draft.error === 'INVALID_QUERY' && (
                  <Text accessibilityRole="alert" style={s.error}>
                    상호명이나 주소를 512바이트 이내로 입력해 주세요.
                  </Text>
                )}
              </ScrollView>
            </>
          )}
        </View>
        {confirming && selected && (
          <View style={s.confirmBackdrop} accessibilityViewIsModal>
            <Pressable accessible={false} style={StyleSheet.absoluteFill} onPress={close} />
            <View style={[s.confirmSheet, { paddingBottom: bottom }]}>
              <Text accessibilityRole="header" style={s.title}>
                {replacing ? '이 장소로 바꿀까요?' : '이 장소를 선택할까요?'}
              </Text>
              <View style={s.confirmIdentity}>
                <Text style={s.confirmName} translate={false}>{selected.placeName}</Text>
                <Text style={s.originalAddress} translate={false}>
                  {selected.roadAddressName ?? selected.addressName}
                </Text>
              </View>
              <View style={s.notice}>
                <Text style={s.noticeText}>
                  {sourceContextAvailable && (placeProfile !== 'NAVER_V1' || addressHint !== null)
                    ? placeProfile === 'NAVER_V1'
                      ? '게시글에 나온 주소와 일치할 때만 소개가 함께 연결돼요.'
                      : '이 추출 결과의 장소명과 주소가 일치하면 게시글 소개도 함께 연결돼요.'
                    : '직접 찾은 장소에는 게시글 속 소개가 자동으로 연결되지 않아요.'}
                </Text>
              </View>
              {message && (
                <Text accessibilityRole="alert" style={s.error}>
                  {message}
                </Text>
              )}
              <View style={s.confirmActions}>
                <Pressable
                  accessibilityRole="button"
                  style={s.secondary}
                  onPress={() => onEvent({ type: 'BACK_TO_RESULTS' })}
                >
                  <Text style={s.secondaryLabel}>다시 고르기</Text>
                </Pressable>
                <Pressable
                  accessibilityRole="button"
                  style={[s.primary, s.confirmPrimary]}
                  onPress={onApply}
                >
                  <Text style={s.primaryLabel}>
                    {replacing ? '이 장소로 바꾸기' : '이 장소 선택하기'}
                  </Text>
                </Pressable>
              </View>
              <Text style={s.meta}>추출 결과로 돌아가 선택한 장소를 최종 저장해요</Text>
            </View>
          </View>
        )}
      </View>
    </Modal>
  );
}
const s = StyleSheet.create({
  backdrop: { flex: 1, backgroundColor: 'rgba(30,27,24,.24)', justifyContent: 'flex-end' },
  sheet: {
    backgroundColor: c.surface,
    borderTopLeftRadius: 28,
    borderTopRightRadius: 28,
    overflow: 'hidden',
  },
  handleRow: { height: 16, alignItems: 'center', justifyContent: 'center' },
  handleRowWithKeyboard: { height: 12 },
  handle: { width: 32, height: 4, borderRadius: 999, backgroundColor: c.border },
  header: {
    height: 64,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: 20,
  },
  headerWithKeyboard: { height: 54 },
  title: { fontSize: 24, lineHeight: 30, fontWeight: '700', color: c.ink },
  closeButton: {
    width: 32,
    height: 32,
    borderRadius: 16,
    backgroundColor: c.page,
    alignItems: 'center',
    justifyContent: 'center',
  },
  clearButton: { width: 24, height: 32, alignItems: 'center', justifyContent: 'center' },
  form: { height: 64, flexDirection: 'row', gap: 8, paddingHorizontal: 20, paddingBottom: 12 },
  inputFrame: {
    height: 52,
    flex: 1,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 10,
    borderRadius: 12,
    borderWidth: 1,
    borderColor: c.border,
    paddingHorizontal: 12,
  },
  inputFocused: { borderColor: c.primary, borderWidth: 1.5 },
  input: {
    minWidth: 0,
    flex: 1,
    alignSelf: 'stretch',
    fontSize: 15,
    // UIKit centers single-line inputs using font metrics; an explicit paragraph
    // line height adds a baseline offset and shifts Kakao text away from the icons.
    ...(Platform.OS === 'ios' ? {} : { lineHeight: 22, textAlignVertical: 'center' as const }),
    color: c.textPrimary,
    padding: 0,
    fontFamily: resolveNativeKakaoOtfFamily(Platform.OS === 'ios' ? 'ios' : 'android', '400'),
  },
  searchButton: {
    width: 52,
    height: 52,
    borderRadius: 12,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: c.primary,
  },
  searchLabel: { fontSize: 14, lineHeight: 20, fontWeight: '700', color: c.onPrimary },
  regionRow: {
    height: 48,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 10,
    marginHorizontal: 20,
    paddingBottom: 12,
  },
  regionChip: {
    height: 36,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
    paddingLeft: 12,
    paddingRight: 8,
    borderRadius: 18,
    backgroundColor: c.primarySoft,
  },
  regionLabel: {
    height: 36,
    padding: 0,
    paddingVertical: 0,
    fontSize: 12,
    ...(Platform.OS === 'ios' ? {} : { lineHeight: 18, textAlignVertical: 'center' as const }),
    fontWeight: '700',
    color: c.ink,
    fontFamily: resolveNativeKakaoOtfFamily(Platform.OS === 'ios' ? 'ios' : 'android', '700'),
  },
  regionClear: { width: 16, height: 36, alignItems: 'center', justifyContent: 'center' },
  map: {
    height: 200,
    marginTop: 8,
    marginHorizontal: 20,
    borderRadius: 16,
    alignItems: 'stretch',
    overflow: 'hidden',
    backgroundColor: c.page,
  },
  results: {
    flex: 1,
    minHeight: 0,
    paddingHorizontal: 20,
    paddingTop: 8,
    paddingBottom: 8,
    gap: 12,
  },
  resultsAfterMap: { paddingTop: 12 },
  resultHeading: {
    minHeight: 24,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
  },
  resultHeadingLabel: { fontSize: 14, lineHeight: 20, fontWeight: '700', color: c.ink },
  resultScroll: { flex: 1 },
  resultList: { gap: 8 },
  smallBold: { fontSize: 12, lineHeight: 18, fontWeight: '700', color: c.ink },
  meta: { fontSize: 12, lineHeight: 18, color: c.textSecondary },
  resultRow: {
    minHeight: 100,
    padding: 16,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 12,
    borderRadius: 16,
    borderWidth: 1,
    borderColor: c.borderSubtle,
    backgroundColor: c.surface,
  },
  selectedRow: { borderColor: c.primary, backgroundColor: c.paper },
  number: {
    width: 32,
    height: 32,
    borderRadius: 16,
    backgroundColor: c.primarySoft,
    alignItems: 'center',
    justifyContent: 'center',
  },
  selectedNumber: { backgroundColor: c.primary },
  white: { color: c.onPrimary },
  placeCopy: { flex: 1, minWidth: 0, gap: 4 },
  placeName: { fontSize: 18, lineHeight: 24, fontWeight: '700', color: c.textPrimary },
  address: { fontSize: 13, lineHeight: 20, color: c.textSecondary },
  radio: {
    width: 24,
    height: 24,
    borderRadius: 12,
    borderWidth: 1,
    borderColor: c.border,
    alignItems: 'center',
    justifyContent: 'center',
  },
  activeRadio: { borderColor: c.primary, backgroundColor: c.primary },
  footer: { paddingHorizontal: 20, paddingTop: 12, backgroundColor: c.surface, gap: 8 },
  primary: {
    minHeight: 52,
    borderRadius: 16,
    backgroundColor: c.primary,
    alignItems: 'center',
    justifyContent: 'center',
    paddingHorizontal: 12,
  },
  primaryLabel: { fontSize: 15, lineHeight: 23, fontWeight: '700', color: c.onPrimary },
  disabled: { backgroundColor: c.sunken },
  disabledLabel: { color: c.textSecondary },
  emptyScroll: { flex: 1 },
  emptyContent: { paddingTop: 20, paddingHorizontal: 20, paddingBottom: 16 },
  centeredState: { paddingTop: 28, alignItems: 'center' },
  centeredText: { textAlign: 'center' },
  emptyIcon: {
    width: 52,
    height: 52,
    borderRadius: 26,
    backgroundColor: c.primarySoft,
    marginBottom: 16,
    alignItems: 'center',
    justifyContent: 'center',
  },
  stateTitle: { fontSize: 18, lineHeight: 24, fontWeight: '700', color: c.ink, marginBottom: 16 },
  advice: { fontSize: 15, lineHeight: 22, color: c.textSecondary },
  addressCard: {
    alignSelf: 'stretch',
    backgroundColor: c.page,
    borderRadius: 12,
    padding: 16,
    gap: 6,
    marginTop: 20,
  },
  originalAddress: { fontSize: 15, lineHeight: 22, color: c.ink },
  retry: {
    marginTop: 20,
    alignSelf: 'stretch',
    minHeight: 52,
    borderRadius: 16,
    backgroundColor: c.primarySoft,
    alignItems: 'center',
    justifyContent: 'center',
  },
  error: { marginTop: 12, fontSize: 12, lineHeight: 18, color: c.error },
  loading: { alignItems: 'center', paddingVertical: 32, gap: 12 },
  compactFooter: { paddingHorizontal: 20, paddingTop: 12, backgroundColor: c.surface },
  confirmBackdrop: {
    position: 'absolute',
    top: 0,
    right: 0,
    bottom: 0,
    left: 0,
    backgroundColor: 'rgba(30,27,24,.32)',
    justifyContent: 'flex-end',
  },
  confirmSheet: {
    minHeight: 372,
    backgroundColor: c.surface,
    borderTopLeftRadius: 28,
    borderTopRightRadius: 28,
    paddingHorizontal: 24,
    paddingTop: 24,
    gap: 20,
  },
  confirmIdentity: { gap: 4 },
  confirmName: { fontSize: 18, lineHeight: 24, fontWeight: '700', color: c.textPrimary },
  notice: {
    minHeight: 80,
    padding: 16,
    borderRadius: 12,
    backgroundColor: c.page,
    justifyContent: 'center',
  },
  noticeText: { fontSize: 13, lineHeight: 20, color: c.textSecondary },
  confirmActions: { flexDirection: 'row', gap: 12 },
  secondary: {
    width: 120,
    minHeight: 52,
    borderRadius: 16,
    backgroundColor: c.primarySoft,
    alignItems: 'center',
    justifyContent: 'center',
  },
  secondaryLabel: { fontSize: 14, lineHeight: 20, fontWeight: '700', color: c.ink },
  confirmPrimary: { flex: 1 },
});
