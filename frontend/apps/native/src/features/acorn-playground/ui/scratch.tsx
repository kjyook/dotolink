import { useCallback, useEffect, useRef, useState } from 'react';
import { AccessibilityInfo, Pressable, ScrollView, StyleSheet, View, useWindowDimensions } from 'react-native';
import { Image } from 'expo-image';
import { GestureHandlerRootView } from 'react-native-gesture-handler';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import type { PlaygroundState, ScratchPrize, ScratchSource } from '@pinpop/shared/acorn-playground';
import { Text } from '../../../components/ui';
import { PLAYGROUND_ART } from '../assets';
import { errorCopy } from '../model/copy';
import { playHaptic } from '../model/haptics';
import { scratchLayout, SCRATCH_AUTO_REVEAL_CELLS, type ScratchSymbol } from '../model/scratch-layout';
import type { PlaygroundSession } from '../model/session';
import { AcornCount, C, CandyButton, CreamCard, KText, PlaygroundHeader } from './kit';
import { skiaAvailable } from './skia';
import { usePlaygroundBack } from './page-frame';
import { translateText } from '../../../components/ui/localization';

type Ticket = Readonly<{ ticketId: string; prize: ScratchPrize; source: ScratchSource }>;
type Phase =
  | Readonly<{ kind: 'ready' }>
  | Readonly<{ kind: 'opening' }>
  | Readonly<{ kind: 'scratching'; ticket: Ticket; resumed: boolean }>
  | Readonly<{ kind: 'revealed'; ticket: Ticket }>
  | Readonly<{ kind: 'empty' }>;

const SYMBOL_ART: Record<ScratchSymbol, number> = {
  acorn5: PLAYGROUND_ART.acornBrown,
  acorn10: PLAYGROUND_ART.acornGreen,
  acorn30: PLAYGROUND_ART.acornGolden,
  trophy100: PLAYGROUND_ART.trophy,
  blank: PLAYGROUND_ART.tile,
};
const PRIZES = [
  ['꽝', 0],
  ['5개', 5],
  ['10개', 10],
  ['30개', 30],
  ['100개', 100],
] as const;
const GAP = 10;
const LEGEND: Readonly<Record<number, { bg: string; fg: string }>> = {
  0: { bg: '#EFE6DA', fg: C.muted },
  5: { bg: C.cream, fg: C.brown },
  10: { bg: C.cream, fg: C.brown },
  30: { bg: '#FFD86B', fg: C.brown },
  100: { bg: C.orange, fg: '#FFFFFF' },
};

function initialPhase(state: PlaygroundState): Phase {
  const unrevealed = state.tickets.unrevealed[0];
  if (unrevealed) return { kind: 'scratching', ticket: unrevealed, resumed: true };
  return state.tickets.available > 0 ? { kind: 'ready' } : { kind: 'empty' };
}

