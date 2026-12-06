import { useCallback, useEffect, useRef, useState } from 'react';
import { AccessibilityInfo, Animated, Easing, Pressable, ScrollView, StyleSheet, View } from 'react-native';
import { Image } from 'expo-image';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import {
  ODD_EVEN_LOSS_LIMIT,
  ODD_EVEN_MAX_DOUBLE_UPS,
  ODD_EVEN_STAKES,
  type DoubleUpBlockedReason,
  type OddEvenClosedReason,
  type OddEvenGuess,
  type PlaygroundState,
} from '@pinpop/shared/acorn-playground';
import { useSquirrelReducedMotion } from '../../../components/ui';
import { PLAYGROUND_ART, PLAYGROUND_SQUIRREL, PLAYGROUND_UI } from '../assets';
import { BLOCKED_REASON_COPY, errorCopy } from '../model/copy';
import { stakeBlock } from '../model/odd-even-rules';
import { playHaptic } from '../model/haptics';
import type { PlaygroundSession } from '../model/session';
import { AcornCount, C, CandyButton, CaptionPill, CreamCard, GradientFill, KText, PlaygroundHeader, Ribbon, TitleText, Tray, WoodPanel } from './kit';
import { usePlaygroundBack } from './page-frame';
import { translateText } from '../../../components/ui/localization';

type Stake = (typeof ODD_EVEN_STAKES)[number];
type Chain = Readonly<{
  chainId: string;
  round: number;
  chainAmount: number;
  choiceExpiresAt: string | null;
  doubleUpAllowed: boolean;
  blockedReason: DoubleUpBlockedReason | null;
}>;
type Outcome = Readonly<{ outcome: 'WIN' | 'LOSE'; guess: OddEvenGuess; revealedCount: number; credited: number }>;
/** A double-up carries the chain it was sent from, so a rejection can fall back to that exact chain. */
type Pending = Readonly<{ requestId: string; body: { stake: Stake } | { chainId: string }; guess: OddEvenGuess; chain?: Chain }>;
type Phase =
  | Readonly<{ kind: 'choose' }>
  | Readonly<{ kind: 'rolling'; pending: Pending }>
  | Readonly<{ kind: 'unknown'; pending: Pending }>
  | Readonly<{ kind: 'won'; chain: Chain; outcome: Outcome }>
  | Readonly<{ kind: 'lost'; outcome: Outcome; closed: OddEvenClosedReason | null }>
  | Readonly<{ kind: 'resting'; reason: OddEvenClosedReason }>;

const GUESS_LABEL: Record<OddEvenGuess, string> = { ODD: '홀', EVEN: '짝' };

function initial(state: PlaygroundState): Phase {
  const chain = state.oddEven.openChain;
  if (chain)
    return {
      kind: 'won',
      chain,
      outcome: { outcome: 'WIN', guess: 'ODD', revealedCount: 0, credited: chain.chainAmount },
    };
  if (state.oddEven.status === 'CLOSED') return { kind: 'resting', reason: state.oddEven.closedReason ?? 'LOSS_STREAK' };
  return { kind: 'choose' };
}

function Cups({ rolling, reduced }: { rolling: boolean; reduced: boolean }) {
  const shake = useRef(new Animated.Value(0)).current;
  useEffect(() => {
    if (!rolling || reduced) {
      shake.setValue(0);
      return;
    }
    const loop = Animated.loop(
      Animated.sequence([
        Animated.timing(shake, { toValue: 1, duration: 110, easing: Easing.linear, useNativeDriver: true }),
        Animated.timing(shake, { toValue: -1, duration: 220, easing: Easing.linear, useNativeDriver: true }),
        Animated.timing(shake, { toValue: 0, duration: 110, easing: Easing.linear, useNativeDriver: true }),
      ]),
    );
    loop.start();
    return () => loop.stop();
  }, [rolling, reduced, shake]);
  return (
    <Animated.View
      style={{
        transform: [
          { rotate: shake.interpolate({ inputRange: [-1, 1], outputRange: ['-8deg', '8deg'] }) },
          { translateX: shake.interpolate({ inputRange: [-1, 1], outputRange: [-10, 10] }) },
        ],
      }}
    >
      <Image source={PLAYGROUND_ART.cups} style={styles.cups} accessible={false} />
    </Animated.View>
  );
}

