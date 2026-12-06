import { useEffect, useRef, type ReactNode } from 'react';
import { ActivityIndicator, BackHandler, FlatList, Pressable, ScrollView, StyleSheet, View } from 'react-native';
import { nativePlaceCandidateTokens as tokens } from '@pinpop/design-system/native';
import type { ExtractionHistoryKind } from '@pinpop/shared/extraction-job';
import { NativeMapSheetList } from '../../components/layout/native-map-scrollables';
import { usePageBack, type PageNavigation } from '../../components/layout/page-navigation';
import { Text } from '../../components/ui';
import { ContentImage } from '../../components/ui/content-image';
import { displayLocale, translateText } from '../../components/ui/localization';
import { visibleSavedItems, type HistoryItem, type HistorySnapshot, type PostExtractionHistorySession } from './session';

const labels = {
  QUEUED: '접수됨',
  PROCESSING: '추출 중',
  READY: '추출 완료',
  NO_CANDIDATE: '찾은 장소 없음',
  FAILED: '추출 실패',
};
const notices = {
  expired: '추출 결과의 보관 기간이 지났어요.',
  'result-unavailable': '결과를 열지 못했어요. 게시글을 눌러 다시 시도해 주세요.',
  'source-unavailable': '이 게시글에 연결된 저장 장소가 없어요.',
};
const platformLabel = (platform: HistoryItem['platform']) =>
  platform === 'INSTAGRAM' ? 'Instagram' : platform === 'TIKTOK' ? 'TikTok' : null;
const dateLabel = (time: string) => new Intl.DateTimeFormat(displayLocale(), {
  year: 'numeric', month: 'short', day: 'numeric',
}).format(new Date(time));
const postTitle = (title: string | null) => title ?? translateText('공유한 게시글');

function Action({ label, testID, onPress }: { label: string; testID?: string; onPress(): void }) {
  return (
    <Pressable accessibilityRole="button" testID={testID} onPress={onPress} style={styles.action}>
      <Text style={styles.actionText}>{label}</Text>
    </Pressable>
  );
}

function Status({ label, busy = false, children }: { label: string; busy?: boolean; children?: ReactNode }) {
  return (
    <View style={styles.status} accessibilityLiveRegion="polite">
      {busy ? <ActivityIndicator color={tokens.textSecondary} /> : null}
      <Text style={styles.secondary}>{label}</Text>
      {children}
    </View>
  );
}

function HistoryCard({ item, opening, active, onOpen }: {
  item: HistoryItem;
  opening: boolean;
  active: boolean;
  onOpen(): void;
}) {
  const recent = 'jobId' in item;
  const key = recent ? item.jobId : item.sourceId;
  const pressable = !recent || item.state === 'READY';
  const status = recent ? labels[item.state] : '장소 저장됨';
  const platform = platformLabel(item.platform);
  const time = dateLabel(recent ? item.acceptedAt : item.lastLinkedAt);
  const title = postTitle(item.title);
  const count = recent ? item.candidateCount : item.savedPlaceCount;

  return (
    <Pressable
      testID={`post-history-card-${key}`}
      style={styles.card}
      accessibilityRole={pressable ? 'button' : undefined}
      accessible
      accessibilityLabel={[title, platform, translateText(status), time, count === null ? null : translateText(`장소 ${count}개`)].filter(Boolean).join(', ')}
      accessibilityState={{ busy: opening }}
      disabled={!active || !pressable || opening}
      onPress={onOpen}
    >
      <ContentImage uri={item.thumbnailUrl} active={active} label="게시글 미리보기" style={styles.thumbnail} accessible={false} />
      <View style={styles.cardCopy}>
        <Text translate={false} numberOfLines={2} style={styles.cardTitle}>{title}</Text>
        <Text style={styles.cardStatus}>{opening ? '여는 중' : status}</Text>
        <Text translate={false} style={styles.meta}>
          {[platform, translateText(recent ? `접수 ${time}` : `저장 ${time}`), count === null ? null : translateText(`장소 ${count}개`)].filter(Boolean).join(' · ')}
        </Text>
      </View>
    </Pressable>
  );
}

type Row =
  | { key: string; type: 'notice'; label: string }
  | { key: string; type: 'heading'; kind: ExtractionHistoryKind }
  | { key: string; type: 'status'; kind: ExtractionHistoryKind }
  | { key: string; type: 'cards'; items: readonly HistoryItem[] };

