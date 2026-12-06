import { CheckboxMark } from '../../components/ui/checkbox-mark';
import { useRef } from 'react';
import { Keyboard, Pressable, StyleSheet, View, Platform } from 'react-native';
import BottomSheet, { BottomSheetScrollView, BottomSheetTextInput, type BottomSheetScrollViewMethods } from '@gorhom/bottom-sheet';
import { nativePlaceCandidateTokens as c, resolveNativeKakaoOtfFamily } from '@pinpop/design-system/native';
import { Text } from '../../components/ui';
import { CourseButton as Button } from './course-button';
import { ScheduleSheet } from './schedule-sheet';
import { CourseIcon } from './course-icon';
import { CoursePlaceImages, CoursePlacePhoto } from './course-place-images';
import { CourseLoading } from './course-loading';
import type { NativeCourseFlow } from './use-native-course-flow';
import { translateText } from '../../components/ui/localization';

export function LibraryPickerSheet({ flow, selection }: { flow: NativeCourseFlow; selection?: {cardIds: readonly string[]; total: number; toggle: (id: string) => void} }) {
  const { controller, state } = flow, cardIds = selection?.cardIds ?? state.courseDraft?.cardIds ?? [];
  const count = selection?.total ?? cardIds.length;
  const locked = controller.isLocked() || !flow.available;
  const sheet = useRef<BottomSheet>(null), scroll = useRef<BottomSheetScrollViewMethods>(null);
  const initialOffset = useRef(state.picker.scrollOffset);
  const restored = useRef(initialOffset.current === 0);
  const listLaidOut = useRef(false), sheetOpened = useRef(false);
  const restoreOffset = () => {
    if (restored.current || !listLaidOut.current || !sheetOpened.current || !scroll.current) return;
    restored.current = true;
    scroll.current.scrollTo({ y: initialOffset.current, animated: false });
  };
  const close = () => { Keyboard.dismiss(); controller.closeLibraryPicker(state.ownerGeneration); };
  return <ScheduleSheet title="내 보관함에서 고르기" onClose={close} detent={state.picker.detent} sheetRef={sheet}
    onDetentChange={index => {
      controller.rememberLibraryPresentation(index);
      sheetOpened.current = true;
      restoreOffset();
    }}
    footer={<Button size="lg" label={count + '곳 선택 완료'} onPress={close} />}>
    <View style={styles.controls}>
      <View style={styles.search}><CourseIcon name="search" size={16} color={c.textSecondary} /><BottomSheetTextInput testID="library-search" accessibilityLabel={translateText('저장 장소 이름 검색')}
        accessibilityHint={translateText('빈 검색 또는 2~64자')} editable={!locked} value={state.search} placeholder={translateText('장소 이름 검색')} placeholderTextColor={c.textSecondary}
        onFocus={() => sheet.current?.snapToIndex(1)} onChangeText={text => controller.setSearch(text)} returnKeyType="search"
        onSubmitEditing={() => void controller.loadLibrary()} style={styles.input} />
        <Pressable accessibilityRole="button" accessibilityLabel={translateText('저장 장소 검색')} disabled={locked} style={styles.target} onPress={() => void controller.loadLibrary()}><CourseIcon name="chevron" size={16} color={c.textSecondary} /></Pressable>
      </View>
      {state.librarySearchError && <Text accessibilityRole="alert" style={styles.error}>{state.librarySearchError}</Text>}
      <View style={styles.categories}>{([['CAFE', '카페'], ['FOOD', '맛집']] as const).map(([category, label]) =>
        <Pressable key={category} accessibilityRole="tab" accessibilityLabel={translateText(label)} accessibilityState={{ selected: state.category === category }} disabled={locked}
          style={[styles.chip, state.category === category && styles.selectedChip]} onPress={() => { restored.current = true; scroll.current?.scrollTo({ y: 0, animated: false }); controller.setCategory(category); }}>
          <Text style={[styles.chipText, state.category === category && styles.selectedText]}>{label}</Text>
        </Pressable>)}</View>
      <Text accessibilityLiveRegion="polite" style={styles.meta}>{count} / 10곳 선택 · 사진·이름을 눌러 상세 보기</Text>
    </View>
    <CoursePlaceImages flow={flow} cardIds={state.library.map(item => item.cardId)}>
    <BottomSheetScrollView accessibilityState={{ busy: state.reads.library === 'loading' }} enableFooterMarginAdjustment ref={scroll} keyboardShouldPersistTaps="handled" contentContainerStyle={styles.list}
      onContentSizeChange={() => { listLaidOut.current = true; restoreOffset(); }}
      onScroll={event => { if (restored.current) controller.recordLibraryScrollOffset(state.ownerGeneration, event.nativeEvent.contentOffset.y); }}>
      {state.reads.library === 'loading' && state.library.length === 0 && <CourseLoading label="저장 장소 불러오는 중" active={flow.visible !== false} />}
      {state.library.map(item => {
        const selected = cardIds.includes(item.cardId), disabled = locked || !selected && count >= 10;
        return <View key={item.cardId} style={[styles.card, selected && styles.selectedCard]}>
          <Pressable testID={'place-detail-' + item.cardId} accessibilityRole="button" accessibilityLabel={item.displayName + ' ' + translateText('상세 보기')} disabled={locked}
            onPress={() => { Keyboard.dismiss(); controller.openPlaceDetail(item.cardId); }} style={styles.body}>
            <CoursePlacePhoto cardId={item.cardId} fallbackUri={item.thumbnail?.url ?? null} size={48} />
            <View style={styles.grow}><Text style={styles.name} translate={false}>{item.displayName}</Text><Text style={styles.meta} translate={false}>{item.address.displayLabel ?? translateText('주소 정보 없음')}</Text></View>
          </Pressable>
          <Pressable testID={'place-choice-' + item.cardId} accessibilityRole="checkbox" accessibilityLabel={item.displayName + ' ' + translateText('선택')} accessibilityState={{ checked: selected, disabled }}
            disabled={disabled} onPress={() => (selection?.toggle ?? (id => controller.togglePlace(id)))(item.cardId)} style={styles.target}>
            <CheckboxMark checked={selected} disabled={disabled} />
          </Pressable>
        </View>;
      })}
      {count >= 10 && <Text style={styles.meta}>최대 10곳까지 담을 수 있어요. 선택한 장소를 해제하면 다른 장소를 담을 수 있어요.</Text>}
      {state.reads.library === 'ready' && state.library.length === 0 && <Text style={styles.meta}>{state.search ? '검색 결과가 없어요. 다른 이름으로 찾아보세요.' : '이 분류에 저장한 장소가 없어요. 다른 분류도 확인해보세요.'}</Text>}
      {state.reads.library === 'error' && !state.librarySearchError && <View style={styles.notice}><Text accessibilityRole="alert" style={styles.error}>장소를 불러오지 못했어요. 선택은 그대로예요.</Text><Button label="다시 불러오기" variant="secondary" onPress={() => void controller.loadLibrary()} /></View>}
      {state.libraryCursor && <Button label={state.reads.library === 'loading' ? '불러오는 중' : '저장 장소 더 보기'} variant="secondary" disabled={state.reads.library === 'loading' || locked} onPress={() => void controller.loadLibrary(true)} />}
    </BottomSheetScrollView></CoursePlaceImages>
  </ScheduleSheet>;
}
const styles = StyleSheet.create({
  controls: { paddingHorizontal: 20, gap: 12, paddingBottom: 12 }, search: { flexDirection: 'row', alignItems: 'center', backgroundColor: c.page, borderRadius: 16, paddingLeft: 12, gap: 8, minHeight: 48 },
  input: { flex: 1, minWidth: 0, minHeight: 48, color: c.textPrimary, fontSize: 14, fontFamily: resolveNativeKakaoOtfFamily(Platform.OS === 'ios' ? 'ios' : 'android', '400') }, categories: { flexDirection: 'row', gap: 8 },
  chip: { minHeight: 44, minWidth: 64, paddingHorizontal: 16, justifyContent: 'center', alignItems: 'center', borderRadius: 999, borderWidth: 1, borderColor: c.border, backgroundColor: c.surface },
  selectedChip: { backgroundColor: c.cta, borderColor: c.cta }, chipText: { color: c.textPrimary, fontSize: 13, lineHeight: 20 }, selectedText: { color: c.onCta, fontWeight: '700' },
  list: { paddingHorizontal: 20, paddingBottom: 16, gap: 8 }, card: { flexDirection: 'row', alignItems: 'center', borderRadius: 20, backgroundColor: c.page, padding: 12, gap: 8, minHeight: 72, borderWidth: 1, borderColor: c.page },
  selectedCard: { borderColor: c.cta }, body: { flex: 1, flexDirection: 'row', alignItems: 'center', gap: 12, minHeight: 48 }, grow: { flex: 1, minWidth: 0, gap: 2 },
  name: { fontWeight: '700', fontSize: 15, lineHeight: 22, color: c.textPrimary }, meta: { fontSize: 11, lineHeight: 17, color: c.textSecondary },
  target: { minWidth: 44, minHeight: 44, alignItems: 'center', justifyContent: 'center' },
  error: { fontSize: 13, color: c.errorInk }, notice: { gap: 12 },
});
