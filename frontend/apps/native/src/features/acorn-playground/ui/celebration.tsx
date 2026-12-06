import { useEffect } from 'react';
import { AccessibilityInfo, StyleSheet, View } from 'react-native';
import { Image } from 'expo-image';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { LEAGUE_PROMOTION_BONUS, type LeagueCelebration } from '@pinpop/shared/acorn-playground';
import { Text } from '../../../components/ui';
import { PLAYGROUND_ART, TIER_ART } from '../assets';
import { TIER_LABEL } from '../model/copy';
import { playHaptic } from '../model/haptics';
import { C, CandyButton, CreamCard, TitleText } from './kit';
import { translateText } from '../../../components/ui/localization';

function headline(celebration: LeagueCelebration): string {
  const tier = `${TIER_LABEL[celebration.newTier]} 리그`;
  if (celebration.outcome === 'PROMOTED') return `승급! ${tier}`;
  if (celebration.outcome === 'DEMOTED') return `${tier}로 이동해요`;
  return `${tier} 유지!`;
}

/**
 * Weekly settlement result, shown once on the next playground entry and acknowledged on close.
 * `rank` is the settlement placement in the group (R15), presented as a placement.
 */
export function CelebrationScreen({
  celebration,
  onDone,
  onLeague,
}: {
  celebration: LeagueCelebration;
  onDone: () => void;
  onLeague: () => void;
}) {
  const insets = useSafeAreaInsets();
  const bonus = celebration.outcome === 'PROMOTED' ? LEAGUE_PROMOTION_BONUS : 0;
  const tierReward = Math.max(0, celebration.reward - bonus);
  useEffect(() => {
    if (celebration.outcome === 'PROMOTED') playHaptic('win');
    AccessibilityInfo.announceForAccessibility(
      `${translateText('이번 주 결산')}. ${translateText(headline(celebration))}. ${translateText(`${TIER_LABEL[celebration.previousTier]} 리그를 ${celebration.rank}위로 마쳤어요`)}`,
    );
  }, [celebration]);
  return (
    <View style={[styles.root, { paddingTop: insets.top + 32, paddingBottom: insets.bottom + 20 }]} testID="league-celebration">
      <Text style={styles.kicker}>이번 주 결산</Text>
      <View style={styles.badges} accessible={false}>
        {celebration.previousTier !== celebration.newTier ? (
          <>
            <Image source={TIER_ART[celebration.previousTier]} style={styles.badgeSmall} />
            <Text style={styles.arrow}>→</Text>
          </>
        ) : null}
        <Image source={TIER_ART[celebration.newTier]} style={styles.badgeBig} />
      </View>
      <TitleText size={34} header style={styles.center}>
        {headline(celebration)}
      </TitleText>
      <Text style={styles.sub}>
        {TIER_LABEL[celebration.previousTier]} 리그를 {celebration.rank}위로 마쳤어요
      </Text>
      <CreamCard style={styles.card}>
        <View style={styles.row}>
          <Text style={styles.label}>{TIER_LABEL[celebration.newTier]} 리그 보상</Text>
          <Text style={styles.value}>{tierReward}</Text>
        </View>
        {bonus > 0 ? (
          <View style={styles.row}>
            <Text style={styles.label}>승급 보너스</Text>
            <Text style={styles.value}>{bonus}</Text>
          </View>
        ) : null}
        <View style={styles.divider} />
        <View style={styles.row}>
          {/* Only a PAID credit reached the wallet; otherwise the amount is the nominal reward. */}
          <Text style={styles.total}>{celebration.creditStatus === 'PAID' ? '받은 도토리' : '이번 주 보상'}</Text>
          <View style={styles.totalValue}>
            <Image source={PLAYGROUND_ART.acornBrown} style={styles.acorn} accessible={false} />
            <Text style={styles.totalNumber}>{celebration.reward}</Text>
          </View>
        </View>
        {celebration.creditStatus === 'BALANCE_LIMIT' ? (
          <Text style={styles.note}>도토리 지갑이 가득 차서 이번 보상은 받지 못했어요.</Text>
        ) : celebration.creditStatus === 'PAID' && celebration.reward > 0 ? (
          <Text style={styles.note}>보상은 자동으로 지갑에 들어갔어요.</Text>
        ) : null}
      </CreamCard>
      <CandyButton label="좋아요" tone="orange" onPress={onDone} testID="celebration-done" />
      <CandyButton label="새 리그 보러 가기" tone="blue" onPress={onLeague} testID="celebration-league" />
      <Text style={styles.footer}>새 리그는 매주 월요일 0시에 시작해요 · 같은 티어 30명과 겨뤄요</Text>
    </View>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1, paddingHorizontal: 22, gap: 12, justifyContent: 'center', backgroundColor: 'rgba(46,28,16,0.55)' },
  kicker: { textAlign: 'center', color: '#FFFFFF', fontWeight: '800', fontSize: 16 },
  badges: { flexDirection: 'row', alignItems: 'center', justifyContent: 'center', gap: 10 },
  badgeSmall: { width: 64, height: 64 },
  badgeBig: { width: 150, height: 150 },
  arrow: { color: '#FFFFFF', fontSize: 28, fontWeight: '900' },
  center: { alignSelf: 'center', textAlign: 'center' },
  sub: { textAlign: 'center', color: '#FFFFFF', fontSize: 15 },
  card: { gap: 10 },
  row: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center' },
  label: { color: C.brown, fontSize: 14 },
  value: { color: C.ink, fontWeight: '800', fontSize: 15 },
  divider: { height: 1, borderStyle: 'dashed', borderWidth: 1, borderColor: C.line },
  total: { color: C.ink, fontWeight: '800', fontSize: 15 },
  totalValue: { flexDirection: 'row', alignItems: 'center', gap: 6 },
  acorn: { width: 24, height: 24 },
  totalNumber: { color: C.orangeDark, fontWeight: '900', fontSize: 22 },
  note: { color: C.muted, fontSize: 12 },
  footer: { textAlign: 'center', color: '#F2E3CB', fontSize: 12 },
});