function useCountdown(until: string | null): number | null {
  const [now, setNow] = useState(Date.now());
  useEffect(() => {
    if (!until) return;
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(timer);
  }, [until]);
  return until ? Math.max(0, Date.parse(until) - now) : null;
}

/** G4/G5/G7 squirrel odd-even: atomic server rounds, double-up up to 3 times, 2-minute window. */
export function OddEvenPage({ session, state }: { session: PlaygroundSession; state: PlaygroundState }) {
  const back = usePlaygroundBack();
  const insets = useSafeAreaInsets();
  const reduced = useSquirrelReducedMotion();
  const [phase, setPhase] = useState<Phase>(() => initial(state));
  const [stake, setStake] = useState<Stake>(10);
  const [balance, setBalance] = useState(state.balance);
  const [netToday, setNetToday] = useState(state.oddEven.netToday);
  const [message, setMessage] = useState<string | null>(null);
  const busy = useRef(false);
  const lossLeft = Math.max(0, ODD_EVEN_LOSS_LIMIT + Math.min(0, netToday));
  const blockFor = (value: number) => stakeBlock(state, value, balance, netToday);
  const stakeBlocked = blockFor(stake);
  const anyStake = ODD_EVEN_STAKES.some((value) => blockFor(value) === null);

  const send = useCallback(
    // Callers reserve `busy` before any await so two quick taps can never both submit.
    async (pending: Pending) => {
      busy.current = true;
      setMessage(null);
      setPhase({ kind: 'rolling', pending });
      const minimum = new Promise((resolve) => setTimeout(resolve, reduced ? 300 : 1100));
      const [result] = await Promise.all([
        session.client.oddEvenRound({ requestId: pending.requestId, guess: pending.guess, ...pending.body }, session.signal()),
        minimum,
      ]);
      busy.current = false;
      if (result.kind === 'stale') return;
      if (result.kind === 'ok') {
        const value = result.value;
        setBalance(value.balance);
        setNetToday(value.netToday);
        session.economyChanged();
        void session.refresh(false);
        const outcome: Outcome = { outcome: value.outcome, guess: pending.guess, revealedCount: value.revealedCount, credited: value.credited };
        playHaptic(value.outcome === 'WIN' ? 'win' : 'lose');
        AccessibilityInfo.announceForAccessibility(translateText(
          value.outcome === 'WIN'
            ? `${GUESS_LABEL[pending.guess]}! 맞혔어요. 숨긴 도토리는 ${value.revealedCount}개, ${value.chainAmount}개를 받았어요`
            : `아쉬워요. 숨긴 도토리는 ${value.revealedCount}개였어요`,
        ));
        if (value.outcome === 'WIN')
          setPhase({
            kind: 'won',
            outcome,
            chain: {
              chainId: value.chainId,
              round: value.round,
              chainAmount: value.chainAmount,
              choiceExpiresAt: value.choiceExpiresAt,
              doubleUpAllowed: value.doubleUpAllowed,
              blockedReason: value.blockedReason,
            },
          });
        else setPhase({ kind: 'lost', outcome, closed: value.closedReason });
        return;
      }
      if (session.markUnavailable(result)) return;
      if (result.kind === 'error' && result.error.kind === 'playground') {
        const error = result.error;
        if (error.code === 'DOUBLE_UP_UNAVAILABLE' && pending.chain) {
          const chain = pending.chain;
          setMessage(BLOCKED_REASON_COPY[error.blockedReason]);
          // The won chain is still credited and collectable: keep its real round and amount.
          setPhase((current) =>
            current.kind === 'rolling'
              ? {
                  kind: 'won',
                  outcome: { outcome: 'WIN', guess: pending.guess, revealedCount: 0, credited: 0 },
                  chain: { ...chain, doubleUpAllowed: false, blockedReason: error.blockedReason },
                }
              : current,
          );
          void session.refresh(false);
          return;
        }
        if (error.code === 'ODD_EVEN_CLOSED') {
          // Another session may have closed the day: show the server's current reason.
          const fresh = await session.refresh(false);
          setPhase({ kind: 'resting', reason: fresh?.oddEven.closedReason ?? state.oddEven.closedReason ?? 'LOSS_STREAK' });
          return;
        }
        setMessage(errorCopy(error.code));
        if (pending.chain) {
          // Rejected before the chain changed (e.g. ACTIVITY_SYNC_PENDING): keep it open and collectable.
          const chain = pending.chain;
          setPhase({ kind: 'won', outcome: { outcome: 'WIN', guess: pending.guess, revealedCount: 0, credited: 0 }, chain });
          return;
        }
        setPhase({ kind: 'choose' });
        return;
      }
      // Unknown outcome: offer a retry with the very same requestId (never automatic).
      setPhase({ kind: 'unknown', pending });
    },
    [reduced, session, state.oddEven.closedReason],
  );

  /** Reserves the page before awaiting a requestId; a failed id generation releases it again. */
  const reserveRequestId = async (): Promise<string | null> => {
    if (busy.current) return null;
    busy.current = true;
    try {
      return await session.client.newRequestId();
    } catch {
      busy.current = false;
      setMessage('잠시 문제가 있어요. 다시 시도해 주세요.');
      return null;
    }
  };
  const play = async (guess: OddEvenGuess) => {
    const requestId = await reserveRequestId();
    if (requestId) send({ requestId, body: { stake }, guess });
  };
  const doubleUp = async (chain: Chain, guess: OddEvenGuess) => {
    const requestId = await reserveRequestId();
    if (requestId) send({ requestId, body: { chainId: chain.chainId }, guess, chain });
  };
  // One requestId per chain so a retried collect replays the same receipt.
  const collectRequest = useRef<{ chainId: string; requestId: string } | null>(null);
  const collect = async (chain: Chain) => {
    if (collectRequest.current?.chainId !== chain.chainId) {
      const requestId = await reserveRequestId();
      if (!requestId) return;
      collectRequest.current = { chainId: chain.chainId, requestId };
    } else if (busy.current) return;
    else busy.current = true;
    const result = await session.client.collect(chain.chainId, collectRequest.current.requestId, session.signal());
    busy.current = false;
    if (result.kind === 'stale') return;
    if (result.kind === 'ok') setBalance(result.value.balance);
    const fresh = await session.refresh(false);
    if (result.kind !== 'ok') {
      // Not confirmed (unknown, or a rejection such as ACTIVITY_SYNC_PENDING): stay on this chain while the
      // server still has it open, so neither collect nor double-up is lost. A retry reuses the requestId.
      const open = fresh?.oddEven.openChain;
      const definite = result.kind === 'error' && result.error.kind === 'playground';
      // Without a successful read-back the chain's status is unknown: keep it until one confirms it closed.
      if (!fresh || open?.chainId === chain.chainId) {
        setMessage(definite ? errorCopy(result.error.code) : '받기를 확인하지 못했어요. 다시 눌러 주세요.');
        if (open) setPhase((current) => (current.kind === 'won' ? { ...current, chain: open } : current));
        return;
      }
    }
    collectRequest.current = null;
    const latest = fresh ?? state;
    setPhase(latest.oddEven.status === 'CLOSED' ? { kind: 'resting', reason: latest.oddEven.closedReason ?? 'LOSS_STREAK' } : { kind: 'choose' });
  };

  const remaining = useCountdown(phase.kind === 'won' ? phase.chain.choiceExpiresAt : null);
  useEffect(() => {
    // The 2-minute window closed: the chain ended automatically (already paid).
    if (phase.kind === 'won' && remaining === 0) {
      setMessage('더블업 시간이 지나 받은 도토리로 끝냈어요.');
      void session.refresh(false);
      setPhase({ kind: 'choose' });
    }
  }, [remaining, phase.kind, session]);

  if (phase.kind === 'resting' || (phase.kind === 'lost' && phase.closed))
    return (
      <RestScreen
        reason={phase.kind === 'resting' ? phase.reason : phase.closed!}
        onHub={back}
        onVillage={() => session.leave()}
      />
    );

  if (phase.kind === 'won') {
    const { chain, outcome } = phase;
    const doubleUps = chain.round - 1;
    const canDouble = chain.doubleUpAllowed && doubleUps < ODD_EVEN_MAX_DOUBLE_UPS && remaining !== 0;
    return (
      <View style={styles.root} testID="odd-even-win">
        <PlaygroundHeader title="" onBack={back} right={<AcornCount value={balance} />} />
        <ScrollView contentContainerStyle={[styles.body, styles.winBody, { paddingBottom: insets.bottom + 16 }]} showsVerticalScrollIndicator={false}>
          <View style={styles.winCard}>
            <Image source={PLAYGROUND_SQUIRREL} style={styles.resultSquirrel} accessible={false} />
            <TitleText size={48} color={C.blue} header>
              {outcome.revealedCount > 0 ? `${GUESS_LABEL[outcome.guess]}!` : '이어서 해요'}
            </TitleText>
            {outcome.revealedCount > 0 ? (
              <>
                <View style={styles.acornRow} accessible={false}>
                  {Array.from({ length: Math.min(outcome.revealedCount, 10) }, (_, index) => (
                    <Image key={index} source={PLAYGROUND_ART.acornGolden} style={styles.acornSmall} />
                  ))}
                </View>
                <KText size={14} color={C.brown} center>
                  다람쥐가 숨긴 도토리는 {outcome.revealedCount}개였어요
                </KText>
              </>
            ) : null}
            <View style={styles.gain}>
              <Image source={PLAYGROUND_ART.acornBrown} style={styles.gainIcon} accessible={false} />
              <KText size={44} color={C.orange}>{`+${chain.chainAmount}`}</KText>
            </View>
            <View style={styles.dots} accessible accessibilityLabel={translateText(`더블업 ${doubleUps}번 했어요, 최대 ${ODD_EVEN_MAX_DOUBLE_UPS}번`)}>
              <KText size={12} color={C.muted}>
                더블업
              </KText>
              {Array.from({ length: ODD_EVEN_MAX_DOUBLE_UPS }, (_, index) => (
                <View key={index} style={[styles.dot, index < doubleUps ? styles.dotOn : null]} />
              ))}
            </View>
            {remaining !== null ? (
              <KText size={12} regular color={C.muted}>
                {Math.ceil(remaining / 1000)}초 뒤 자동으로 끝나요
              </KText>
            ) : null}
          </View>
          {message ? (
            <CaptionPill>
              <KText size={13} color="#FFFFFF" center>
                {message}
              </KText>
            </CaptionPill>
          ) : null}
          <CandyButton label={`${chain.chainAmount}개 받고 끝내기`} tone="green" onPress={() => void collect(chain)} testID="odd-even-collect" />
          {canDouble ? (
            <View style={styles.doubleRow}>
              <CandyButton style={styles.flex} label="더블업! 홀" sub={`${chain.chainAmount * 2}개 도전`} tone="coral" onPress={() => void doubleUp(chain, 'ODD')} testID="odd-even-double-odd" />
              <CandyButton style={styles.flex} label="더블업! 짝" sub={`${chain.chainAmount * 2}개 도전`} tone="orange" onPress={() => void doubleUp(chain, 'EVEN')} testID="odd-even-double-even" />
            </View>
          ) : chain.blockedReason ? (
            <CaptionPill testID="odd-even-blocked">
              <KText size={12} color="#FFFFFF" center>
                {BLOCKED_REASON_COPY[chain.blockedReason]} 더블업은 할 수 없어요.
              </KText>
            </CaptionPill>
          ) : null}
          {canDouble ? (
            <CaptionPill>
              <KText size={12} color="#FFFFFF" center>
                더블업에서 틀리면 이번에 딴 {chain.chainAmount}개를 잃어요
              </KText>
            </CaptionPill>
          ) : null}
        </ScrollView>
      </View>
    );
  }

  const rolling = phase.kind === 'rolling';
  return (
    <View style={styles.root} testID="odd-even-choose">
      <PlaygroundHeader title="다람쥐 홀짝" onBack={back} right={<AcornCount value={balance} />} />
      <ScrollView contentContainerStyle={[styles.body, { paddingBottom: insets.bottom + 16 }]} showsVerticalScrollIndicator={false}>
        <WoodPanel style={styles.stage}>
          <Tray style={styles.table}>
            <Image source={PLAYGROUND_UI.cupShadow} style={styles.cupShadow} accessible={false} />
            <View style={styles.cupsSlot}>
              <Cups rolling={rolling} reduced={reduced} />
            </View>
            <Image source={PLAYGROUND_UI.dealer} style={styles.dealer} accessible={false} />
            <View style={styles.speech}>
              <KText size={14} color={C.brown}>
                {rolling ? '섞는 중…' : '몇 개 숨겼게~?'}
              </KText>
            </View>
            {phase.kind === 'lost' ? (
              <View style={styles.lostPill} accessibilityLiveRegion="polite">
                <KText size={14} color="#FFFFFF" center>
                  아쉬워요! 숨긴 도토리는 {phase.outcome.revealedCount}개였어요
                </KText>
              </View>
            ) : null}
          </Tray>
        </WoodPanel>
        <Ribbon style={styles.question}>
          <KText size={19} color={C.brown}>
            숨긴 도토리는 홀? 짝?
          </KText>
        </Ribbon>
        <CreamCard style={styles.betCard}>
          <View style={styles.betHead}>
            <KText size={15} color={C.ink} style={styles.flex}>
              걸 도토리
            </KText>
            <KText size={12} regular color={C.muted}>
              오늘 {lossLeft}개 더 걸 수 있어요
            </KText>
          </View>
          <View style={styles.stakes}>
            {ODD_EVEN_STAKES.map((value) => {
              const selected = stake === value;
              const blocked = rolling || blockFor(value) !== null;
              return (
                <Pressable
                  key={value}
                  accessibilityRole="button"
                  accessibilityLabel={translateText(`도토리 ${value}개 걸기`)}
                  accessibilityState={{ selected, disabled: blocked }}
                  disabled={blocked}
                  onPress={() => setStake(value)}
                  style={[styles.stake, selected ? styles.stakeOn : null, blocked ? styles.dimmed : null]}
                  testID={`odd-even-stake-${value}`}
                >
                  {selected ? <GradientFill colors={['#FFD45E', '#FFA51F']} radius={999} /> : null}
                  <Image source={PLAYGROUND_ART.acornBrown} style={styles.stakeIcon} accessible={false} />
                  <KText size={16} color={selected ? '#5E3A0A' : C.brown}>
                    {value}개
                  </KText>
                </Pressable>
              );
            })}
          </View>
        </CreamCard>
        {message || (stakeBlocked && !rolling) ? (
          <CaptionPill testID="odd-even-stake-blocked">
            <KText size={13} color="#FFFFFF" center>
              {message ??
                (anyStake
                  ? `이 판돈은 걸 수 없어요. ${BLOCKED_REASON_COPY[stakeBlocked!]}`
                  : `오늘은 더 걸 수 없어요. ${BLOCKED_REASON_COPY[stakeBlocked!]}`)}
            </KText>
          </CaptionPill>
        ) : null}
        {phase.kind === 'unknown' ? (
          <CandyButton
            label="결과 다시 확인하기"
            sub="같은 판으로 다시 보내요. 도토리는 한 번만 움직여요"
            tone="green"
            onPress={() => {
              if (busy.current) return;
              busy.current = true;
              void send(phase.pending);
            }}
            testID="odd-even-retry"
          />
        ) : (
          <View style={styles.guessRow}>
            <CandyButton size="pick" style={styles.flex} label="홀" sub="1·3·5·7·9개" tone="coral" disabled={rolling || stakeBlocked !== null} onPress={() => void play('ODD')} testID="odd-even-odd" />
            <CandyButton size="pick" style={styles.flex} label="짝" sub="2·4·6·8·10개" tone="blue" disabled={rolling || stakeBlocked !== null} onPress={() => void play('EVEN')} testID="odd-even-even" />
          </View>
        )}
        <CaptionPill>
          <KText size={12} color="#FFFFFF">
            맞히면 2배 · 승률 49% · 더블업은 3번까지
          </KText>
        </CaptionPill>
      </ScrollView>
    </View>
  );
}

