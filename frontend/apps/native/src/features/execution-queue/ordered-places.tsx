import { AccessibilityInfo, Pressable, ScrollView, StyleSheet, View } from 'react-native';
import { GestureHandlerRootView } from 'react-native-gesture-handler';
import { Text } from '../../components/ui';
import { CourseIcon } from './course-icon';
import { DragHandle, useDragReorder } from './drag-reorder';
import { RoundIcon, elevation, tone } from './schedule-ui';
import { CoursePlaceImages, CoursePlacePhoto } from './course-place-images';
import type { NativeCourseFlow } from './use-native-course-flow';
import { translateText } from '../../components/ui/localization';

/** Only a completed handle gesture commits. Preview order never mutates the draft. */
export function OrderedPlaces({ flow, active = true }: { flow: NativeCourseFlow; active?: boolean }) {
  const { controller, state } = flow, ids = state.courseDraft?.cardIds ?? [];
  const locked = controller.isLocked() || !flow.available;
  const reorder = useDragReorder({ ids, locked, onCommit: (id, to) => controller.movePlace(id, to) });
  const { order, dragging } = reorder;
  return <GestureHandlerRootView><View style={styles.heading}><Text style={styles.headingText}>방문 순서 · {ids.length} / 10곳</Text><Text style={styles.hint}>손잡이를 길게 눌러 옮겨요</Text></View>
    <CoursePlaceImages flow={flow} cardIds={ids.filter(id => !state.previews[id]?.removed)} active={active}>
    <View ref={reorder.viewport} style={styles.viewport} {...reorder.viewportProps}>
      <ScrollView ref={reorder.scroll} nestedScrollEnabled contentContainerStyle={styles.list} {...reorder.scrollProps}>
        {order.map((id, index) => {
          // 삭제된 장소와 아직 못 불러온 장소에는 앱이 이름 자리에 안내를 넣는다. 그 밖의 이름은 콘텐츠다.
          const place = state.previews[id], label = place?.removed ? translateText('삭제된 장소') : place?.displayName ?? translateText('선택한 장소');
          return <View key={id} testID={'ordered-place-' + id} style={[styles.card, elevation.soft, dragging === id && styles.dragged]}
            onLayout={event => reorder.rowLayout(id)(event.nativeEvent.layout)}>
            <Pressable style={styles.remove} accessibilityRole="button" accessibilityLabel={label + ' ' + translateText('코스에서 빼기')} disabled={locked} onPress={() => controller.togglePlace(id)}>
              <RoundIcon name="minus" size={26} iconSize={14} background={tone.errorSoft} color={tone.errorInk} />
            </Pressable>
            <Pressable style={styles.body} accessibilityRole="button" accessibilityLabel={label + ' ' + translateText('상세 보기')} disabled={locked || place?.removed}
              onPress={() => controller.openPlaceDetail(id)}>
              <CoursePlacePhoto cardId={id} fallbackUri={place?.thumbnail ?? null} removed={place?.removed} size={46} />
              <View style={styles.text}>
                <Text numberOfLines={1} style={[styles.name, place?.removed && styles.removedName]} translate={false}>{label}</Text>
                <Text numberOfLines={1} style={[styles.hint, place?.removed && styles.removedHint]} translate={false}>{place?.removed ? translateText('다른 장소로 바꿔주세요') : place?.address ?? translateText('주소 정보 없음')}</Text>
              </View>
            </Pressable>
            <DragHandle enabled={!locked} {...reorder.handle(id)}><View testID={'drag-place-' + id} style={styles.target} accessible accessibilityRole="adjustable"
              accessibilityLabel={label + ' ' + translateText('방문 순서')} accessibilityValue={{ min: 1, max: ids.length, now: index + 1 }} accessibilityHint={translateText('길게 눌러 끌거나 위·아래 이동 동작을 사용하세요.')}
              accessibilityState={{ disabled: locked }} accessibilityActions={[{ name: 'increment', label: translateText('다음 순서로') }, { name: 'decrement', label: translateText('이전 순서로') }, { name: 'remove', label: translateText('코스에서 빼기') }]}
              onAccessibilityAction={event => { if (locked) return; const action = event.nativeEvent.actionName; if (action === 'remove') controller.togglePlace(id); else if (action === 'increment' || action === 'decrement') { controller.movePlace(id, index + (action === 'increment' ? 1 : -1)); AccessibilityInfo.announceForAccessibility(translateText('방문 순서를 변경했어요.')); } }}><CourseIcon name="handle" size={20} color={tone.muted} /></View></DragHandle>
          </View>;
        })}
      </ScrollView>
    </View>
    </CoursePlaceImages>
    {dragging && <Pressable accessibilityRole="button" accessibilityLabel={translateText('순서 이동 취소')} style={styles.cancel} onPress={() => reorder.finish(false)}><Text style={styles.hint}>이동 취소</Text></Pressable>}
    <Pressable accessibilityRole="button" accessibilityLabel={translateText('내 보관함에서 장소 추가')} disabled={locked} cssInterop={false} style={({ pressed }) => [styles.add, pressed && styles.pressed]} onPress={() => controller.openLibraryPicker()}>
      <CourseIcon name="plus" size={16} color={tone.brand} /><Text style={styles.addLabel}>내 보관함에서 장소 추가</Text>
    </Pressable>
  </GestureHandlerRootView>;
}
const styles = StyleSheet.create({
  heading: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 8, marginBottom: 10 },
  headingText: { fontSize: 14, lineHeight: 21, fontWeight: '700', color: tone.ink }, hint: { color: tone.muted, fontSize: 11, lineHeight: 16 },
  viewport: { maxHeight: 420, flexShrink: 1 }, list: { gap: 8, paddingBottom: 2 },
  card: { flexDirection: 'row', alignItems: 'center', gap: 6, paddingVertical: 8, paddingLeft: 4, paddingRight: 2, borderRadius: 18, backgroundColor: tone.surface, minHeight: 66 },
  dragged: { backgroundColor: tone.soft, borderWidth: 1, borderColor: tone.brand },
  remove: { width: 40, minHeight: 44, alignItems: 'center', justifyContent: 'center' },
  body: { flex: 1, minHeight: 50, flexDirection: 'row', alignItems: 'center', gap: 10 }, text: { flex: 1, minWidth: 0, gap: 2 },
  name: { fontSize: 15, lineHeight: 22, fontWeight: '700', color: tone.ink }, removedName: { color: tone.muted }, removedHint: { color: tone.errorInk },
  target: { width: 44, minHeight: 50, justifyContent: 'center', alignItems: 'center' },
  add: { minHeight: 56, marginTop: 10, borderRadius: 18, borderColor: tone.border, borderStyle: 'dashed', borderWidth: 1, flexDirection: 'row', gap: 6, alignItems: 'center', justifyContent: 'center' },
  addLabel: { fontSize: 14, lineHeight: 21, fontWeight: '700', color: tone.brand },
  cancel: { minHeight: 44, justifyContent: 'center', alignItems: 'center' }, pressed: { opacity: 0.85 },
});
