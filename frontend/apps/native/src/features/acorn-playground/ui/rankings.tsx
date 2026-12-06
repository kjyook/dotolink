import { memo, useEffect, useState } from 'react';
import { FlatList, Pressable, StyleSheet, Switch, View } from 'react-native';
import { Image } from 'expo-image';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import {
  LEAGUE_PROMOTION_BONUS,
  LEAGUE_TIER_REWARD,
  LEAGUE_TIERS,
  leagueDemotions,
  leaguePromotions,
  type LeagueTier,
  type PlaygroundState,
  type Ranking,
  type RankingBoard,
  type RankingRow,
} from '@pinpop/shared/acorn-playground';
import { useNativeMyHomeRankingAvatar } from '../../my-home';
import { PLAYGROUND_ART, PLAYGROUND_SQUIRREL, TIER_ART } from '../assets';
import { TIER_LABEL, weekRemaining } from '../model/copy';
import type { PlaygroundSession, RankingTab } from '../model/session';
import { C, CandyButton, GradientFill, KText, PlaygroundHeader, PlaygroundNotice, TitleText } from './kit';
import { usePlaygroundBack } from './page-frame';
import { translateText } from '../../../components/ui/localization';

const TABS: readonly [RankingTab, string][] = [
  ['LEAGUE', '리그'],
  ['TEN', '도토리 텐'],
  ['RICH', '도토리 부자'],
];
const PERIODS: Readonly<Record<RankingTab, readonly [RankingBoard, string][]>> = {
  LEAGUE: [['LEAGUE', '이번 주']],
  TEN: [
    ['TEN_WEEK', '이번 주'],
    ['TEN_LAST_WEEK', '지난주'],
    ['TEN_ALL_TIME', '역대 최고'],
  ],
  RICH: [
    ['RICH_WEEK', '이번 주 모은 도토리'],
    ['RICH_TOTAL', '누적'],
  ],
};
const isRich = (board: RankingBoard) => board === 'RICH_WEEK' || board === 'RICH_TOTAL';
const unit = (board: RankingBoard) => (isRich(board) ? '개' : '점');

type Loaded = Readonly<{ kind: 'loading' } | { kind: 'ready'; ranking: Ranking } | { kind: 'error' }>;

const Avatar = memo(function Avatar({ row, epoch, size = 40, ring }: { row: RankingRow | null; epoch: number; size?: number; ring?: string }) {
  // Mounted rows only (FlatList windowing); the resolver caps concurrent downloads at two.
  const avatar = useNativeMyHomeRankingAvatar(row && !row.anonymous ? row.avatar : null, epoch, true);
  return (
    <View
      style={[
        styles.avatar,
        { width: size, height: size, borderRadius: size / 2 },
        ring ? { borderWidth: 3, borderColor: ring } : null,
      ]}
    >
      {/* The whole character stays inside the ring with breathing room instead of being cropped by it. */}
      <Image source={avatar?.source ?? PLAYGROUND_SQUIRREL} style={{ width: size * 0.78, height: size * 0.78 }} contentFit="contain" accessible={false} />
    </View>
  );
});

function Value({ row, board, size = 15, color = C.ink }: { row: Pick<RankingRow, 'value'>; board: RankingBoard; size?: number; color?: string }) {
  return (
    <View style={styles.value}>
      {isRich(board) ? <Image source={PLAYGROUND_ART.acornBrown} style={styles.valueIcon} accessible={false} /> : null}
      <KText size={size} color={color}>
        {row.value}
        {unit(board)}
      </KText>
    </View>
  );
}

