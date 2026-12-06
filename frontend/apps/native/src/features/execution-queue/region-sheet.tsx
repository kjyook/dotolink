import { useState } from 'react';
import { Keyboard, Platform, Pressable, StyleSheet, View } from 'react-native';
import { BottomSheetScrollView, BottomSheetTextInput } from '@gorhom/bottom-sheet';
import { nativePlaceCandidateTokens as c, resolveNativeKakaoOtfFamily } from '@pinpop/design-system/native';
import { Text } from '../../components/ui';
import { validateNativeRecommendationInput } from '../auth';
import { CourseButton } from './course-button';
import { CourseIcon } from './course-icon';
import { ScheduleSheet } from './schedule-sheet';
import { translateText } from '../../components/ui/localization';

export function RegionSheet({ value, onApply, onClose }: {
  value: string; onApply: (region: string) => void; onClose: () => void;
}) {
  const [draft, setDraft] = useState(value);
  const checked = validateNativeRecommendationInput({ scope: 'MY_PLACES', category: 'CAFE', query: '', region: draft });
  return <ScheduleSheet title="지역 선택" detent={0} onClose={() => { Keyboard.dismiss(); onClose(); }}
    footer={<CourseButton label="이 지역으로 적용" disabled={!checked.valid}
      onPress={() => { if (checked.valid) { Keyboard.dismiss(); onApply(draft.trim()); } }} />}>
    <BottomSheetScrollView enableFooterMarginAdjustment keyboardShouldPersistTaps="handled" contentContainerStyle={styles.body}>
      <Text style={styles.description}>주소에 포함된 지역으로 추천받아요.</Text>
      <Pressable accessibilityRole="radio" accessibilityLabel={translateText('지역 상관없음')} accessibilityState={{ checked: draft === '' }}
        onPress={() => setDraft('')} style={styles.option}>
        <Text style={styles.label}>지역 상관없음</Text>{draft === '' && <View style={styles.checked}><CourseIcon name="check" /></View>}
      </Pressable>
      <View style={styles.field}><Text style={styles.label}>지역 직접 입력</Text>
        <BottomSheetTextInput testID="recommendation-region" accessibilityLabel={translateText('지역, 선택 입력')}
          accessibilityHint={translateText('주소에 포함된 지역명을 80자 이내로 적어주세요')} placeholder={translateText('예: 마포구, 성동구')}
          placeholderTextColor={c.textSecondary} value={draft} onChangeText={setDraft} returnKeyType="done"
          onSubmitEditing={Keyboard.dismiss} style={[styles.input, !checked.valid && styles.invalid]} />
        <Text accessibilityRole={!checked.valid ? 'alert' : undefined} style={[styles.note, !checked.valid && styles.error]}>
          {checked.valid ? `${[...draft.trim()].length} / 80자 · 비워 두면 지역 상관없음` : '지역은 올바른 문자로 80자 이내로 적어주세요.'}</Text>
      </View>
    </BottomSheetScrollView>
  </ScheduleSheet>;
}
const styles = StyleSheet.create({
  body: { paddingHorizontal: 20, paddingBottom: 20, gap: 16 },
  description: { fontSize: 14, lineHeight: 21, color: c.textSecondary },
  option: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', minHeight: 56 },
  checked: { width: 32, height: 32, borderRadius: 16, backgroundColor: c.cta, alignItems: 'center', justifyContent: 'center' },
  label: { fontSize: 16, lineHeight: 24, fontWeight: '700', color: c.textPrimary },
  field: { gap: 8 }, input: { minHeight: 52, padding: 16, borderRadius: 16, borderWidth: 1, borderColor: c.borderSubtle, color: c.textPrimary, fontFamily: resolveNativeKakaoOtfFamily(Platform.OS === 'ios' ? 'ios' : 'android', '400'), fontSize: 16, lineHeight: 24 },
  note: { fontSize: 12, lineHeight: 18, color: c.textSecondary }, invalid: { borderColor: c.errorInk }, error: { color: c.errorInk },
});
