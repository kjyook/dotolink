import { Pressable, ScrollView, StyleSheet, View } from 'react-native';
import { Image } from 'expo-image';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import type { PlaygroundState } from '@pinpop/shared/acorn-playground';
import { PLAYGROUND_ART } from '../assets';
import { TIER_LABEL } from '../model/copy';
import { oddEvenBlock } from '../model/odd-even-rules';
import type { PlaygroundSession } from '../model/session';
import { AcornCount, C, CandyButton, CreamCard, GradientFill, KText, PlaygroundHeader, Ribbon, TitleText, WoodPanel } from './kit';
import { usePlaygroundBack } from './page-frame';
import { translateText } from '../../../components/ui/localization';

function GameRow(props: {
  art: number;
  title: string;
  subtitle: string;
  status: string;
  action: string;
  tone: 'orange' | 'green' | 'blue';
  disabled: boolean;
  onPress: () => void;
  testID: string;
}) {
  return (
    <View style={styles.row}>
      <View style={styles.iconTile}>
        <Image source={props.art} style={styles.iconImage} accessible={false} contentFit="contain" />
      </View>
      <View style={styles.rowText}>
        <KText size={18} color={C.cream} lines={1}>
          {props.title}
        </KText>
        <KText size={13} color={C.tan} lines={1}>
          {props.subtitle}
        </KText>
        <View style={styles.status}>
          <KText size={11} color={C.yellow} lines={1}>
            {props.status}
          </KText>
        </View>
      </View>
      <CandyButton
        size="hub"
        label={props.action}
        tone={props.tone}
        disabled={props.disabled}
        onPress={props.onPress}
        testID={props.testID}
        accessibilityHint={`${translateText(props.title)}, ${translateText(props.status)}`}
      />
    </View>
  );
}