function Row({ row, board, epoch, zone, last }: { row: RankingRow; board: RankingBoard; epoch: number; zone: 'up' | 'down' | null; last: boolean }) {
  return (
    <View style={[styles.rowWrap, last ? styles.rowWrapLast : null]}>
      <View
        style={[styles.row, row.isMe ? styles.rowMe : null]}
        accessible
        accessibilityLabel={`${translateText(`${row.rank}위`)} ${row.isMe ? translateText('나') + ', ' : ''}${row.displayName} ${translateText(`${row.value}${unit(board)}`)}${zone === 'up' ? ', ' + translateText('승급 구간') : zone === 'down' ? ', ' + translateText('강등 구간') : ''}`}
        testID={row.isMe ? 'ranking-row-me' : undefined}
      >
        <KText size={16} color={row.rank <= 3 ? C.orangeDark : C.brown} style={styles.rank} center>
          {row.rank}
        </KText>
        <Avatar row={row} epoch={epoch} />
        <KText size={15} color={C.ink} lines={1} style={styles.name} translate={false}>
          {row.isMe ? translateText(`나 (${row.displayName})`) : row.displayName}
        </KText>
        <Value row={row} board={board} color={row.isMe ? C.orangeDark : C.ink} />
      </View>
    </View>
  );
}

const PODIUM = [
  { place: 1, color: '#F7B733', height: 96, ring: '#F7B733' },
  { place: 2, color: '#A9C8E8', height: 68, ring: '#7E8EA0' },
  { place: 3, color: '#D99A6C', height: 52, ring: '#B87A4E' },
];

/** Top three on a wood-rimmed podium card (R2/R3). */
function Podium({ rows, board, epoch }: { rows: readonly RankingRow[]; board: RankingBoard; epoch: number }) {
  const order = [2, 1, 3];
  return (
    <View style={styles.podiumCard}>
      <GradientFill colors={['#FFF6E4', '#F6E2C0']} radius={24} />
      <View style={styles.podium}>
        {order.map((place) => {
          const spec = PODIUM.find((item) => item.place === place)!;
          const row = rows.find((item) => item.rank === place) ?? null;
          return (
            <View key={place} style={styles.podiumColumn}>
              {place === 1 ? <Image source={PLAYGROUND_ART.trophy} style={styles.crown} accessible={false} /> : null}
              {row ? (
                <Avatar row={row} epoch={epoch} size={place === 1 ? 72 : 58} ring={spec.ring} />
              ) : (
                <View style={[styles.emptySeat, place === 1 ? styles.emptySeatFirst : null]} accessible accessibilityLabel={translateText(`${place}위 비어 있어요`)}>
                  <KText size={place === 1 ? 26 : 22} color={C.muted}>?</KText>
                </View>
              )}
              <View style={[styles.podiumName, row ? null : styles.podiumNameEmpty]}>
                <KText size={12} color={row ? C.ink : C.muted} lines={1} center translate={false}>
                  {row ? (row.isMe ? translateText('나') : row.displayName) : translateText('비어 있어요')}
                </KText>
                {row ? <Value row={row} board={board} size={11} color={C.orangeDark} /> : null}
              </View>
              {/* One solid color on the rounded block itself, so the fill follows its rounded top; no inner layers. */}
              <View style={[styles.block, { height: spec.height, backgroundColor: spec.color }]}>
                <TitleText size={28}>{String(place)}</TitleText>
              </View>
            </View>
          );
        })}
      </View>
    </View>
  );
}

function LeagueHeader({ state }: { state: PlaygroundState }) {
  const league = state.league;
  if (!league)
    return (
      <View style={styles.leagueCard}>
        <KText size={17} color={C.cream}>
          이번 주 리그 준비 중
        </KText>
        <KText size={13} regular color={C.tan}>
          놀이터에 들어오면 같은 티어 30명과 주간 리그를 시작해요.
        </KText>
      </View>
    );
  return (
    <View style={styles.leagueCard}>
      <View style={styles.leagueTop}>
        <Image source={TIER_ART[league.tier]} style={styles.tierBig} accessible={false} />
        <View style={styles.leagueText}>
          <KText size={13} color={C.tan}>
            이번 주
          </KText>
          <TitleText size={24} left>
            {`${TIER_LABEL[league.tier]} 리그 · ${league.rank ?? '-'}위`}
          </TitleText>
          <KText size={13} color={C.tan}>
            {league.state === 'SETTLING' ? '지난 주 정산 중' : `⏳ ${weekRemaining(Date.parse(state.serverTime))}`}
          </KText>
        </View>
      </View>
      <View style={styles.rewardPill}>
        <KText size={12} color={C.tan}>
          주말 보상
        </KText>
        <Image source={PLAYGROUND_ART.acornBrown} style={styles.rewardIcon} accessible={false} />
        <KText size={12} color={C.yellow}>
          {LEAGUE_TIER_REWARD[league.tier]}
          {league.tier !== 'OAK' ? ` + 승급 보너스 ${LEAGUE_PROMOTION_BONUS}` : ''}
        </KText>
      </View>
    </View>
  );
}

