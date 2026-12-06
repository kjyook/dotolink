import { useEffect, useRef } from 'react';
import { AccessibilityInfo, findNodeHandle, Linking, Modal, Pressable, ScrollView, StyleSheet, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { nativePlaceCandidateTokens as c } from '@pinpop/design-system/native';
import type { SourceInformationComparisonItem, SourceInformationDecision } from '@pinpop/shared/saved-place-card';
import { Text } from '../../components/ui';
import { CandidateV2Icon } from './candidate-v2-icon';
import { translateText } from '../../components/ui/localization';
import { displayContent } from './display-content';

export interface SourceInformationChoiceSheetProps {
  readonly item: SourceInformationComparisonItem;
  readonly placeName: string;
  readonly address: string;
  readonly selected: Exclude<SourceInformationDecision, 'AUTO'> | null;
  readonly position: number;
  readonly total: number;
  readonly onSelect: (value: Exclude<SourceInformationDecision, 'AUTO'>) => void;
  readonly onApply: () => void;
  readonly onApplyAllIncoming: () => void;
  readonly onClose: () => void;
}

export function SourceInformationChoiceSheet({ item, placeName, address, selected, position, total, onSelect, onApply, onApplyAllIncoming, onClose }: SourceInformationChoiceSheetProps) {
  const insets = useSafeAreaInsets();
  const scroll = useRef<ScrollView>(null);
  const heading = useRef<View>(null);
  const focusHeading = () => { const node = findNodeHandle(heading.current); if (node !== null) AccessibilityInfo.setAccessibilityFocus(node); };
  useEffect(() => { scroll.current?.scrollTo({ y: 0, animated: false }); }, [item.candidateId]);
  if (item.action !== 'CHOOSE' || item.existingInformation === null || item.incomingInformation === null) return null;
  const cards = [
    { value: 'KEEP_EXISTING' as const, label: '기존 게시글', information: item.existingInformation },
    { value: 'USE_INCOMING' as const, label: '새 게시글', information: item.incomingInformation },
  ];
  return <Modal visible animationType="slide" onRequestClose={onClose} onShow={focusHeading}>
    <View style={[s.root, { paddingTop: insets.top }]} accessibilityViewIsModal>
      <View style={s.navigation}><Text accessibilityRole="header" style={s.title}>게시글 정보 선택</Text><Pressable accessibilityRole="button" accessibilityLabel={translateText('정보 선택 취소')} onPress={onClose} style={s.close}><CandidateV2Icon name="close" /></Pressable></View>
      <ScrollView ref={scroll} contentContainerStyle={s.content}>
        <View ref={heading} accessible accessibilityRole="header"><Text style={s.heading}>어떤 정보를 남길까요?</Text></View>
        <Text style={s.helper}>{'이미 저장한 장소예요.\n카드에 보여줄 정보를 골라 주세요.'}</Text>
        <View style={s.identity}><Text style={s.title} translate={false}>{displayContent(placeName)}</Text><Text style={s.meta} translate={false}>{displayContent(address)}</Text></View>
        {total > 1 && <Text accessibilityLiveRegion="polite" style={s.meta}>정보 선택 {position} / {total}</Text>}
        <View style={s.columns}>
          {cards.map(card => {
            const active = card.value === selected;
            return <View key={card.value} style={[s.card, active && s.selectedCard]}>
              <Pressable accessibilityRole="radio" accessibilityLabel={`${translateText(`${card.label} 속 정보`)}, ${[card.information.summary, ...card.information.displayTexts].filter(Boolean).join('. ')}`} accessibilityState={{ checked: active }} onPress={() => onSelect(card.value)} style={s.information}>
                <View style={s.cardHeader}><Text style={s.label}>{card.label}{'\n'}속 정보</Text><View style={[s.indicator, active && s.activeIndicator]}>{active && <CandidateV2Icon name="check" />}</View></View>
                {card.information.summary !== null && <Text style={s.body} translate={false}>{card.information.summary}</Text>}
                <View style={s.keywords}>{card.information.displayTexts.map(text => <Text key={text} style={s.keyword} translate={false}>{text}</Text>)}</View>
              </Pressable>
              <Pressable accessibilityRole="link" accessibilityLabel={translateText(`${card.label} 보기`)} onPress={() => { void Linking.openURL(card.information.sourceUrl).catch(() => AccessibilityInfo.announceForAccessibility(translateText('게시글을 열지 못했어요. 다시 눌러 주세요.'))); }} style={s.source}><Text style={s.meta}>게시글 보기 ↗</Text></Pressable>
              <Pressable accessibilityRole="button" accessibilityLabel={translateText(`${card.label} 정보 ${active ? '선택됨' : '선택'}`)} onPress={() => onSelect(card.value)} style={[s.select, active && s.selectedButton]}><Text style={[s.selectText, active && s.selectedText]}>{active ? '선택됨' : '이 정보 선택'}</Text></Pressable>
            </View>;
          })}
        </View>
      </ScrollView>
      <View style={[s.footer, { paddingBottom: Math.max(26, insets.bottom) }]}>
        <Pressable accessibilityRole="button" accessibilityState={{ disabled: selected === null }} disabled={selected === null} onPress={onApply} style={[s.primary, selected === null && s.disabled]}><Text style={[s.primaryText, selected === null && s.disabledText]}>{position < total ? '적용하고 다음' : '선택한 정보로 저장'}</Text></Pressable>
        {total > 1 && <Pressable accessibilityRole="button" accessibilityLabel={translateText('모두 새 정보로 저장')} accessibilityHint={translateText(`앞서 고른 기존 정보도 포함해 충돌 ${total}곳을 모두 새 정보로 저장해요`)} onPress={onApplyAllIncoming} style={s.secondary}><Text style={s.secondaryText}>모두 새 정보로 저장</Text></Pressable>}
        <Text style={[s.meta, s.footnote]}>{total > 1 ? `앞서 고른 기존 정보도 포함해\n충돌 ${total}곳을 모두 새 정보로 저장해요` : '선택을 마치면 바로 저장돼요'}</Text>
      </View>
    </View>
  </Modal>;
}
const s = StyleSheet.create({
  root: { flex: 1, backgroundColor: c.page }, navigation: { minHeight: 56, paddingHorizontal: 20, flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 8 },
  title: { fontSize: 18, lineHeight: 24, fontWeight: '700', color: c.textPrimary, flexShrink: 1 }, close: { width: 44, height: 44, alignItems: 'center', justifyContent: 'center' },
  content: { paddingHorizontal: 20, paddingTop: 20, paddingBottom: 24, gap: 16 }, heading: { fontSize: 24, lineHeight: 36, fontWeight: '700', color: c.textPrimary },
  helper: { fontSize: 14, lineHeight: 22, color: c.textSecondary }, identity: { gap: 4 }, meta: { fontSize: 12, lineHeight: 18, color: c.textSecondary },
  columns: { flexDirection: 'row', gap: 12, alignItems: 'stretch' }, card: { flex: 1, minWidth: 0, minHeight: 388, borderWidth: 1, borderColor: c.border, backgroundColor: c.surface, borderRadius: 16, padding: 12, gap: 12 },
  selectedCard: { borderColor: c.accent, backgroundColor: c.accentSoft }, information: { flexGrow: 1, gap: 12, minHeight: 44 }, cardHeader: { minHeight: 40, flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 4 },
  label: { fontSize: 12, lineHeight: 18, fontWeight: '700', color: c.textPrimary, flexShrink: 1 }, indicator: { width: 20, height: 20, flexShrink: 0, borderRadius: 10, borderWidth: 1, borderColor: c.border, alignItems: 'center', justifyContent: 'center' }, activeIndicator: { borderColor: c.accent, backgroundColor: c.accent },
  body: { fontSize: 14, lineHeight: 22, color: c.textPrimary }, keywords: { gap: 4 }, keyword: { fontSize: 12, lineHeight: 20, color: c.textSecondary }, source: { minHeight: 44, alignItems: 'center', justifyContent: 'center' },
  select: { minHeight: 44, borderRadius: 12, backgroundColor: '#efe9df', alignItems: 'center', justifyContent: 'center', paddingHorizontal: 4 }, selectedButton: { backgroundColor: c.accentSoft }, selectText: { fontSize: 12, lineHeight: 18, fontWeight: '700', color: c.textSecondary }, selectedText: { color: c.brand },
  footer: { paddingHorizontal: 20, paddingTop: 12, gap: 8 }, primary: { minHeight: 52, borderRadius: 999, paddingHorizontal: 24, alignItems: 'center', justifyContent: 'center', backgroundColor: c.cta }, primaryText: { fontSize: 16, lineHeight: 24, fontWeight: '700', color: c.onCta },
  secondary: { minHeight: 52, borderRadius: 999, borderWidth: 1, borderColor: c.border, backgroundColor: c.surface, paddingHorizontal: 24, alignItems: 'center', justifyContent: 'center' }, secondaryText: { fontSize: 16, lineHeight: 24, fontWeight: '700', color: c.textPrimary },
  disabled: { backgroundColor: c.disabledSurface }, disabledText: { color: c.disabledContent }, footnote: { textAlign: 'center' },
});
