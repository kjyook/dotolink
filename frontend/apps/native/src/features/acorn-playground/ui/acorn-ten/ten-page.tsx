import { useCallback, useEffect, useRef, useState } from 'react';
import { AccessibilityInfo, AppState, StyleSheet, View, useWindowDimensions } from 'react-native';
import { Image } from 'expo-image';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import {
  ACORN_TEN_COLUMNS,
  ACORN_TEN_ROUND_MS,
  ACORN_TEN_ROWS,
  ACORN_TEN_TARGET_SUM,
  rectangleTotals,
  AcornTenSession,
  type AcornTenRect,
  type PlaygroundState,
  type TenFinishResult,
  type TenStartResult,
} from '@pinpop/shared/acorn-playground';
import { Text, useSquirrelReducedMotion } from '../../../../components/ui';
import { PLAYGROUND_ART, PLAYGROUND_SQUIRREL } from '../../assets';
import { errorCopy } from '../../model/copy';
import { playHaptic } from '../../model/haptics';
import type { PlaygroundSession } from '../../model/session';
import { C, CandyButton, CaptionPill, Chip, CreamCard, GradientFill, KText, PlaygroundHeader, PlaygroundNotice, TitleText } from '../kit';
import { AcornTenBoard, type BoardPop } from './board';
import { usePlaygroundBack } from '../page-frame';
import { translateText } from '../../../../components/ui/localization';

type Playing = Readonly<{
  start: TenStartResult;
  game: AcornTenSession;
  /** Server clock minus local clock, anchored on the start reply. */
  offsetMs: number;
  finishRequestId: string;
}>;
type Phase =
  | Readonly<{ kind: 'intro'; message?: string }>
  | Readonly<{ kind: 'starting' }>
  | Readonly<{ kind: 'playing'; play: Playing }>
  | Readonly<{ kind: 'finishing'; play: Playing; unknown: boolean; durable?: boolean }>
  | Readonly<{ kind: 'result'; result: TenFinishResult; previousBest: number | null; biggest: number; acorns: number }>;

const HINT_AFTER_MS = 10_000;

/** Smallest valid rectangle (fewest cells, then top-left first) for the stuck-player hint. */
function findHint(cells: readonly number[]): AcornTenRect | null {
  let best: AcornTenRect | null = null;
  let bestArea = Number.POSITIVE_INFINITY;
  for (let r0 = 0; r0 < ACORN_TEN_ROWS; r0 += 1)
    for (let c0 = 0; c0 < ACORN_TEN_COLUMNS; c0 += 1)
      for (let r1 = r0; r1 < ACORN_TEN_ROWS; r1 += 1)
        for (let c1 = c0; c1 < ACORN_TEN_COLUMNS; c1 += 1) {
          const area = (r1 - r0 + 1) * (c1 - c0 + 1);
          if (area >= bestArea) continue;
          const totals = rectangleTotals(cells, { c0, r0, c1, r1 });
          if (totals.acorns > 0 && totals.sum === ACORN_TEN_TARGET_SUM) {
            best = { c0, r0, c1, r1 };
            bestArea = area;
          }
        }
  return best;
}

const formatClock = (ms: number) => {
  const total = Math.max(0, Math.ceil(ms / 1000));
  return `${Math.floor(total / 60)}:${String(total % 60).padStart(2, '0')}`;
};