function Ladder({ tier }: { tier: LeagueTier }) {
  return (
    <View style={styles.ladder} accessible accessibilityLabel={`${translateText('티어 사다리, 현재')} ${translateText(TIER_LABEL[tier])}`}>
      {LEAGUE_TIERS.map((item) => (
        <View key={item} style={[styles.ladderItem, item === tier ? styles.ladderOn : null]}>
          <Image source={TIER_ART[item]} style={styles.tierSmall} accessible={false} />
          <KText size={11} color={C.brown} lines={1}>
            {TIER_LABEL[item].replace(' 도토리', '')}
          </KText>
        </View>
      ))}
    </View>
  );
}

/** Rankings: league / Acorn Ten / acorn-rich tabs (R1–R3), periods, my rank bar and the public toggle. */
export function RankingsPage({
  session,
  state,
  epoch,
  tab,
}: {
  session: PlaygroundSession;
  state: PlaygroundState;
  epoch: number;
  tab: RankingTab;
}) {
  const insets = useSafeAreaInsets();
  const back = usePlaygroundBack();
  const [board, setBoard] = useState<RankingBoard>(PERIODS[tab][0]![0]);
  const [loaded, setLoaded] = useState<Loaded>({ kind: 'loading' });
  const [visible, setVisible] = useState(state.profile.rankingVisible);
  const [saving, setSaving] = useState(false);
  // An unknown PUT whose read-back also failed: the server value is not known yet.
  const [unresolved, setUnresolved] = useState(false);
  const [retry, setRetry] = useState(0);
  useEffect(() => setBoard(PERIODS[tab][0]![0]), [tab]);
  useEffect(() => {
    let live = true;
    setLoaded((current) => (current.kind === 'ready' && current.ranking.board === board ? current : { kind: 'loading' }));
    void session.client.ranking(board, session.signal()).then((result) => {
      if (!live || result.kind === 'stale') return;
      if (result.kind === 'ok') setLoaded({ kind: 'ready', ranking: result.value });
      else if (!session.markUnavailable(result)) setLoaded({ kind: 'error' });
    });
    return () => {
      live = false;
    };
  }, [board, session, retry]);
  const toggle = async (next: boolean) => {
    if (saving) return;
    setSaving(true);
    setVisible(next);
    const result = await session.client.settings(next, session.signal());
    setSaving(false);
    if (result.kind === 'ok') {
      setVisible(result.value.rankingVisible);
      // The board and `me.hidden` depend on the setting: read them again.
      setRetry((n) => n + 1);
      void session.refresh(false);
    } else if (result.kind === 'unknown') {
      // The PUT may have committed: show what the server holds, never a guessed rollback.
      setUnresolved(true);
      await reconcile();
    } else if (result.kind !== 'stale') setVisible(!next);
  };
  const reconcile = async () => {
    setSaving(true);
    const fresh = await session.refresh(false);
    setSaving(false);
    if (!fresh) return;
    setVisible(fresh.profile.rankingVisible);
    setUnresolved(false);
    setRetry((n) => n + 1);
  };
  const ranking = loaded.kind === 'ready' && loaded.ranking.board === board ? loaded.ranking : null;
  const rows = ranking?.rows ?? [];
  const league = board === 'LEAGUE';
  const scoring = rows.filter((row) => row.value > 0).length;
  const promote = league && state.league?.tier !== 'OAK' ? leaguePromotions(scoring) : 0;
  const demote = league && state.league?.tier !== 'SPROUT' ? leagueDemotions(scoring) : 0;
  const zone = (row: RankingRow): 'up' | 'down' | null =>
    row.value > 0 && row.rank <= promote ? 'up' : row.value > 0 && demote > 0 && row.rank > scoring - demote ? 'down' : null;
  const listRows = league ? rows : rows.filter((row) => row.rank > 3);
  const me = ranking?.me;
  const myRow = rows.find((row) => row.isMe) ?? null;
  return (
    <View style={styles.root} testID="playground-rankings">
      <PlaygroundHeader title="랭킹" onBack={back} />
      <View style={styles.tabs} accessibilityRole="tablist">
        {TABS.map(([id, label]) => (
          <Pressable
            key={id}
            accessibilityRole="tab"
            accessibilityState={{ selected: tab === id }}
            onPress={() => session.setRankingTab(id)}
            style={[styles.tab, tab === id ? styles.tabOn : null]}
            testID={`ranking-tab-${id}`}
          >
            <KText size={15} color={tab === id ? C.ink : C.cream}>
              {label}
            </KText>
          </Pressable>
        ))}
      </View>
      <FlatList
        data={listRows}
        keyExtractor={(row, index) => `${index}:${row.rank}`}
        initialNumToRender={10}
        windowSize={5}
        contentContainerStyle={[styles.list, { paddingBottom: insets.bottom + 110 }]}
        ListHeaderComponent={
          <View style={styles.headerBlock}>
            {tab === 'LEAGUE' ? (
              <>
                <LeagueHeader state={state} />
                {state.league ? <Ladder tier={state.league.tier} /> : null}
              </>
            ) : (
              <View style={styles.periods}>
                {PERIODS[tab].map(([id, label]) => (
                  <Pressable
                    key={id}
                    accessibilityRole="button"
                    accessibilityState={{ selected: board === id }}
                    onPress={() => setBoard(id)}
                    style={[styles.period, board === id ? styles.periodOn : null]}
                    hitSlop={{ top: 6, bottom: 6 }} // visual 36dp tall; touch area 44dp+ (R22)
                    testID={`ranking-period-${id}`}
                  >
                    <KText size={13} color={board === id ? C.cream : C.brown}>
                      {label}
                    </KText>
                  </Pressable>
                ))}
              </View>
            )}
            {!league && ranking && rows.length > 0 ? <Podium rows={rows} board={board} epoch={epoch} /> : null}
            <View style={[styles.listTop, listRows.length === 0 ? styles.listTopAlone : null]}>
              {promote > 0 ? (
                <View style={styles.zone}>
                  <KText size={12} color={C.greenDark}>
                    ▲ 승급 구간 · 1~{promote}위
                  </KText>
                </View>
              ) : null}
              {listRows.length === 0 ? (
                loaded.kind === 'error' ? (
                  <Pressable accessibilityRole="button" onPress={() => setRetry((n) => n + 1)} style={styles.empty}>
                    <KText size={14} color={C.brown} center>
                      랭킹을 불러오지 못했어요. 눌러서 다시 시도
                    </KText>
                  </Pressable>
                ) : (
                  <View style={styles.empty}>
                    <KText size={14} color={C.muted} center>
                      {ranking ? (rows.length > 0 ? '아직 4위 이후 기록이 없어요' : '아직 기록이 없어요') : '불러오는 중…'}
                    </KText>
                  </View>
                )
              ) : null}
            </View>
          </View>
        }
        ListFooterComponent={
          <View style={styles.listBottom}>
            {isRich(board) ? (
              <View style={styles.richNote}>
                <KText size={12} regular color={C.muted}>
                  가진 도토리가 아니라 놀이터에 들어온 뒤 모은 도토리로 겨뤄요 · 써도 순위는 그대로예요
                </KText>
              </View>
            ) : null}
            <View style={styles.toggleRow}>
              <KText size={13} color={C.ink} style={styles.flex}>
                랭킹에 내 이름 공개
              </KText>
              {unresolved ? (
                <Pressable
                  accessibilityRole="button"
                  accessibilityLabel={translateText('공개 설정을 확인하지 못했어요. 다시 확인')}
                  onPress={() => void reconcile()}
                  disabled={saving}
                  style={styles.reconcile}
                  testID="ranking-visible-reconcile"
                >
                  <KText size={12} color={C.orangeDark}>
                    {saving ? '확인 중…' : '확인 못 함 · 다시 확인'}
                  </KText>
                </Pressable>
              ) : (
                <Switch
                  accessibilityLabel={translateText('랭킹에 내 놀이터 이름 공개')}
                  value={visible}
                  disabled={saving}
                  onValueChange={(next) => void toggle(next)}
                  testID="ranking-visible-toggle"
                />
              )}
            </View>
          </View>
        }
        renderItem={({ item, index }) => (
          <Row row={item} board={board} epoch={epoch} zone={zone(item)} last={index === listRows.length - 1} />
        )}
      />
      <View style={[styles.meBar, { bottom: insets.bottom + 12 }]} testID="ranking-me">
        <KText size={16} color={C.orangeDark}>
          {me?.rank ? `${me.rank}위` : '-'}
        </KText>
        <Avatar row={myRow} epoch={epoch} size={36} />
        <View style={styles.flex}>
          <KText size={15} color={C.ink} lines={1}>
            나 ({state.profile.displayName})
          </KText>
          {me?.hidden ? (
            <KText size={11} regular color={C.muted}>
              다른 사람에게는 보이지 않아요
            </KText>
          ) : null}
        </View>
        {me?.value != null ? <Value row={{ value: me.value }} board={board} /> : null}
        {tab === 'TEN' && state.ten.playsUsed < state.ten.limit ? (
          <CandyButton size="hub" label="한 판 더" tone="green" onPress={() => session.open('ten')} testID="ranking-play-ten" />
        ) : null}
      </View>
    </View>
  );
}

