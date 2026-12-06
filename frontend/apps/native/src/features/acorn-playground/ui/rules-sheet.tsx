import { useEffect } from 'react';
import { AccessibilityInfo, BackHandler, Modal, Pressable, ScrollView, StyleSheet, View } from 'react-native';
import { Image } from 'expo-image';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import {
  ACORN_TEN_DAILY_PLAYS,
  ACORN_TEN_POINTS_PER_ACORN,
  ODD_EVEN_LOSS_LIMIT,
  ODD_EVEN_LOSS_STREAK,
  ODD_EVEN_MAX_DOUBLE_UPS,
  ODD_EVEN_STAKES,
  ODD_EVEN_WIN_PER_HUNDRED,
  PLAYGROUND_RULES_VERSION,
  type PlaygroundState,
} from '@pinpop/shared/acorn-playground';
import { Text } from '../../../components/ui';
import { PLAYGROUND_ART } from '../assets';
import { C, TitleText } from './kit';
import { translateText } from '../../../components/ui/localization';

const SCRATCH_ROWS = [
  ['꽝', '45%'],
  ['도토리 5개', '35%'],
  ['도토리 10개', '15%'],
  ['도토리 30개', '4.5%'],
  ['도토리 100개', '0.5%'],
] as const;

function Row({ label, value, accent = false }: { label: string; value: string; accent?: boolean }) {
  return (
    <View style={styles.row} accessible accessibilityLabel={`${translateText(label)} ${translateText(value)}`}>
      <Text style={styles.rowLabel}>{label}</Text>
      <Text style={[styles.rowValue, accent ? styles.accent : null]}>{value}</Text>
    </View>
  );
}

function Section({ art, title, children }: { art: number; title: string; children: React.ReactNode }) {
  return (
    <View style={styles.section}>
      <View style={styles.sectionHead}>
        <Image source={art} style={styles.sectionArt} accessible={false} />
        <Text accessibilityRole="header" style={styles.sectionTitle}>
          {title}
        </Text>
      </View>
      {children}
    </View>
  );
}