/** G3/G3b/G8 Acorn Ten: server-anchored 120 s round, live board, crash-safe single slot and result. */
export function AcornTenPage({ session, state }: { session: PlaygroundSession; state: PlaygroundState }) {
  const goBack = usePlaygroundBack();
  const insets = useSafeAreaInsets();
  const { width } = useWindowDimensions();
  const reduced = useSquirrelReducedMotion();
  const [phase, setPhase] = useState<Phase>({ kind: 'intro' });
  const [, setTick] = useState(0);
  const [pops, setPops] = useState<readonly BoardPop[]>([]);
  const [banner, setBanner] = useState<string | null>(null);
  const [hint, setHint] = useState<AcornTenRect | null>(null);
  /** Last pop, new board or round start: 10 s without progress shows a hint. */
  const lastProgress = useRef(0);
  const popId = useRef(0);
  const stats = useRef({ biggest: 0, acorns: 0 });
  const phaseRef = useRef(phase);
  phaseRef.current = phase;
  const previousBest = useRef<number | null>(state.ten.bestToday);
  const announcedTen = useRef(false);
  const playsLeft = Math.max(0, state.ten.limit - state.ten.playsUsed);
  // A start with an unknown outcome may hold today's last play: its same-requestId replay stays available.
  const resumable = session.hasPendingTenStart;

  const finish = useCallback(
    async (play: Playing) => {
      setPhase({ kind: 'finishing', play, unknown: false });
      // Crash recovery only covers moves that reached storage; remember whether these did.
      const durable = await session.slots.save({
        playId: play.start.playId,
        finishRequestId: play.finishRequestId,
        startedAt: play.start.startedAt,
        finishDeadline: play.start.finishDeadline,
        moves: play.game.moves,
      });
      const result = await session.client.finishTen(play.start.playId, play.finishRequestId, play.game.moves, session.signal());
      if (result.kind === 'stale') return;
      if (result.kind === 'ok') {
        await session.slots.clear();
        session.setTenLive(false);
        session.economyChanged();
        void session.refresh(false);
        playHaptic(result.value.reward > 0 ? 'win' : 'pop');
        const baseline = previousBest.current;
        // The next round compares against today's best including this one.
        previousBest.current = result.value.dailyBest;
        AccessibilityInfo.announceForAccessibility(translateText(`시간 끝. ${result.value.score}점, 도토리 ${result.value.reward}개`));
        setPhase({
          kind: 'result',
          result: result.value,
          previousBest: baseline,
          biggest: stats.current.biggest,
          acorns: stats.current.acorns,
        });
        return;
      }
      if (session.markUnavailable(result)) return;
      // A retryable rejection (ACTIVITY_SYNC_PENDING) leaves the play active: keep the slot and requestId.
      if (result.kind === 'error' && result.error.kind === 'playground' && !result.error.retryable) {
        await session.slots.clear();
        session.setTenLive(false);
        void session.refresh(false);
        if (result.error.code === 'PLAY_ALREADY_FINALIZED') {
          const done = result.error.play;
          const baseline = previousBest.current;
          previousBest.current = done.dailyBest;
          setPhase({
            kind: 'result',
            result: { playId: done.playId, score: done.score, boardsCleared: 0, truncatedAt: null, reward: done.reward,
              rewardBlocked: null, dailyBest: done.dailyBest, balance: state.balance, earnedToday: state.earnedToday },
            previousBest: baseline,
            biggest: stats.current.biggest,
            acorns: stats.current.acorns,
          });
        } else setPhase({ kind: 'intro', message: errorCopy(result.error.code) });
        return;
      }
      // Outcome unknown: keep the slot and the same requestId; the user retries (no auto retry).
      setPhase({ kind: 'finishing', play, unknown: true, durable });
    },
    [session, state.balance, state.earnedToday],
  );
  const finishRef = useRef(finish);
  finishRef.current = finish;

  const start = useCallback(async () => {
    if (phaseRef.current.kind !== 'intro') return;
    setPhase({ kind: 'starting' });
    // R21: an unknown start is retried with the same requestIds, so a play the server already created is replayed.
    const ids = await session.tenStartIds();
    if (!ids) {
      setPhase({
        kind: 'intro',
        message: session.hasPendingTenStart
          ? '이전에 시작한 판을 확인하지 못했어요. 다시 시도해 주세요.'
          : '잠시 문제가 있어요. 다시 시도해 주세요.',
      });
      return;
    }
    session.setTenLive(true);
    const result = await session.client.startTen(ids.requestId, session.signal());
    if (result.kind === 'stale') return;
    const definite = result.kind === 'ok' || (result.kind === 'error' && !result.error.retryable);
    // A refusal settles now; a started play keeps the pending marker until its slot is durable.
    if (result.kind === 'error' && !result.error.retryable) session.settleTenStart();
    if (result.kind !== 'ok') {
      session.setTenLive(false);
      if (session.markUnavailable(result)) return;
      if (result.kind === 'error' && result.error.kind === 'playground' && result.error.code === 'PLAY_IN_PROGRESS') {
        setPhase({ kind: 'intro', message: '진행 중이던 판을 정리했어요. 다시 시작해 주세요.' });
        const fresh = await session.refresh(false);
        if (fresh) await session.recover(fresh);
        return;
      }
      setPhase({
        kind: 'intro',
        message:
          result.kind === 'error' && result.error.kind === 'playground'
            ? errorCopy(result.error.code)
            : definite
              ? '연결이 불안정해요. 다시 시도해 주세요.'
              : '연결이 불안정해요. 다시 시작하면 같은 판으로 이어가요.',
      });
      void session.refresh(false);
      return;
    }
    const play: Playing = {
      start: result.value,
      game: new AcornTenSession(result.value.seed),
      offsetMs: Date.parse(result.value.startedAt) - Date.now(),
      finishRequestId: ids.finishRequestId,
    };
    stats.current = { biggest: 0, acorns: 0 };
    announcedTen.current = false;
    lastProgress.current = Date.now();
    setHint(null);
    setPops([]);
    session.economyChanged();
    const slot = {
      playId: play.start.playId,
      finishRequestId: play.finishRequestId,
      startedAt: play.start.startedAt,
      finishDeadline: play.start.finishDeadline,
      moves: [],
    };
    let durable = false;
    for (let attempt = 0; attempt < 3 && !durable; attempt += 1) durable = await session.slots.save(slot);
    if (durable) session.settleTenStart();
    else {
      // Without a durable slot a kill would lose the score: close the fresh play before any move.
      const closed = await session.client.finishTen(play.start.playId, play.finishRequestId, [], session.signal());
      if (closed.kind === 'ok' || (closed.kind === 'error' && !closed.error.retryable)) session.settleTenStart();
      session.setTenLive(false);
      setPhase({ kind: 'intro', message: '기기에 판을 저장하지 못해 시작하지 못했어요. 저장 공간을 확인해 주세요.' });
      void session.refresh(false);
      return;
    }
    AccessibilityInfo.announceForAccessibility(translateText('도토리 텐 시작. 2분 동안 합이 10이 되게 묶어요. 화면 낭독만으로는 끝까지 플레이하기 어려워요.'));
    setPhase({ kind: 'playing', play });
  }, [session]);

  // Server-anchored clock: keeps running in the background; only effects pause.
  const remainingMs =
    phase.kind === 'playing'
      ? Date.parse(phase.play.start.endsAt) - (Date.now() + phase.play.offsetMs)
      : ACORN_TEN_ROUND_MS;
  useEffect(() => {
    if (phase.kind !== 'playing') return;
    const timer = setInterval(() => setTick((tick) => tick + 1), 250);
    return () => clearInterval(timer);
  }, [phase.kind]);
  useEffect(() => {
    if (phase.kind !== 'playing') return;
    if (remainingMs <= 0) void finish(phase.play);
    else if (remainingMs <= 10_000 && !announcedTen.current) {
      announcedTen.current = true;
      AccessibilityInfo.announceForAccessibility(translateText('10초 남았어요'));
    }
    if (remainingMs > 0 && hint === null && Date.now() - lastProgress.current >= HINT_AFTER_MS) {
      const found = findHint(phase.play.game.cells);
      if (found) {
        setHint(found);
        AccessibilityInfo.announceForAccessibility(translateText('힌트: 흔들리는 도토리를 한 번에 묶어 보세요'));
      }
    }
  });
  useEffect(() => {
    const subscription = AppState.addEventListener('change', (next) => {
      const current = phaseRef.current;
      if (next === 'active' && current.kind === 'playing') setTick((tick) => tick + 1);
      // R9: an unknown finish is resubmitted (same requestId and moves) when the app returns to the foreground.
      if (next === 'active' && current.kind === 'finishing' && current.unknown) void finishRef.current(current.play);
    });
    return () => subscription.remove();
  }, []);
  // Leaving mid-round hands the slot to hub recovery (same requestId, inside the deadline).
  useEffect(
    () => () => {
      session.setTenLive(false);
    },
    [session],
  );

  const onSelect = useCallback(
    (rect: AcornTenRect) => {
      const current = phaseRef.current;
      if (current.kind !== 'playing') return;
      const { play } = current;
      const t = Math.max(0, Math.min(ACORN_TEN_ROUND_MS, Math.floor(Date.now() + play.offsetMs - Date.parse(play.start.startedAt))));
      const outcome = play.game.apply(rect, t);
      if (outcome.kind !== 'POPPED') return;
      lastProgress.current = Date.now();
      setHint(null);
      playHaptic('pop');
      stats.current.biggest = Math.max(stats.current.biggest, outcome.acorns);
      stats.current.acorns += outcome.acorns;
      const id = ++popId.current;
      setPops((list) => [...list.slice(-3), { id, rect, acorns: outcome.acorns }]);
      setTimeout(() => setPops((list) => list.filter((pop) => pop.id !== id)), 900);
      // Every write carries all moves so far; a rejected write is retried once at once with the latest moves.
      const persist = () =>
        session.slots.save({
          playId: play.start.playId,
          finishRequestId: play.finishRequestId,
          startedAt: play.start.startedAt,
          finishDeadline: play.start.finishDeadline,
          moves: play.game.moves,
        });
      void persist()
        .then((ok) => (ok ? true : persist()))
        .then((ok) => {
          // Storage keeps rejecting: end the round now with every move so far, so a kill cannot lose them.
          const now = phaseRef.current;
          if (!ok && now.kind === 'playing' && now.play === play) void finish(play);
        });
      if (outcome.boardChanged) {
        const board = play.game.boardIndex + 1;
        const text = outcome.boardChanged === 'CLEARED' ? `판 클리어! +10 · 판 ${board}` : `더 묶을 수 있는 게 없어요 · 새 판! 판 ${board}`;
        setBanner(text);
        setTimeout(() => setBanner(null), reduced ? 900 : 1400);
        AccessibilityInfo.announceForAccessibility(`${translateText(text)}. ${translateText(`점수 ${play.game.score}점`)}`);
      } else AccessibilityInfo.announceForAccessibility(translateText(`${outcome.acorns}개 터짐, 점수 ${play.game.score}점`));
      setTick((tick) => tick + 1);
    },
    [session, reduced, finish],
  );

  const back = goBack;
  if (phase.kind === 'result')
    return (
      <TenResult
        phase={phase}
        playsLeft={playsLeft}
        onAgain={() => setPhase({ kind: 'intro' })}
        onLeague={() => session.open('rankings', 'LEAGUE')}
        onBack={back}
      />
    );
  if (phase.kind === 'finishing')
    return (
      <View style={styles.root}>
        <PlaygroundHeader title="도토리 텐" onBack={back} />
        <PlaygroundNotice
          title={phase.unknown ? '결과를 받지 못했어요' : '점수를 세는 중이에요'}
          body={
            phase.unknown
              ? phase.durable === false
                ? '기기에 저장하지 못했어요. 앱을 닫지 말고 다시 보내 주세요. 점수는 한 번만 기록돼요.'
                : '같은 판으로 다시 보내요. 점수는 한 번만 기록돼요.'
              : undefined
          }
          actions={phase.unknown ? <CandyButton label="다시 보내기" tone="green" onPress={() => void finish(phase.play)} testID="ten-retry-finish" /> : null}
        />
      </View>
    );
  if (phase.kind !== 'playing')
    return (
      <View style={styles.root} testID="acorn-ten-intro">
        <PlaygroundHeader title="도토리 텐" onBack={back} />
        <View style={[styles.intro, { paddingBottom: insets.bottom + 24 }]}>
          <CreamCard style={styles.introCard}>
            <Image source={PLAYGROUND_ART.ten} style={styles.introArt} accessible={false} />
            <KText size={24} color={C.ink} center header>
              합이 10이 되게 묶어요
            </KText>
            <KText size={15} regular color={C.brown} center style={styles.introBody}>
              {'손가락으로 사각형을 그려\n숫자 합이 10이 되면 터져요.\n\n도토리 1개에 1점,\n판을 다 비우면 +10점!\n\n2분 동안 쉬지 않고 진행돼요.'}
            </KText>
            <KText size={12} regular color={C.muted} center>
              화면 낭독만으로는 끝까지 플레이하기 어려워요.
            </KText>
            <View style={styles.introChips}>
              <Chip label={`오늘 ${playsLeft}판 남음`} tone="cream" />
              {state.ten.bestToday !== null ? <Chip label={`오늘 최고 ${state.ten.bestToday}점`} tone="gold" /> : null}
            </View>
            {phase.kind === 'intro' && phase.message ? <Text style={styles.message}>{phase.message}</Text> : null}
          </CreamCard>
          <CandyButton
            label={
              phase.kind === 'starting'
                ? '준비 중…'
                : playsLeft > 0
                  ? `시작 · 오늘 ${playsLeft}판 남음`
                  : resumable
                    ? '이어서 시작'
                    : '오늘은 다 했어요'
            }
            tone="green"
            disabled={phase.kind === 'starting' || (playsLeft === 0 && !resumable)}
            onPress={() => void start()}
            testID="ten-start"
            style={styles.stretch}
          />
        </View>
      </View>
    );
  const { play } = phase;
  const urgent = remainingMs <= 10_000;
  const boardWidth = Math.min(width - 18, 420);
  return (
    <View style={styles.root} testID="acorn-ten-play">
      <PlaygroundHeader
        title="도토리 텐"
        onBack={back}
        right={
          <View
            style={[styles.timer, urgent ? styles.timerUrgent : null]}
            accessible
            accessibilityLabel={translateText(`남은 시간 ${Math.ceil(Math.max(0, remainingMs) / 1000)}초`)}
            testID="ten-timer"
          >
            <KText size={14} regular color={urgent ? C.danger : C.brown}>
              ⏱
            </KText>
            <KText size={17} color={urgent ? C.danger : C.brown}>
              {formatClock(remainingMs)}
            </KText>
          </View>
        }
      />
      <View style={styles.stats}>
        <View style={styles.score} accessible accessibilityLabel={translateText(`점수 ${play.game.score}점`)} accessibilityLiveRegion="polite">
          <KText size={13} color="#FFE9B8">
            점수
          </KText>
          <KText size={18} color="#FFFFFF">
            {play.game.score}
          </KText>
        </View>
        <View style={styles.statPill}>
          <KText size={12} color={C.muted}>
            최고
          </KText>
          <KText size={14} color={C.brown}>
            {Math.max(state.ten.bestToday ?? 0, play.game.score)}
          </KText>
        </View>
        <View style={styles.statPill}>
          <KText size={12} color={C.muted}>
            판
          </KText>
          <KText size={14} color={C.brown}>
            {play.game.boardIndex + 1}
          </KText>
        </View>
        {state.league?.rank ? (
          <View style={styles.rankPill}>
            <KText size={12} regular color="#000000">
              🏆
            </KText>
            <KText size={12} color={C.brown}>
              이번 주 {state.league.rank}위
            </KText>
          </View>
        ) : null}
      </View>
      <View style={styles.progress}>
        <View style={[styles.progressFill, { width: `${(Math.max(0, remainingMs) / ACORN_TEN_ROUND_MS) * 100}%` }]}>
          <GradientFill colors={urgent ? ['#FF8A80', '#D9534F'] : ['#7BE09F', '#2FAE63']} radius={6} />
        </View>
      </View>
      <View style={styles.boardWrap}>
        <AcornTenBoard
          cells={play.game.cells}
          boardIndex={play.game.boardIndex}
          width={boardWidth}
          enabled={remainingMs > 0}
          reduced={reduced}
          pops={pops}
          hint={hint}
          onSelect={onSelect}
        />
        {banner ? (
          <View pointerEvents="none" style={styles.bannerWrap}>
            <View style={styles.banner}>
              <TitleText size={34}>새 판!</TitleText>
              <Text style={styles.bannerText}>{banner}</Text>
            </View>
          </View>
        ) : null}
      </View>
      <CaptionPill style={{ marginBottom: insets.bottom + 10 }}>
        <KText size={14} regular color="#FFFFFF">
          👆
        </KText>
        <KText size={13} color="#FFFFFF">
          합이 10이 되게 끌어서 묶어요
        </KText>
        <KText size={12} color="#FFD45E">
          · 많이 묶을수록 점수 UP
        </KText>
      </CaptionPill>
    </View>
  );
}