function RestScreen({ reason, onHub, onVillage }: { reason: OddEvenClosedReason; onHub: () => void; onVillage: () => void }) {
  const insets = useSafeAreaInsets();
  useEffect(() => {
    AccessibilityInfo.announceForAccessibility(translateText('오늘 홀짝은 여기까지예요'));
  }, []);
  return (
    <View style={styles.root} testID="odd-even-rest">
      <View style={[styles.restBody, { paddingTop: insets.top + 40, paddingBottom: insets.bottom + 20 }]}>
        <CreamCard style={styles.restCard}>
          <Image source={PLAYGROUND_UI.dealer} style={styles.restSquirrel} accessible={false} />
          <TitleText size={30} color={C.ink} header>
            오늘은 여기까지!
          </TitleText>
          <KText size={14} regular color={C.brown} center>
            {reason === 'LOSS_STREAK' ? '홀짝에서 3번 연속 아쉬웠어요.' : `오늘 잃을 수 있는 도토리 ${ODD_EVEN_LOSS_LIMIT}개를 다 썼어요.`}
            {'\n'}잠깐 쉬고 내일 다시 놀러 와요.
          </KText>
          <View style={styles.restTomorrow}>
            <KText size={13} color={C.orangeDark}>
              내일 다시 받을 수 있어요
            </KText>
            <View style={styles.restChips}>
              {['복권 1장', '도토리 텐 3판', '홀짝'].map((label) => (
                <View key={label} style={styles.restChip}>
                  <KText size={12} color={C.ink}>
                    {label}
                  </KText>
                </View>
              ))}
            </View>
          </View>
        </CreamCard>
        <CandyButton label="놀이터로 돌아가기" tone="green" onPress={onHub} testID="odd-even-rest-hub" />
        <CandyButton label="마을로 돌아가기" tone="cream" onPress={onVillage} testID="odd-even-rest-village" />
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1 },
  body: { paddingHorizontal: 24, gap: 14 },
  flex: { flex: 1 },
  dimmed: { opacity: 0.45 },
  stage: { marginHorizontal: -10, padding: 6, height: 330 },
  table: { flex: 1 },
  cupShadow: { position: 'absolute', left: 60, top: 214, width: 250, height: 70 },
  cupsSlot: { position: 'absolute', left: 96, top: 40, width: 230, height: 230 },
  cups: { width: 230, height: 230 },
  dealer: { position: 'absolute', left: 6, top: 150, width: 132, height: 132 },
  speech: {
    position: 'absolute',
    left: 14,
    top: 24,
    backgroundColor: '#FFFFFF',
    borderWidth: 2,
    borderColor: C.brown,
    borderRadius: 16,
    paddingHorizontal: 12,
    paddingVertical: 8,
  },
  lostPill: { position: 'absolute', left: 150, right: 14, top: 22, backgroundColor: 'rgba(58,36,24,0.88)', borderRadius: 14, paddingVertical: 8, paddingHorizontal: 10 },
  question: { alignSelf: 'center', marginTop: -36, paddingHorizontal: 20, paddingVertical: 10 },
  betCard: { gap: 12 },
  betHead: { flexDirection: 'row', alignItems: 'center', gap: 6 },
  stakes: { flexDirection: 'row', gap: 10 },
  stake: {
    flex: 1,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 6,
    minHeight: 46,
    borderRadius: 999,
    backgroundColor: C.paper,
    borderWidth: 1.5,
    borderColor: C.line,
    overflow: 'hidden',
  },
  stakeOn: { borderWidth: 2.5, borderColor: C.orangeDark },
  stakeIcon: { width: 22, height: 22 },
  guessRow: { flexDirection: 'row', gap: 12 },
  winBody: { flexGrow: 1, justifyContent: 'center' },
  winCard: {
    alignItems: 'center',
    gap: 8,
    paddingTop: 28,
    paddingBottom: 18,
    paddingHorizontal: 16,
    marginTop: 40,
    backgroundColor: '#FFFFFF',
    borderRadius: 26,
    borderWidth: 3,
    borderColor: C.woodDark,
  },
  resultSquirrel: { position: 'absolute', right: -10, top: -60, width: 104, height: 104 },
  acornRow: { flexDirection: 'row', flexWrap: 'wrap', justifyContent: 'center', gap: 2 },
  acornSmall: { width: 44, height: 44 },
  gain: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  gainIcon: { width: 36, height: 36 },
  dots: { flexDirection: 'row', alignItems: 'center', gap: 6 },
  dot: { width: 10, height: 10, borderRadius: 5, backgroundColor: C.line },
  dotOn: { backgroundColor: C.orange },
  doubleRow: { flexDirection: 'row', gap: 12 },
  restBody: { flex: 1, paddingHorizontal: 24, justifyContent: 'center', gap: 14 },
  restCard: { alignItems: 'center', gap: 10, borderRadius: 26, borderWidth: 3, borderColor: C.woodDark },
  restSquirrel: { width: 150, height: 150 },
  restTomorrow: { alignSelf: 'stretch', backgroundColor: '#FBF0DC', borderRadius: 14, padding: 12, gap: 8 },
  restChips: { flexDirection: 'row', gap: 6, flexWrap: 'wrap' },
  restChip: { backgroundColor: '#FFFFFF', borderRadius: 14, paddingHorizontal: 10, paddingVertical: 4, borderWidth: 1, borderColor: C.line },
});