/** G6 probabilities and rules; always shows limits, what remains today and the rules version. */
export function PlaygroundRulesSheet({
  visible,
  state,
  onClose,
}: {
  visible: boolean;
  state: PlaygroundState | null;
  onClose: () => void;
}) {
  const insets = useSafeAreaInsets();
  useEffect(() => {
    if (!visible) return;
    AccessibilityInfo.announceForAccessibility(translateText('확률과 규칙'));
    const back = BackHandler.addEventListener('hardwareBackPress', () => {
      onClose();
      return true;
    });
    return () => back.remove();
  }, [visible, onClose]);
  const tickets = state ? state.tickets.available + state.tickets.unrevealed.length : null;
  const plays = state ? state.ten.limit - state.ten.playsUsed : null;
  return (
    <Modal visible={visible} transparent animationType="slide" onRequestClose={onClose} statusBarTranslucent>
      <View style={styles.scrim}>
        <Pressable accessibilityLabel={translateText('규칙 닫기')} style={StyleSheet.absoluteFill} onPress={onClose} />
        <View style={[styles.sheet, { paddingBottom: insets.bottom + 16 }]} testID="playground-rules">
          <View style={styles.grip} />
          <View style={styles.head}>
            <TitleText size={22} color={C.ink} header>
              확률·규칙
            </TitleText>
            <Pressable accessibilityRole="button" accessibilityLabel={translateText('닫기')} onPress={onClose} style={styles.close} hitSlop={8}>
              <Text style={styles.closeGlyph}>✕</Text>
            </Pressable>
          </View>
          <ScrollView contentContainerStyle={styles.body}>
            <Section art={PLAYGROUND_ART.ticket} title="도토리 긁기 복권">
              {SCRATCH_ROWS.map(([label, value], index) => (
                <Row key={label} label={label} value={value} accent={index === SCRATCH_ROWS.length - 1} />
              ))}
              <Row label="기대값" value="도토리 5.1개" />
              {tickets !== null ? <Row label="오늘 남은 복권" value={`${tickets}장`} /> : null}
            </Section>
            <Section art={PLAYGROUND_ART.ten} title="도토리 텐">
              <Row label="터트린 도토리 1개" value="1점" />
              <Row label={`${ACORN_TEN_POINTS_PER_ACORN}점마다`} value="도토리 1개" />
              <Row label="하루" value={`${ACORN_TEN_DAILY_PLAYS}판 · 리그엔 하루 최고 점수만`} />
              {plays !== null ? <Row label="오늘 남은 판" value={`${plays}판`} /> : null}
            </Section>
            <Section art={PLAYGROUND_ART.cups} title="다람쥐 홀짝">
              <Row label="맞힐 확률" value={`${ODD_EVEN_WIN_PER_HUNDRED}%`} accent />
              <Row label="기대값" value="건 도토리의 98%" />
              <Row label="한 번에 걸 수 있는 도토리" value={`${ODD_EVEN_STAKES[0]}~${ODD_EVEN_STAKES[2]}개`} />
              <Row label="하루 최대 잃을 수 있는 도토리" value={`${ODD_EVEN_LOSS_LIMIT}개`} />
              <Row label="연속으로 지면" value={`${ODD_EVEN_LOSS_STREAK}번째에 오늘은 쉬어요`} />
              <Row label="더블업" value={`연속 ${ODD_EVEN_MAX_DOUBLE_UPS}번까지`} />
            </Section>
            <View style={styles.notes}>
              <Text style={styles.note}>· 놀이터에서 받는 도토리에는 하루 한도가 없어요. 홀짝은 잃는 쪽만 하루 {ODD_EVEN_LOSS_LIMIT}개로 막아요.</Text>
              <Text style={styles.note}>· 결과는 서버에서 정해지고, 앱은 결과를 보여주기만 해요.</Text>
              <Text style={styles.note}>· 도토리는 구매·환전할 수 없어요.</Text>
              <Text style={styles.version}>규칙 버전 {state?.rulesVersion ?? PLAYGROUND_RULES_VERSION}</Text>
            </View>
          </ScrollView>
        </View>
      </View>
    </Modal>
  );
}

const styles = StyleSheet.create({
  scrim: { flex: 1, justifyContent: 'flex-end', backgroundColor: 'rgba(30,20,12,0.45)' },
  sheet: {
    backgroundColor: '#FFFFFF',
    borderTopLeftRadius: 28,
    borderTopRightRadius: 28,
    maxHeight: '86%',
    paddingTop: 10,
  },
  grip: { alignSelf: 'center', width: 44, height: 5, borderRadius: 3, backgroundColor: C.line },
  head: { flexDirection: 'row', alignItems: 'center', paddingHorizontal: 20, paddingVertical: 10 },
  close: { marginLeft: 'auto', width: 44, height: 44, alignItems: 'center', justifyContent: 'center' },
  closeGlyph: { fontSize: 20, color: C.muted },
  body: { paddingHorizontal: 20, gap: 14, paddingBottom: 12 },
  section: { backgroundColor: '#FBF4E8', borderRadius: 18, padding: 16, gap: 8 },
  sectionHead: { flexDirection: 'row', alignItems: 'center', gap: 10, marginBottom: 4 },
  sectionArt: { width: 32, height: 32 },
  sectionTitle: { fontSize: 16, fontWeight: '800', color: C.ink },
  row: { flexDirection: 'row', justifyContent: 'space-between', gap: 12, minHeight: 22 },
  rowLabel: { fontSize: 14, color: C.brown, flexShrink: 1 },
  rowValue: { fontSize: 14, fontWeight: '800', color: C.ink, textAlign: 'right', flexShrink: 1 },
  accent: { color: C.orangeDark },
  notes: { backgroundColor: '#FFF3D6', borderRadius: 16, padding: 14, gap: 6 },
  note: { fontSize: 13, color: C.brown, lineHeight: 19 },
  version: { fontSize: 12, color: C.muted, marginTop: 4 },
});