function TenResult({
  phase,
  playsLeft,
  onAgain,
  onLeague,
  onBack,
}: {
  phase: Extract<Phase, { kind: 'result' }>;
  playsLeft: number;
  onAgain: () => void;
  onLeague: () => void;
  onBack: () => void;
}) {
  const insets = useSafeAreaInsets();
  const { result } = phase;
  const record = phase.previousBest === null || result.score > phase.previousBest;
  return (
    <View style={styles.root} testID="acorn-ten-result">
      <PlaygroundHeader title="" onBack={onBack} />
      <View style={[styles.resultBody, { paddingBottom: insets.bottom + 20 }]}>
        <CreamCard style={styles.resultCard}>
          <Image source={PLAYGROUND_SQUIRREL} style={styles.resultSquirrel} accessible={false} />
          <Text style={styles.resultKicker}>시간 끝!</Text>
          <TitleText size={64} color={C.orange} header>
            {String(result.score)}
          </TitleText>
          {record && result.score > 0 ? <Chip label="최고 기록 갱신!" tone="green" /> : null}
          <View style={styles.resultStats}>
            <View style={styles.resultStat}>
              <Text style={styles.resultStatLabel}>터트린 도토리</Text>
              <Text style={styles.resultStatValue}>{phase.acorns}개</Text>
            </View>
            <View style={styles.resultStat}>
              <Text style={styles.resultStatLabel}>한 번에 최대</Text>
              <Text style={styles.resultStatValue}>{phase.biggest}개</Text>
            </View>
          </View>
          <View style={styles.rewardBox}>
            <View style={styles.rewardRow}>
              <Text style={styles.rewardLabel}>받은 도토리</Text>
              <Text style={styles.rewardValue}>+{result.reward}</Text>
            </View>
            {result.rewardBlocked === 'BALANCE_LIMIT' ? (
              <Text style={styles.rewardNote}>도토리 지갑이 가득 차서 점수만 기록했어요</Text>
            ) : null}
            <View style={styles.rewardRow}>
              <Text style={styles.rewardLabel}>오늘 최고 점수</Text>
              <Text style={styles.rewardLeague}>{result.dailyBest}점</Text>
            </View>
            {result.truncatedAt !== null ? <Text style={styles.rewardNote}>일부 기록은 인정되지 않았어요</Text> : null}
          </View>
        </CreamCard>
        <CandyButton
          label={playsLeft > 0 ? `한 판 더 · 오늘 ${playsLeft}판 남음` : '오늘은 다 했어요'}
          tone="green"
          disabled={playsLeft === 0}
          onPress={onAgain}
          testID="ten-again"
        />
        <CandyButton label="리그 순위 보기" tone="blue" onPress={onLeague} testID="ten-league" />
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1 },
  intro: { flex: 1, paddingHorizontal: 20, justifyContent: 'center', gap: 16 },
  introCard: { alignItems: 'center', gap: 10 },
  introArt: { width: 120, height: 120 },
  introBody: { lineHeight: 23 },
  stretch: { alignSelf: 'stretch' },
  introChips: { flexDirection: 'row', gap: 8 },
  message: { color: C.danger, fontSize: 14, textAlign: 'center' },
  timer: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
    backgroundColor: C.cream,
    borderRadius: 999,
    borderWidth: 2.5,
    borderColor: C.brown,
    paddingHorizontal: 12,
    paddingVertical: 6,
  },
  timerUrgent: { backgroundColor: '#FFE1DC', borderColor: C.danger },
  stats: { flexDirection: 'row', alignItems: 'center', gap: 8, paddingHorizontal: 24, flexWrap: 'wrap' },
  score: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
    backgroundColor: C.ink,
    borderRadius: 999,
    borderWidth: 2.5,
    borderColor: C.cream,
    paddingHorizontal: 12,
    paddingVertical: 6,
  },
  statPill: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
    backgroundColor: C.cream,
    borderRadius: 999,
    borderWidth: 2.5,
    borderColor: C.line,
    paddingHorizontal: 12,
    paddingVertical: 6,
  },
  rankPill: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
    backgroundColor: '#FFE9B8',
    borderRadius: 999,
    borderWidth: 2.5,
    borderColor: C.orangeDark,
    paddingHorizontal: 12,
    paddingVertical: 6,
  },
  progress: {
    height: 12,
    borderRadius: 6,
    backgroundColor: 'rgba(58,36,24,0.45)',
    borderWidth: 1.5,
    borderColor: 'rgba(255,244,223,0.8)',
    marginHorizontal: 24,
    marginTop: 12,
    overflow: 'hidden',
  },
  progressFill: { height: '100%', borderRadius: 6, overflow: 'hidden' },
  boardWrap: { flex: 1, justifyContent: 'center', paddingVertical: 10 },
  bannerWrap: { position: 'absolute', left: 0, right: 0, top: 0, bottom: 0, alignItems: 'center', justifyContent: 'center' },
  banner: { backgroundColor: C.wood, borderRadius: 22, borderWidth: 4, borderColor: C.woodDark, paddingHorizontal: 22, paddingVertical: 14, alignItems: 'center', gap: 6 },
  bannerText: { color: '#FFFFFF', fontWeight: '700', fontSize: 14, textAlign: 'center' },
  resultBody: { flex: 1, paddingHorizontal: 20, justifyContent: 'center', gap: 14 },
  resultCard: { alignItems: 'center', gap: 8, paddingTop: 24 },
  resultSquirrel: { position: 'absolute', right: -12, top: -48, width: 96, height: 96 },
  resultKicker: { color: C.brown, fontSize: 18, fontWeight: '800' },
  resultStats: { flexDirection: 'row', gap: 10, alignSelf: 'stretch' },
  resultStat: { flex: 1, backgroundColor: C.creamDeep, borderRadius: 14, padding: 10, alignItems: 'center' },
  resultStatLabel: { fontSize: 12, color: C.muted },
  resultStatValue: { fontSize: 18, fontWeight: '800', color: C.ink },
  rewardBox: { alignSelf: 'stretch', backgroundColor: '#FBF0DC', borderRadius: 14, padding: 12, gap: 8 },
  rewardRow: { flexDirection: 'row', justifyContent: 'space-between' },
  rewardLabel: { fontSize: 14, color: C.ink },
  rewardValue: { fontSize: 15, fontWeight: '800', color: C.orangeDark },
  rewardLeague: { fontSize: 15, fontWeight: '800', color: C.blueDark },
  rewardNote: { fontSize: 12, color: C.muted },
});
