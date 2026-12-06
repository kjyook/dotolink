import { useRef, useState } from 'react';
import { Pressable, ScrollView, StyleSheet, View, useWindowDimensions } from 'react-native';
import { BottomSheetScrollView } from '@gorhom/bottom-sheet';
import { nativeLightTokens, nativePlaceCandidateTokens as c } from '@pinpop/design-system/native';
import { Text } from '../../components/ui';
import { CourseButton as Button } from './course-button';
import { nativeCourseToday } from './course-controller';
import { RoundIcon, tone } from './schedule-ui';
import { ScheduleSheet } from './schedule-sheet';
import { translateText } from '../../components/ui/localization';
const pad = (value: number) => String(value).padStart(2, '0');
function monthDays(month: string): (string | null)[] {
  const [year, mm] = month.split('-').map(Number) as [number, number];
  const count = new Date(Date.UTC(year, mm, 0)).getUTCDate(), start = new Date(Date.UTC(year, mm - 1, 1)).getUTCDay();
  return [...Array<null>(start).fill(null), ...Array.from({ length: count }, (_, day) => month + '-' + pad(day + 1))];
}
export function DatePickerSheet({ value, onApply, onClose }: { value: string; onApply: (value: string) => void; onClose: () => void }) {
  const { height } = useWindowDimensions();
  const today = nativeCourseToday(Date.now());
  const [selected, setSelected] = useState(value >= today ? value : today), [month, setMonth] = useState((value >= today ? value : today).slice(0, 7));
  const days = monthDays(month);
  const weeks = Array.from({ length: Math.ceil(days.length / 7) }, (_, index) => Array.from({ length: 7 }, (_, day) => days[index * 7 + day] ?? null));
  const move = (delta: number) => { const date = new Date(month + '-01T12:00:00Z'); date.setUTCMonth(date.getUTCMonth() + delta); setMonth(date.toISOString().slice(0, 7)); };
  return <ScheduleSheet title="날짜 선택" detent={0} snapPoints={[height < 740 ? '88%' : '75%', '94%']} onClose={onClose} footer={<Button size="lg" label={Number(selected.slice(5, 7)) + '월 ' + Number(selected.slice(8)) + '일로 정하기'} onPress={() => onApply(selected)} />}>
    <BottomSheetScrollView enableFooterMarginAdjustment contentContainerStyle={styles.calendar}>
      <View style={styles.month}>
        <Pressable style={styles.target} accessibilityRole="button" accessibilityLabel={translateText('이전 달')} disabled={month <= today.slice(0, 7)} onPress={() => move(-1)}><RoundIcon name="previous" size={32} iconSize={16} background={tone.page} color={month <= today.slice(0, 7) ? tone.line : tone.muted} /></Pressable>
        <Text style={styles.monthLabel}>{month.slice(0, 4)}년 {Number(month.slice(5))}월</Text>
        <Pressable style={styles.target} accessibilityRole="button" accessibilityLabel={translateText('다음 달')} onPress={() => move(1)}><RoundIcon name="next" size={32} iconSize={16} background={tone.page} color={tone.muted} /></Pressable></View>
      <View style={styles.grid}>{['일', '월', '화', '수', '목', '금', '토'].map(day => <View key={day} style={styles.cell}><Text style={styles.note}>{day}</Text></View>)}</View>
      <View>{weeks.map((week, weekIndex) => <View key={weekIndex} testID="calendar-week" style={styles.grid}>{week.map((date, index) => date === null ? <View key={'blank-' + index} style={styles.cell} /> :
        <Pressable key={date} testID={'date-' + date} accessibilityRole="button" accessibilityLabel={date} accessibilityState={{ selected: selected === date, disabled: date < today }} disabled={date < today}
          onPress={() => setSelected(date)} style={styles.cell}><View style={[styles.day, date === today && selected !== date && styles.today, selected === date && styles.selected]}><Text style={[styles.dayLabel, date < today && styles.disabled, date === today && styles.todayLabel, selected === date && styles.selectedLabel]}>{Number(date.slice(8))}</Text></View></Pressable>)}</View>)}</View>
      <Text style={styles.note}>오늘부터 선택할 수 있어요. 닫으면 이전 날짜를 유지해요.</Text>
    </BottomSheetScrollView>
  </ScheduleSheet>;
}
function Wheel({ label, values, value, onChange }: { label: string; values: readonly string[]; value: number; onChange: (index: number) => void }) {
  const scroll = useRef<ScrollView>(null), current = useRef(value); current.current = value;
  const select = (index: number) => { const next = Math.max(0, Math.min(values.length - 1, index)); onChange(next); scroll.current?.scrollTo({ y: next * 44, animated: false }); };
  return <View style={styles.wheel} accessible accessibilityRole="adjustable" accessibilityLabel={translateText(label)} accessibilityValue={{ text: values[value] === undefined ? undefined : translateText(values[value]) }}
    accessibilityActions={[{ name: 'increment', label: translateText('다음 값') }, { name: 'decrement', label: translateText('이전 값') }]}
    onAccessibilityAction={event => { if (event.nativeEvent.actionName === 'increment') select(value + 1); if (event.nativeEvent.actionName === 'decrement') select(value - 1); }}>
    <View pointerEvents="none" style={styles.selection} />
    <ScrollView ref={scroll} nestedScrollEnabled showsVerticalScrollIndicator={false} snapToInterval={44} decelerationRate="fast" contentContainerStyle={styles.wheelContent}
      onContentSizeChange={() => scroll.current?.scrollTo({ y: current.current * 44, animated: false })}
      onMomentumScrollEnd={event => onChange(Math.max(0, Math.min(values.length - 1, Math.round(event.nativeEvent.contentOffset.y / 44))))}
      onScrollEndDrag={event => { if (!event.nativeEvent.velocity?.y) select(Math.round(event.nativeEvent.contentOffset.y / 44)); }}>
      {values.map((text, index) => <Pressable key={text} accessibilityRole="button" accessibilityLabel={translateText(label + ' ' + text)} accessibilityState={{ selected: value === index }} onPress={() => select(index)} style={styles.wheelRow}><Text maxFontSizeMultiplier={1.5} style={[styles.wheelText, value === index && styles.wheelSelected]}>{text}</Text></Pressable>)}
    </ScrollView>
  </View>;
}
export function TimePickerSheet({ value, onApply, onClose }: { value: string | null; onApply: (value: string | null) => void; onClose: () => void }) {
  const { height } = useWindowDimensions();
  const hour = Number(value?.slice(0, 2) ?? 12);
  const [period, setPeriod] = useState(hour >= 12 ? 1 : 0), [hours, setHours] = useState((hour + 11) % 12), [minutes, setMinutes] = useState(Number(value?.slice(3) ?? 0));
  const result = pad(((hours + 1) % 12) + period * 12) + ':' + pad(minutes);
  // 오전·오후 두 가지 문구를 통째로 적어 영어 어순(`9:05 AM`)으로 옮길 수 있게 한다.
  const time = (hours + 1) + ':' + pad(minutes);
  const applyLabel = period === 0 ? `오전 ${time}로 선택` : `오후 ${time}로 선택`;
  const selectedLabel = period === 0 ? `선택한 시간 오전 ${time}` : `선택한 시간 오후 ${time}`;
  return <ScheduleSheet title="시작 시간" detent={0} snapPoints={[height < 740 ? '88%' : '65%', '94%']} onClose={onClose} footer={<><Button size="lg" label={applyLabel} onPress={() => onApply(result)} /><Button variant="tertiary" label="시간은 정하지 않을게요" onPress={() => onApply(null)} /></>}>
    <BottomSheetScrollView enableFooterMarginAdjustment contentContainerStyle={styles.timeBody}><Text style={styles.note}>시작 시간은 선택이에요. 1분 단위로 정할 수 있어요.</Text><View style={styles.wheels}>
      <Wheel label="오전·오후" values={['오전', '오후']} value={period} onChange={setPeriod} />
      <Wheel label="시" values={Array.from({ length: 12 }, (_, i) => String(i + 1))} value={hours} onChange={setHours} />
      <Wheel label="분" values={Array.from({ length: 60 }, (_, i) => pad(i))} value={minutes} onChange={setMinutes} />
    </View><Text accessibilityLiveRegion="polite" style={styles.note}>{selectedLabel}</Text></BottomSheetScrollView>
  </ScheduleSheet>;
}
const styles = StyleSheet.create({
  calendar: { paddingHorizontal: 20, paddingBottom: 16, gap: 12 }, month: { flexDirection: 'row', alignItems: 'center' }, monthLabel: { flex: 1, textAlign: 'center', fontSize: 18, fontWeight: '700', color: c.textPrimary },
  target: { width: 44, height: 44, alignItems: 'center', justifyContent: 'center' }, reverse: { transform: [{ rotate: '180deg' }] }, grid: { flexDirection: 'row' },
  cell: { flex: 1, minWidth: 0, minHeight: 44, alignItems: 'center', justifyContent: 'center' }, day: { width: 40, minHeight: 40, borderRadius: 14, alignItems: 'center', justifyContent: 'center' }, today: { backgroundColor: tone.soft }, todayLabel: { color: c.cta, fontWeight: '700' },
  dayLabel: { fontSize: 15, lineHeight: 22, color: c.textPrimary }, selected: { backgroundColor: c.cta }, selectedLabel: { color: c.onCta, fontWeight: '700' }, disabled: { opacity: 0.3 }, note: { fontSize: 11, lineHeight: 17, color: c.textSecondary },
  timeBody: { paddingHorizontal: 20, gap: 16, paddingBottom: 16 }, wheels: { flexDirection: 'row', borderRadius: 20, backgroundColor: c.page, paddingHorizontal: 8 },
  wheel: { flex: 1, height: 220, overflow: 'hidden' }, wheelContent: { paddingVertical: 88 }, wheelRow: { height: 44, alignItems: 'center', justifyContent: 'center' }, wheelText: { fontSize: 22, color: c.textSecondary }, wheelSelected: { fontSize: 24, fontWeight: '700', color: c.textPrimary },
  selection: { position: 'absolute', top: 88, height: 44, left: 0, right: 0, backgroundColor: nativeLightTokens.color.secondaryPressedSurface },
});