/** Entered from the hall of fame before the state GET has answered. */
export function RankingsLoading({ onBack }: { onBack: () => void }) {
  return (
    <View style={styles.root}>
      <PlaygroundHeader title="랭킹" onBack={onBack} />
      <PlaygroundNotice title="불러오는 중" />
    </View>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1 },
  flex: { flex: 1 },
  tabs: { flexDirection: 'row', marginHorizontal: 24, backgroundColor: C.woodDark, borderRadius: 24, padding: 4, gap: 4 },
  tab: { flex: 1, minHeight: 44, borderRadius: 20, alignItems: 'center', justifyContent: 'center' },
  tabOn: { backgroundColor: C.cream },
  list: { paddingHorizontal: 24, paddingTop: 12 },
  headerBlock: { gap: 12 },
  leagueCard: {
    backgroundColor: C.rowDark,
    borderRadius: 24,
    borderWidth: 3,
    borderColor: C.rowEdge,
    padding: 14,
    gap: 10,
  },
  leagueTop: { flexDirection: 'row', alignItems: 'center', gap: 14 },
  leagueText: { flex: 1, gap: 2, alignItems: 'flex-start' },
  tierBig: { width: 84, height: 84 },
  rewardPill: {
    alignSelf: 'flex-start',
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
    backgroundColor: 'rgba(58,36,24,0.7)',
    borderRadius: 999,
    paddingHorizontal: 12,
    paddingVertical: 5,
  },
  rewardIcon: { width: 18, height: 18 },
  ladder: { flexDirection: 'row', justifyContent: 'space-between', backgroundColor: C.cream, borderRadius: 18, padding: 6, borderWidth: 2, borderColor: C.line },
  ladderItem: { alignItems: 'center', paddingVertical: 4, borderRadius: 12, width: '16%', gap: 2 },
  ladderOn: { backgroundColor: '#FDE6B8', borderWidth: 2, borderColor: C.orange },
  tierSmall: { width: 42, height: 42 },
  periods: { flexDirection: 'row', gap: 8, flexWrap: 'wrap' },
  reconcile: { minHeight: 44, minWidth: 44, justifyContent: 'center' },
  period: { minHeight: 36, paddingHorizontal: 14, borderRadius: 999, backgroundColor: C.cream, justifyContent: 'center', borderWidth: 2, borderColor: C.line },
  periodOn: { backgroundColor: C.woodDark, borderColor: C.woodDark },
  podiumCard: { borderRadius: 26, borderWidth: 4, borderColor: C.woodDark, overflow: 'hidden', paddingTop: 18, paddingHorizontal: 10 },
  podium: { flexDirection: 'row', alignItems: 'flex-end', gap: 8 },
  podiumColumn: { flex: 1, alignItems: 'center', gap: 6 },
  crown: { width: 34, height: 34, marginBottom: -8 },
  podiumName: { alignItems: 'center', backgroundColor: '#FFFFFF', borderRadius: 10, paddingHorizontal: 8, paddingVertical: 3, maxWidth: '100%' },
  block: { alignSelf: 'stretch', borderTopLeftRadius: 14, borderTopRightRadius: 14, borderWidth: 3, borderBottomWidth: 0, borderColor: C.woodDark, alignItems: 'center', justifyContent: 'center', overflow: 'hidden' },
  emptySeat: { width: 58, height: 58, borderRadius: 29, borderWidth: 2, borderStyle: 'dashed', borderColor: C.line, backgroundColor: 'rgba(255,255,255,0.55)', alignItems: 'center', justifyContent: 'center' },
  emptySeatFirst: { width: 72, height: 72, borderRadius: 36 },
  podiumNameEmpty: { backgroundColor: 'transparent' },
  listTop: { backgroundColor: '#FFFFFF', borderTopLeftRadius: 22, borderTopRightRadius: 22, paddingTop: 12, paddingHorizontal: 14, paddingBottom: 4, gap: 8 },
  listTopAlone: { paddingBottom: 12 },
  zone: { alignSelf: 'flex-start', backgroundColor: '#DDF5E6', borderRadius: 10, paddingHorizontal: 8, paddingVertical: 3 },
  empty: { paddingVertical: 20, minHeight: 44, justifyContent: 'center' },
  rowWrap: { backgroundColor: '#FFFFFF', paddingHorizontal: 10, paddingVertical: 3 },
  rowWrapLast: {},
  row: { flexDirection: 'row', alignItems: 'center', gap: 10, borderRadius: 16, paddingHorizontal: 8, minHeight: 54 },
  rowMe: { backgroundColor: '#FFF1D2', borderWidth: 2, borderColor: C.orange },
  rank: { width: 26 },
  name: { flex: 1 },
  value: { flexDirection: 'row', alignItems: 'center', gap: 4 },
  valueIcon: { width: 16, height: 16 },
  avatar: { backgroundColor: C.creamDeep, overflow: 'hidden', alignItems: 'center', justifyContent: 'center' },
  listBottom: { backgroundColor: '#FFFFFF', borderBottomLeftRadius: 22, borderBottomRightRadius: 22, padding: 14, gap: 10 },
  richNote: { backgroundColor: '#FBF4E8', borderRadius: 12, padding: 10 },
  toggleRow: { flexDirection: 'row', alignItems: 'center', gap: 10, minHeight: 44 },
  meBar: {
    position: 'absolute',
    left: 24,
    right: 24,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 10,
    backgroundColor: '#FFF4DF',
    borderRadius: 22,
    borderWidth: 3,
    borderColor: C.orange,
    paddingHorizontal: 14,
    paddingVertical: 8,
    minHeight: 64,
  },
});
