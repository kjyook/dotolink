import { CourseLoading } from './course-loading';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { useEffect, useState } from 'react';
import { AccessibilityInfo, Pressable, ScrollView, StyleSheet, View } from 'react-native';
import { nativePlaceCandidateTokens as c } from '@pinpop/design-system/native';
import { FeatureHeader } from '../../components/layout/feature-header';
import { Text } from '../../components/ui';
import { DpIcon } from '../../components/ui/dp-icon';
import { CourseButton as Button } from './course-button';
import { CourseIcon } from './course-icon';
import { Pill, tone } from './schedule-ui';
import { decodeKeywordPreference, preferenceDisplayText, preferenceKeywordGroups, preferenceKeywords } from './preference-keywords';
import type { NativeCourseFlow } from './use-native-course-flow';
import { translateText } from '../../components/ui/localization';

export function PreferenceSummary({ text, disabled, onEdit }: { text: string; disabled: boolean; onEdit: () => void }) {
  const ids = decodeKeywordPreference(text);
  return <View testID="preference-summary" style={styles.summary}>
    <View style={styles.summaryRow}><CourseIcon name="sliders" size={16} color={c.cta} /><Text style={styles.summaryTitle}>내 취향</Text>
      <Pressable accessibilityRole="button" accessibilityLabel={translateText('내 취향 수정')} disabled={disabled}
        accessibilityState={{ disabled }} onPress={onEdit} style={styles.edit}>
        <Text style={styles.editText}>수정</Text><CourseIcon name="chevron" size={14} color={c.cta} />
      </Pressable></View>
    {ids ? <View style={styles.summaryChips}>{ids.map(id => <Pill key={id} label={preferenceKeywords.find(word => word.id === id)!.label} />)}</View> :
      <Text style={styles.summaryText} translate={false}>{preferenceDisplayText(text)}</Text>}
  </View>;
}