function rowsFor(snapshot: HistorySnapshot): Row[] {
  const rows: Row[] = snapshot.notice ? [{ key: 'notice', type: 'notice', label: notices[snapshot.notice] }] : [];
  for (const kind of ['recent', 'saved'] as const) {
    rows.push({ key: `${kind}-heading`, type: 'heading', kind });
    const items = kind === 'recent' ? snapshot.lanes.recent.items : visibleSavedItems(snapshot);
    for (let i = 0; i < items.length; i += 2) {
      const first = items[i]!;
      rows.push({
        key: `${kind}-${'jobId' in first ? first.jobId : first.sourceId}`,
        type: 'cards',
        items: items.slice(i, i + 2),
      });
    }
    rows.push({ key: `${kind}-status`, type: 'status', kind });
  }
  return rows;
}

export function HistoryList({ session, snapshot, nativeSheet, expanded, active, header, onScroll }: {
  session: PostExtractionHistorySession;
  snapshot: HistorySnapshot;
  nativeSheet: boolean;
  expanded: boolean;
  active: boolean;
  header?: ReactNode;
  onScroll(offset: number): void;
}) {
  const List = nativeSheet ? NativeMapSheetList : FlatList;
  const list = useRef<FlatList<Row>>(null);
  const initialOffset = useRef(session.scrollOffset);
  return (
    <List<Row>
      testID="post-history-list"
      ref={list}
      data={rowsFor(snapshot)}
      keyExtractor={row => row.key}
      ListHeaderComponent={header == null ? undefined : <View>{header}</View>}
      ListHeaderComponentStyle={styles.sticky}
      stickyHeaderIndices={header == null ? undefined : [0]}
      scrollEnabled={nativeSheet || expanded}
      scrollEventThrottle={16}
      onContentSizeChange={(_width, height) => {
        if (initialOffset.current > 0 && height > initialOffset.current) {
          list.current?.scrollToOffset({ offset: initialOffset.current, animated: false });
          initialOffset.current = 0;
        }
      }}
      onScroll={event => {
        const offset = event.nativeEvent.contentOffset.y;
        onScroll(offset);
        if (active && initialOffset.current === 0) session.scrollOffset = offset;
      }}
      contentContainerStyle={styles.rows}
      renderItem={({ item: row }) => {
        if (row.type === 'notice') return <Status label={row.label} />;
        if (row.type === 'heading')
          return (
            <Text accessibilityRole="header" style={styles.sectionTitle}>
              {row.kind === 'recent' ? '최근 추출' : '저장한 게시글'}
            </Text>
          );
        if (row.type === 'cards')
          return (
            <View style={styles.pair}>
              {row.items.map(item => (
                <HistoryCard key={'jobId' in item ? item.jobId : item.sourceId}
                  item={item}
                  active={active}
                  opening={'jobId' in item && snapshot.openingJob === item.jobId}
                  onOpen={() => session.open(item)}
                />
              ))}
            </View>
          );
        const lane = snapshot.lanes[row.kind];
        if (lane.phase === 'idle' || lane.phase === 'loading') return <Status label="불러오는 중" busy />;
        if (lane.phase === 'loading-more') return <Status label="더 불러오는 중" busy />;
        if (lane.phase === 'error' || lane.phase === 'more-error')
          return (
            <Status label={lane.phase === 'error' ? '목록을 불러오지 못했어요.' : '다음 목록을 불러오지 못했어요.'}>
              <Action label="다시 시도" testID={`post-history-retry-${row.kind}`}
                onPress={() => session.readLane(row.kind, lane.phase === 'more-error')} />
            </Status>
          );
        if (lane.cursor !== null)
          return <Action label="더 보기" testID={`post-history-more-${row.kind}`} onPress={() => session.readLane(row.kind, true)} />;
        if (row.kind === 'recent' ? lane.items.length === 0 : visibleSavedItems(snapshot).length === 0)
          return <Status label={row.kind === 'recent' ? '아직 추출한 게시글이 없어요.' : '여기에 표시할 저장 게시글이 없어요.'} />;
        return null;
      }}
    />
  );
}