/** G2 scratch ticket: open is atomic on the server; scratching only reveals the known result. */
export function ScratchPage({ session, state }: { session: PlaygroundSession; state: PlaygroundState }) {
  const back = usePlaygroundBack();
  const insets = useSafeAreaInsets();
  const { width } = useWindowDimensions();
  const size = Math.min(width - 80, 300);
  const [phase, setPhase] = useState<Phase>(() => initialPhase(state));
  const [touched, setTouched] = useState<ReadonlySet<number>>(new Set());
  // One Skia mask per ticket on screen. It must not remount when the first stroke opens the
  // ticket (that would drop the stroke); it only resets for the next ticket.
  const [canvasRound, setCanvasRound] = useState(0);
  const [message, setMessage] = useState<string | null>(null);
  const [balance, setBalance] = useState(state.balance);
  const requestId = useRef<string | null>(null);
  const opening = useRef(false);
  const Canvas = skiaAvailable()
    ? (require('./scratch-canvas') as typeof import('./scratch-canvas')).ScratchCanvas
    : null;
  const currentId = phase.kind === 'scratching' || phase.kind === 'revealed' ? phase.ticket.ticketId : null;
  // Tickets other than the one on screen: unopened ones plus opened-but-unscratched ones.
  const ticketsLeft =
    state.tickets.available + state.tickets.unrevealed.filter((t) => t.ticketId !== currentId).length;

  useEffect(() => {
    if (phase.kind === 'scratching' && phase.resumed) AccessibilityInfo.announceForAccessibility(translateText('이어서 긁어요'));
  }, [phase]);

  const open = useCallback(async () => {
    if (opening.current || phase.kind !== 'ready') return;
    opening.current = true;
    setMessage(null);
    setPhase({ kind: 'opening' });
    requestId.current ??= await session.client.newRequestId().catch(() => null);
    if (requestId.current === null) {
      // No id, so nothing was sent: free the button.
      opening.current = false;
      setPhase({ kind: 'ready' });
      setMessage('잠시 문제가 있어요. 다시 시도해 주세요.');
      return;
    }
    const result = await session.client.openScratch(requestId.current, session.signal());
    opening.current = false;
    if (result.kind === 'stale') return;
    if (result.kind === 'ok') {
      requestId.current = null;
      setBalance(result.value.balance);
      session.economyChanged();
      void session.refresh(false);
      setPhase({ kind: 'scratching', ticket: result.value, resumed: false });
      return;
    }
    if (session.markUnavailable(result)) return;
    setPhase({ kind: 'ready' });
    if (result.kind === 'error' && result.error.kind === 'playground') {
      // A terminal refusal frees the requestId; an unknown outcome keeps it for the same retry.
      requestId.current = null;
      setMessage(errorCopy(result.error.code));
      if (result.error.code === 'NO_TICKET') setPhase({ kind: 'empty' });
    } else setMessage('연결이 불안정해요. 다시 긁으면 같은 복권으로 이어가요.');
  }, [phase.kind, session]);

  const reveal = useCallback(() => {
    if (phase.kind !== 'scratching') return;
    const ticket = phase.ticket;
    setPhase({ kind: 'revealed', ticket });
    playHaptic(ticket.prize > 0 ? 'win' : 'lose');
    AccessibilityInfo.announceForAccessibility(translateText(ticket.prize > 0 ? `도토리 ${ticket.prize}개 당첨!` : '아쉽게도 꽝이에요'));
    void session.client.revealScratch(ticket.ticketId, session.signal());
    void session.refresh(false);
  }, [phase, session]);

  const onCell = useCallback(
    (index: number) => {
      setTouched((previous) => {
        const next = new Set(previous).add(index);
        return next;
      });
    },
    [],
  );
  useEffect(() => {
    if (phase.kind === 'scratching' && touched.size >= SCRATCH_AUTO_REVEAL_CELLS) reveal();
  }, [touched, phase.kind, reveal]);

  const next = () => {
    setTouched(new Set());
    setCanvasRound((round) => round + 1);
    const unrevealed = state.tickets.unrevealed.find((t) => t.ticketId !== currentId);
    setPhase(
      unrevealed
        ? { kind: 'scratching', ticket: unrevealed, resumed: true }
        : state.tickets.available > 0
          ? { kind: 'ready' }
          : { kind: 'empty' },
    );
  };
  const ticket = phase.kind === 'scratching' || phase.kind === 'revealed' ? phase.ticket : null;
  const layout = ticket ? scratchLayout(ticket.ticketId, ticket.prize) : null;
  const covered = phase.kind === 'ready' || phase.kind === 'opening' || phase.kind === 'scratching';
  const cell = (size - GAP * 2) / 3;
  return (
    <View style={styles.root} testID="playground-scratch">
      <PlaygroundHeader title="긁기 복권" onBack={back} right={<AcornCount value={balance} />} />
      <ScrollView
        // A finger on the ticket must scratch, not scroll: scrolling is enabled once it is revealed.
        scrollEnabled={!covered}
        contentContainerStyle={[styles.body, { paddingBottom: insets.bottom + 28 }]}
        showsVerticalScrollIndicator={false}
      >
        <View style={styles.ticketsLeft} accessible accessibilityLabel={translateText(`남은 복권 ${Math.max(0, ticketsLeft)}장`)}>
          {[0, 1, 2].map((index) => (
            <View key={index} style={[styles.ticketPip, index < ticketsLeft ? styles.ticketPipOn : null]} />
          ))}
          <KText size={13} color={C.brown}>
            남은 복권 {Math.max(0, ticketsLeft)}장
          </KText>
        </View>
        <View style={styles.card}>
          <KText size={13} color={C.muted} center>
            같은 그림 3개를 찾으면
          </KText>
          <KText size={26} color={C.orangeDark} center header>
            최대 도토리 100개!
          </KText>
          <View style={styles.legend}>
            {PRIZES.map(([label, prize]) => {
              const won = ticket !== null && phase.kind === 'revealed' && ticket.prize === prize;
              const palette = LEGEND[prize]!;
              return (
                <View key={label} style={[styles.legendChip, { backgroundColor: palette.bg }, won ? styles.legendWon : null]}>
                  <KText size={12} color={palette.fg}>
                    {label}
                  </KText>
                </View>
              );
            })}
          </View>
          <View style={styles.perforation} accessible={false}>
            <View style={[styles.notch, styles.notchLeft]} />
            <View style={styles.dashes} />
            <View style={[styles.notch, styles.notchRight]} />
          </View>
          <View
            style={{ width: size, height: size }}
            accessible
            accessibilityLabel={translateText(
              phase.kind === 'revealed'
                ? ticket!.prize > 0
                  ? `도토리 ${ticket!.prize}개 당첨`
                  : '꽝'
                : '복권. 손가락으로 문질러 긁거나 아래 한 번에 다 긁기 버튼을 누르세요',
            )}
            testID="scratch-board"
          >
            <View style={styles.grid}>
              {Array.from({ length: 9 }, (_, index) => (
                <View key={index} style={[styles.cell, { width: cell, height: cell }]}>
                  {layout ? (
                    <Image source={SYMBOL_ART[layout[index]!]} style={styles.symbol} contentFit="contain" accessible={false} />
                  ) : null}
                </View>
              ))}
            </View>
            {covered ? (
              Canvas ? (
                <GestureHandlerRootView style={StyleSheet.absoluteFill}>
                  <Canvas
                    key={`round-${canvasRound}`}
                    size={size}
                    gap={GAP}
                    enabled
                    onStart={() => void open()}
                    onCell={onCell}
                  />
                </GestureHandlerRootView>
              ) : (
                <View style={[StyleSheet.absoluteFill, styles.grid]}>
                  {Array.from({ length: 9 }, (_, index) =>
                    touched.has(index) && phase.kind === 'scratching' ? (
                      <View key={index} style={{ width: cell, height: cell }} />
                    ) : (
                      <Pressable
                        key={index}
                        accessible={false}
                        onPress={() => (phase.kind === 'ready' ? void open() : onCell(index))}
                        style={[styles.cover, { width: cell, height: cell }]}
                      />
                    ),
                  )}
                </View>
              )
            ) : null}
          </View>
        </View>
        <View style={styles.result} accessibilityLiveRegion="polite">
          <Text style={styles.resultText}>
            {message ??
              (phase.kind === 'revealed'
                ? ticket!.prize > 0
                  ? `도토리 ${ticket!.prize}개 당첨!`
                  : '아쉽게도 꽝이에요'
                : phase.kind === 'opening'
                  ? '복권을 여는 중이에요…'
                  : phase.kind === 'scratching'
                    ? phase.resumed
                      ? '긁다 만 복권이에요. 이어서 긁어 보세요'
                      : '같은 그림 3개를 찾아보세요'
                    : phase.kind === 'empty'
                      ? '오늘 복권을 다 긁었어요'
                      : '카드를 문질러 긁어 보세요')}
          </Text>
        </View>
        {phase.kind === 'revealed' ? (
          <CandyButton
            label={ticketsLeft > 0 ? '다음 복권 긁기' : '놀이터로 돌아가기'}
            tone={ticketsLeft > 0 ? 'orange' : 'cream'}
            onPress={ticketsLeft > 0 ? next : back}
            testID="scratch-next"
          />
        ) : (
          <CandyButton
            label="한 번에 다 긁기"
            tone="orange"
            disabled={phase.kind === 'opening' || phase.kind === 'empty'}
            onPress={() => (phase.kind === 'ready' ? void open() : reveal())}
            testID="scratch-all"
          />
        )}
        <CreamCard style={styles.more}>
          <KText size={13} color={C.orangeDark}>
            복권 더 받기
          </KText>
          {['장소 저장하기', '방문 인증하기'].map((label) => (
            <View key={label} style={styles.moreRow}>
              <KText size={14} regular color={C.ink}>
                {label}
              </KText>
              <View style={styles.morePill}>
                <KText size={12} color={C.orangeDark}>
                  하루 +1장
                </KText>
              </View>
            </View>
          ))}
        </CreamCard>
      </ScrollView>
    </View>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1 },
  body: { flexGrow: 1, paddingHorizontal: 20, gap: 12, alignItems: 'stretch' },
  ticketsLeft: {
    alignSelf: 'center',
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
  ticketPip: { width: 22, height: 12, borderRadius: 4, backgroundColor: C.line },
  ticketPipOn: { backgroundColor: C.orange },
  card: {
    alignItems: 'center',
    gap: 6,
    backgroundColor: '#FFF9EE',
    borderRadius: 26,
    borderWidth: 4,
    borderColor: C.brown,
    paddingHorizontal: 14,
    paddingTop: 14,
    paddingBottom: 16,
  },
  legend: { flexDirection: 'row', gap: 6 },
  legendChip: { borderRadius: 999, paddingHorizontal: 10, paddingVertical: 4, borderWidth: 1.5, borderColor: 'transparent' },
  legendWon: { borderColor: C.orangeDark },
  perforation: { alignSelf: 'stretch', height: 22, justifyContent: 'center', marginHorizontal: -18 },
  dashes: { marginHorizontal: 24, borderTopWidth: 2, borderStyle: 'dashed', borderColor: '#E3C9A6' },
  notch: { position: 'absolute', width: 22, height: 22, borderRadius: 11, backgroundColor: C.brown, top: 0 },
  notchLeft: { left: -4 },
  notchRight: { right: -4 },
  grid: { flexDirection: 'row', flexWrap: 'wrap', gap: GAP },
  cell: { borderRadius: 18, backgroundColor: '#FFFFFF', borderWidth: 2, borderColor: C.line, alignItems: 'center', justifyContent: 'center' },
  cover: { borderRadius: 18, backgroundColor: '#A79BE0', borderBottomWidth: 4, borderBottomColor: '#8C7DD0' },
  symbol: { width: '72%', height: '72%' },
  result: { alignSelf: 'center', backgroundColor: 'rgba(59,42,31,0.85)', borderRadius: 18, paddingHorizontal: 16, paddingVertical: 8 },
  resultText: { color: '#FFFFFF', fontWeight: '700', fontSize: 14, textAlign: 'center' },
  more: { gap: 8, paddingVertical: 12 },
  moreRow: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center' },
  morePill: { backgroundColor: '#FFF1D2', borderRadius: 999, paddingHorizontal: 10, paddingVertical: 3 },
});