export function PreferenceScreen({ flow, onBack, onOpenAuth, active = true }: {
  flow: NativeCourseFlow; onBack: () => void; onOpenAuth: () => void; active?: boolean;
}) {
  const { controller, state } = flow, p = state.preference;
  const insets = useSafeAreaInsets();
  const current = active && flow.visible !== false, ready = current && flow.available;
  const [expandedGroups, setExpandedGroups] = useState<Readonly<Record<string, boolean>>>({});
  const loading = p.phase === 'loading' || p.phase === 'idle';
  const readError = p.phase === 'load-error';
  const unknown = p.phase === 'unknown' || p.phase === 'checking';
  const busy = loading || p.phase === 'saving' || p.phase === 'checking';
  const editable = ready && ['input', 'error', 'conflict'].includes(p.phase);
  const legacy = p.keywordIds === null;
  const count = p.keywordIds?.length ?? 0;
  const needsAuth = p.authRequired || flow.authMode !== 'authenticated';
  useEffect(() => {
    const savedIds = p.saved === null ? [] : decodeKeywordPreference(p.saved) ?? [];
    setExpandedGroups(Object.fromEntries(preferenceKeywordGroups.map(group => [group.id, group.additional.some(id => savedIds.includes(id))])));
  }, [p.saved, state.ownerGeneration]);
  useEffect(() => {
    if (!current) return;
    const message = p.phase === 'saving' ? '취향을 저장하고 있어요.' : p.phase === 'checking' ? '저장 상태를 확인하고 있어요.' : p.message;
    if (message) AccessibilityInfo.announceForAccessibility(translateText(message));
  }, [current, p.phase, p.message]);
  const label = needsAuth ? flow.authMode === 'policy' ? '정책 확인하기' : '로그인하기' : loading ? '취향 확인 중' : readError ? '다시 불러오기' :
    p.phase === 'checking' ? '저장 상태 확인 중' : unknown ? '저장 상태 다시 확인' : p.phase === 'saving' ? '취향 저장 중' :
    legacy ? '이 취향 유지하기' : ['error', 'conflict'].includes(p.phase) ? '다시 저장하기' : p.editing ? '취향 저장하기' : '취향 저장하고 계속';
  const backDisabled = !current || controller.preferenceBackBlocked();
  return <View testID="preference-screen" style={styles.root}>
    <FeatureHeader appearance="my-room" title={loading || readError ? '일정 만들기' : '내 취향 고르기'} leading={<Pressable accessibilityRole="button" accessibilityLabel={translateText('뒤로가기')} disabled={backDisabled}
      accessibilityState={{ disabled: backDisabled }} onPress={onBack} style={styles.back}>
      <DpIcon name="back" /></Pressable>} />
    <ScrollView contentContainerStyle={styles.body} keyboardShouldPersistTaps="handled">
      <View style={styles.intro}><Text accessibilityRole="header" style={styles.title}>
        {loading ? '저장된 취향을 확인하고 있어요' : readError ? '취향을 불러오지 못했어요' : unknown ? '저장됐는지 확인이 필요해요' : legacy ? '현재 저장된 취향' : '어떤 곳을 좋아하세요?'}</Text>
        <Text style={styles.subtitle}>{loading ? '잠시만 기다려 주세요.' : readError ? '잠시 후 다시 불러와 주세요. 저장된 취향을 확인한 뒤 이어갈 수 있어요.' : unknown ?
          '선택한 취향은 그대로 보관하고 있어요. 저장 상태를 먼저 확인할게요.' : legacy ?
          '기존 취향을 그대로 사용하거나, 단어를 골라 새롭게 바꿀 수 있어요.' : '끌리는 단어를 3~5개 골라주세요.\n취향과 비슷한 장소를 찾아드려요.'}</Text></View>
      {loading && <CourseLoading kind="preference" label="저장된 취향 확인 중" active={active} />}
      {readError && <Button label="일정으로 돌아가기" variant="tertiary" disabled={!current} onPress={onBack} />}
      {!loading && !readError && <>
        {(p.phase === 'error' || p.phase === 'conflict' || unknown) && p.message && <View accessibilityRole="alert" style={styles.errorNotice}>
          <Text style={styles.errorText}>{p.message}</Text>
          {p.phase === 'conflict' && p.saved !== null && <Text style={styles.subtitle} translate={false}>{translateText('현재 저장된 취향:')} {p.saved || translateText('없음')}</Text>}
        </View>}
        {legacy ? <View style={styles.summary}>
          <Text testID="legacy-preference" style={styles.subtitle} translate={false}>{p.draft}</Text>
          <Button label="키워드로 바꾸기" variant="secondary" disabled={!editable} onPress={() => controller.replacePreferenceWithKeywords()} />
        </View> : <>
          {preferenceKeywordGroups.map(group => {
            const expanded = expandedGroups[group.id] === true;
            const visibleIds = [...group.primary, ...group.additional.filter(id => expanded || p.keywordIds!.includes(id))];
            return <View key={group.id} style={styles.group}>
              <View style={styles.groupHeading}><Text style={styles.label}>{group.label}</Text>
                <Pressable accessibilityRole="button" accessibilityLabel={translateText(group.label) + ' ' + translateText(expanded ? '접기' : '더 보기')}
                  accessibilityState={{ expanded, disabled: !editable }} disabled={!editable}
                  onPress={() => setExpandedGroups(previous => ({ ...previous, [group.id]: !expanded }))} style={styles.more}>
                  <Text style={styles.helper}>{expanded ? '접기' : '더 보기'}</Text>
                  <View style={{ transform: [{ rotate: expanded ? '-90deg' : '90deg' }] }}><CourseIcon name="chevron" size={14} color={tone.muted} /></View>
                </Pressable>
              </View><View style={styles.chips}>
              {visibleIds.map(id => {
                const word = preferenceKeywords.find(word => word.id === id)!;
                const selected = p.keywordIds!.includes(word.id), disabled = !editable || !selected && count >= 5;
                return <Pressable key={word.id} testID={'preference-keyword-' + word.id} accessibilityRole="checkbox" accessibilityLabel={translateText(word.label)}
                  accessibilityState={{ checked: selected, disabled }} disabled={disabled}
                  onPress={() => controller.togglePreferenceKeyword(word.id)} style={[styles.chip, selected && styles.selectedChip, disabled && !selected && styles.disabledChip]}>
                  <Text style={[styles.chipText, selected && styles.selectedText]}>{word.label}</Text>
                </Pressable>;
              })}
              </View>
            </View>;
          })}
          {count >= 5 && <Text accessibilityRole="alert" style={styles.helper}>5개를 골랐어요. 다른 단어를 고르려면 하나를 해제해주세요.</Text>}
        </>}
        {p.editing && <Text style={styles.helper}>다음 추천부터 반영돼요. 이미 저장한 코스와 일정은 바뀌지 않아요.</Text>}
      </>}
    </ScrollView>
    <View style={[styles.footer, { paddingBottom: Math.max(24, insets.bottom) }]}>
      {!loading && !readError && !legacy && count > 0 && <View testID="preference-selected" style={styles.selectedRow}>
        {p.keywordIds!.map(id => <Pill key={id} label={preferenceKeywords.find(word => word.id === id)!.label} />)}
        {count < 5 && <View style={styles.remaining}><Text style={styles.remainingText}>{5 - count}개 더 고를 수 있어요</Text></View>}
      </View>}
      {!loading && !readError && !legacy && <Text accessibilityLiveRegion="polite" style={[styles.helper, styles.center]}><Text style={styles.count}>{count} / 5개 선택</Text> · 저장 후에도 바꿀 수 있어요</Text>}
      <Button size="lg" testID="preference-submit" label={label} accessibilityState={{ busy }}
        disabled={!current || busy || (!needsAuth && (!ready || !readError && !unknown && !legacy && decodeKeywordPreference(p.draft) === null))}
        onPress={needsAuth ? onOpenAuth : readError || unknown ? () => void controller.loadPreference() : legacy ? onBack : () => void controller.savePreference()} />
    </View>
  </View>;
}
const styles = StyleSheet.create({
  root: { flex: 1, backgroundColor: c.surface }, back: { minWidth: 48, minHeight: 48, alignItems: 'center', justifyContent: 'center' },
  body: { padding: 20, gap: 20 }, intro: { gap: 6 }, grow: { flex: 1 },
  title: { fontSize: 24, lineHeight: 34, fontWeight: '700', color: c.textPrimary }, subtitle: { fontSize: 13, lineHeight: 20, color: c.textSecondary },
  label: { fontSize: 15, lineHeight: 22, fontWeight: '700', color: c.textPrimary }, helper: { fontSize: 12, lineHeight: 18, color: c.textSecondary },
  center: { textAlign: 'center' }, count: { fontSize: 12, lineHeight: 18, fontWeight: '700', color: c.cta },
  group: { gap: 10 }, groupHeading: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 8 }, chips: { flexDirection: 'row', flexWrap: 'wrap', gap: 8 },
  chip: { minHeight: 44, justifyContent: 'center', alignItems: 'center', paddingHorizontal: 14, paddingVertical: 10, borderRadius: 999, borderWidth: 1, borderColor: c.border, backgroundColor: c.surface },
  chipText: { fontSize: 14, lineHeight: 21, color: c.textPrimary }, selectedChip: { borderColor: c.cta, backgroundColor: c.cta },
  selectedText: { fontWeight: '700', color: c.onCta }, disabledChip: { opacity: 0.55 }, more: { minHeight: 44, minWidth: 76, flexDirection: 'row', alignItems: 'center', justifyContent: 'flex-end', gap: 4 },
  footer: { gap: 8, paddingHorizontal: 20, paddingTop: 10, paddingBottom: 24, backgroundColor: c.surface, borderTopWidth: StyleSheet.hairlineWidth, borderTopColor: c.borderSubtle },
  selectedRow: { flexDirection: 'row', flexWrap: 'wrap', justifyContent: 'center', alignItems: 'center', gap: 6 },
  remaining: { borderRadius: 999, borderWidth: 1, borderStyle: 'dashed', borderColor: c.border, paddingHorizontal: 10, paddingVertical: 3 },
  remainingText: { fontSize: 11, lineHeight: 16, color: c.textSecondary },
  summary: { paddingHorizontal: 14, paddingVertical: 8, gap: 6, borderRadius: 18, backgroundColor: tone.page },
  summaryRow: { flexDirection: 'row', alignItems: 'center', gap: 8 }, summaryText: { fontSize: 15, lineHeight: 23, color: c.textSecondary }, summaryTitle: { flex: 1, fontSize: 13, lineHeight: 20, fontWeight: '700', color: c.textPrimary },
  edit: { minWidth: 44, minHeight: 44, flexDirection: 'row', alignItems: 'center', justifyContent: 'flex-end', gap: 2 }, editText: { color: c.cta, fontSize: 12, lineHeight: 18, fontWeight: '700' },
  summaryChips: { flexDirection: 'row', flexWrap: 'wrap', gap: 6 },
  errorNotice: { padding: 16, gap: 8, borderRadius: 16, backgroundColor: tone.page }, errorText: { fontSize: 13, lineHeight: 20, color: c.errorInk },
});