/** G1 playground hub (Figma 6666:949). */
export function PlaygroundHub({ session, state }: { session: PlaygroundSession; state: PlaygroundState }) {
  const back = usePlaygroundBack();
  const insets = useSafeAreaInsets();
  const tickets = state.tickets.available + state.tickets.unrevealed.length;
  const playsLeft = Math.max(0, state.ten.limit - state.ten.playsUsed);
  const league = state.league;
  const oddEvenClosed = state.oddEven.status === 'CLOSED' && !state.oddEven.openChain;
  const oddEvenBlocked = oddEvenClosed || state.oddEven.openChain ? null : oddEvenBlock(state);
  const leagueLabel = league
    ? league.state === 'SETTLING'
      ? '리그 정산 중'
      : `${TIER_LABEL[league.tier]} 리그 ${league.rank ?? '-'}위`
    : '이번 주 리그 준비 중';
  return (
    <View style={styles.root} testID="playground-hub">
      <PlaygroundHeader title="" onBack={back} right={<AcornCount value={state.balance} testID="playground-balance" />} />
      <ScrollView contentContainerStyle={[styles.content, { paddingBottom: insets.bottom + 24 }]} showsVerticalScrollIndicator={false}>
        <TitleText size={38} header style={styles.title}>
          도토리 놀이터
        </TitleText>
        <View style={styles.pills}>
          <Ribbon>
            <Image source={PLAYGROUND_ART.acornBrown} style={styles.ribbonIcon} accessible={false} />
            <KText size={14} color={C.brown}>
              오늘 {state.earnedToday}개 받았어요
            </KText>
          </Ribbon>
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={`${translateText(leagueLabel)}, ${translateText('랭킹 보기')}`}
            onPress={() => session.open('rankings', 'LEAGUE')}
            style={styles.rankPill}
            hitSlop={{ top: 6, bottom: 6 }} // visual ~40dp tall; touch area 44dp+ (R22)
            testID="playground-league-chip"
          >
            <GradientFill colors={['#9FE3FF', '#3FA9F5']} radius={999} />
            <Image source={PLAYGROUND_ART.trophy} style={styles.rankIcon} accessible={false} />
            <KText size={14} color="#FFFFFF" style={styles.rankText}>
              {leagueLabel}
            </KText>
          </Pressable>
        </View>
        <WoodPanel style={styles.board}>
          <GameRow
            art={PLAYGROUND_ART.ticket}
            title="도토리 긁기 복권"
            subtitle="긁으면 바로 당첨!"
            status={state.tickets.unrevealed.length > 0 ? '이어서 긁기' : `남은 복권 ${tickets}장`}
            action="긁기"
            tone="orange"
            disabled={tickets === 0}
            onPress={() => session.open('scratch')}
            testID="playground-open-scratch"
          />
          <GameRow
            art={PLAYGROUND_ART.ten}
            title="도토리 텐"
            subtitle="합이 10이 되게 묶어 터트리기"
            status={state.ten.bestToday === null ? `오늘 ${playsLeft}판 남음` : `오늘 ${playsLeft}판 남음 · 최고 ${state.ten.bestToday}점`}
            action="시작"
            tone="green"
            disabled={playsLeft === 0 && !state.ten.activePlay}
            onPress={() => session.open('ten')}
            testID="playground-open-ten"
          />
          <GameRow
            art={PLAYGROUND_ART.cups}
            title="다람쥐 홀짝"
            subtitle="맞히면 도토리 2배"
            status={
              oddEvenClosed
                ? '오늘은 쉬어요'
                : state.oddEven.openChain
                  ? '더블업 이어하기'
                  : oddEvenBlocked === 'INSUFFICIENT_BALANCE'
                    ? '도토리가 부족해요'
                    : oddEvenBlocked
                      ? '오늘은 쉬어요'
                      : '5~20개 걸기'
            }
            action="도전"
            tone="blue"
            disabled={oddEvenClosed || oddEvenBlocked !== null}
            onPress={() => session.open('odd-even')}
            testID="playground-open-odd-even"
          />
          <View style={[styles.row, styles.locked]} accessible accessibilityLabel={translateText('여기 어디게? 사진 보고 장소 맞히기, 곧 열려요')}>
            <View style={styles.lockedTile}>
              <KText size={32} color={C.muted}>
                ?
              </KText>
            </View>
            <View style={styles.rowText}>
              <KText size={17} color="#C9A88A">
                여기 어디게?
              </KText>
              <KText size={13} regular color={C.muted}>
                사진 보고 장소 맞히기
              </KText>
            </View>
            <View style={styles.soon}>
              <KText size={13} color={C.muted}>
                🔒 곧 열려요
              </KText>
            </View>
          </View>
        </WoodPanel>
        <CreamCard style={styles.capCard}>
          <View style={styles.capHead}>
            <KText size={13} color={C.ink} style={styles.flex}>
              오늘 놀이터에서 받은 도토리
            </KText>
            <KText size={13} color={C.orangeDark}>
              {state.earnedToday}개
            </KText>
          </View>
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={translateText('확률·규칙 보기')}
            onPress={() => session.setRulesOpen(true)}
            style={styles.rulesLink}
            hitSlop={{ top: 8, bottom: 8 }} // visual 32dp tall; touch area 44dp+ (R22)
            testID="playground-open-rules"
          >
            <KText size={12} regular color={C.muted}>
              도토리는 사고팔 수 없어요 · 확률·규칙 보기 ›
            </KText>
          </Pressable>
        </CreamCard>
      </ScrollView>
    </View>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1 },
  flex: { flex: 1 },
  content: { paddingHorizontal: 14, gap: 12 },
  title: { alignSelf: 'center' },
  pills: { flexDirection: 'row', flexWrap: 'wrap', justifyContent: 'center', alignItems: 'center', gap: 8, marginBottom: 2 },
  ribbonIcon: { width: 18, height: 18 },
  rankPill: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 4,
    borderRadius: 999,
    borderWidth: 2,
    borderColor: C.blueDark,
    paddingLeft: 8,
    paddingRight: 14,
    paddingVertical: 6,
    overflow: 'hidden',
  },
  rankIcon: { width: 24, height: 24 },
  rankText: { textShadowColor: C.blueDark, textShadowOffset: { width: 0, height: 1.5 }, textShadowRadius: 0.5 },
  board: { gap: 10 },
  row: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 12,
    backgroundColor: C.rowDark,
    borderWidth: 2,
    borderColor: C.rowEdge,
    borderRadius: 20,
    padding: 10,
  },
  iconTile: {
    width: 84,
    height: 84,
    borderRadius: 18,
    backgroundColor: C.cream,
    alignItems: 'center',
    justifyContent: 'center',
    borderBottomWidth: 3,
    borderBottomColor: 'rgba(201,162,122,0.6)',
  },
  iconImage: { width: 80, height: 80 },
  rowText: { flex: 1, gap: 4 },
  status: { alignSelf: 'flex-start', backgroundColor: 'rgba(58,36,24,0.6)', borderRadius: 8, paddingHorizontal: 8, paddingVertical: 3 },
  locked: { backgroundColor: 'rgba(94,58,38,0.7)' },
  lockedTile: { width: 84, height: 64, borderRadius: 18, backgroundColor: C.rowEdge, alignItems: 'center', justifyContent: 'center' },
  soon: { backgroundColor: C.rowEdge, borderRadius: 999, paddingHorizontal: 12, paddingVertical: 10 },
  capCard: { gap: 8, borderRadius: 20, paddingVertical: 12 },
  capHead: { flexDirection: 'row', alignItems: 'center', gap: 6 },
  rulesLink: { minHeight: 32, justifyContent: 'center' },
});