export function HistorySourceScreen({ detail, session, navigation, active, topInset }: {
  detail: NonNullable<HistorySnapshot['detail']>;
  session: PostExtractionHistorySession;
  navigation?: PageNavigation;
  active: boolean;
  topInset: number;
}) {
  const back = usePageBack(navigation, { onBack: session.closeSource, disabled: !active });
  useEffect(() => {
    if (!active || navigation) return;
    const listener = BackHandler.addEventListener('hardwareBackPress', () => { back(); return true; });
    return () => listener.remove();
  }, [active, back, navigation]);
  const source = detail.value;
  return (
    <View
      style={[styles.page, { paddingTop: topInset }]}
      testID="post-history-source"
      accessibilityViewIsModal={active}
      accessibilityElementsHidden={!active}
      importantForAccessibility={active ? 'auto' : 'no-hide-descendants'}
      pointerEvents={active ? 'auto' : 'none'}
    >
      <View style={styles.pageHeader}>
        <Pressable accessibilityRole="button" accessibilityLabel={translateText('뒤로 가기')} testID="post-history-back"
          onPress={back} style={styles.back}>
          <Text style={styles.backText} translate={false}>‹</Text>
        </Pressable>
        <Text accessibilityRole="header" style={styles.pageHeading}>저장한 게시글</Text>
      </View>
      <ScrollView contentContainerStyle={styles.pageBody}>
        {source ? (
          <>
            <ContentImage uri={source.thumbnailUrl} active={active} label="게시글 미리보기" style={styles.hero} accessible={false} />
            <Text accessibilityRole="header" translate={false} style={styles.sourceTitle}>{postTitle(source.title)}</Text>
            <Text translate={false} style={styles.secondary}>{platformLabel(source.platform)}</Text>
            <Text accessibilityRole="header" style={styles.sectionTitle}>{`연결된 장소 ${source.savedPlaceCount}개`}</Text>
            {source.places.map(place => (
              <Pressable accessibilityRole="button" key={place.cardId} testID={`post-history-place-${place.cardId}`}
                onPress={() => session.openPlace(place.cardId)} style={styles.place}>
                <View style={styles.placeCopy}>
                  <Text translate={false} style={styles.cardTitle}>{place.displayName}</Text>
                  {place.address ? <Text translate={false} style={styles.secondary}>{place.address}</Text> : null}
                </View>
                <Text style={styles.secondary} translate={false} accessible={false}>›</Text>
              </Pressable>
            ))}
          </>
        ) : null}
        {detail.phase === 'loading' || detail.phase === 'loading-more' ? <Status label="저장한 장소를 불러오는 중" busy /> : null}
        {detail.phase === 'error' || detail.phase === 'more-error' ? (
          <Status label="저장한 장소를 불러오지 못했어요.">
            <Action label="다시 시도" onPress={() => session.loadDetail(detail.phase === 'more-error')} />
          </Status>
        ) : null}
        {detail.phase === 'ready' && source?.nextCursor
          ? <Action label="더 보기" onPress={() => session.loadDetail(true)} />
          : null}
      </ScrollView>
    </View>
  );
}

const styles = StyleSheet.create({
  sticky: { backgroundColor: tokens.page },
  rows: { paddingBottom: 24 },
  sectionTitle: { color: tokens.textPrimary, fontSize: 17, fontWeight: '700', marginTop: 10, marginBottom: 12 },
  pair: { flexDirection: 'row', gap: 12, marginBottom: 12 },
  card: { width: '48%', flexShrink: 1, borderRadius: 14, overflow: 'hidden', backgroundColor: tokens.page, borderWidth: 1, borderColor: tokens.borderSubtle },
  thumbnail: { width: '100%', aspectRatio: 1.15, backgroundColor: '#F1E7DC' },
  cardCopy: { padding: 10, gap: 3 },
  cardTitle: { color: tokens.textPrimary, fontSize: 15, fontWeight: '700' },
  cardStatus: { color: tokens.textPrimary, fontSize: 12, fontWeight: '600' },
  meta: { color: tokens.textSecondary, fontSize: 12 },
  secondary: { color: tokens.textSecondary, fontSize: 14 },
  status: { alignItems: 'center', paddingVertical: 13, gap: 7 },
  action: { minHeight: 44, justifyContent: 'center', alignItems: 'center', paddingHorizontal: 15, borderRadius: 10, backgroundColor: '#F1E7DC', alignSelf: 'center', marginBottom: 8 },
  actionText: { color: tokens.textPrimary, fontSize: 14, fontWeight: '600' },
  page: { flex: 1, backgroundColor: tokens.page },
  pageHeader: { paddingHorizontal: 12, minHeight: 56, flexDirection: 'row', alignItems: 'center', gap: 6, borderBottomColor: tokens.borderSubtle, borderBottomWidth: StyleSheet.hairlineWidth },
  back: { minWidth: 44, minHeight: 44, alignItems: 'center', justifyContent: 'center' },
  backText: { fontSize: 28, color: tokens.textPrimary },
  pageHeading: { color: tokens.textPrimary, fontSize: 18, fontWeight: '700', flex: 1, paddingVertical: 8 },
  pageBody: { padding: 20, paddingBottom: 48, gap: 10 },
  hero: { width: '100%', aspectRatio: 1.85, borderRadius: 16, overflow: 'hidden', backgroundColor: '#F1E7DC' },
  sourceTitle: { color: tokens.textPrimary, fontSize: 22, fontWeight: '700', marginTop: 5 },
  place: { flexDirection: 'row', alignItems: 'center', gap: 14, minHeight: 64, padding: 13, borderColor: tokens.borderSubtle, borderWidth: 1, borderRadius: 11 },
  placeCopy: { flex: 1, gap: 4 },
});
