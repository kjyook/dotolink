import type { Ref } from 'react';
import {
  Pressable,
  StyleSheet,
  View,
  useWindowDimensions,
  type View as NativeView,
} from 'react-native';
import { Image } from 'expo-image';
import { getSavedPlaceVisitFootprintCount } from '@pinpop/shared/saved-place-library-ux';
import { Text } from '../../components/ui';
import type { NativeMyHomeController, MyHomeSnapshot } from './home-controller';
import { HomeAction, HomeChevron, homeColors, homeStyles as styles } from './home-ui';
import { displayLocale, translateText } from '../../components/ui/localization';

/** Exact Figma vector; a single card, not ten tiny interactive targets. */
export function SquirrelPaw({
  filled,
  right = false,
  compact = false,
}: {
  readonly filled: boolean;
  readonly right?: boolean;
  readonly compact?: boolean;
}) {
  return (
    <View
      style={[visitStyles.pawSlot, compact && { width: 20, height: 25.714 }]}
      accessible={false}
      importantForAccessibility="no-hide-descendants"
    >
      <Image
        source={
          filled
            ? require('./assets/squirrel-paw-filled.svg')
            : require('./assets/squirrel-paw-empty.svg')
        }
        contentFit="contain"
        accessible={false}
        testID={filled ? 'visit-paw-filled' : 'visit-paw-empty'}
        style={[
          visitStyles.paw,
          {
            opacity: 0.88,
            transform: [{ rotate: right ? '8deg' : '-8deg' }, { scale: compact ? 5 / 7 : 1 }],
          },
        ]}
      />
    </View>
  );
}

export function VisitCounts({
  state,
  onRetry,
}: {
  readonly state: MyHomeSnapshot;
  readonly onRetry: () => void;
}) {
  return (
    <View style={{ gap: 12 }}>
      <View style={styles.countRow}>
        {(['visited', 'saved'] as const).map((key) => (
          <View key={key} style={visitStyles.stat}>
            <View style={visitStyles.numberRow}>
              <Text style={visitStyles.statValue}>
                {state.countsPhase === 'ready' ? state.counts?.[key].toLocaleString(displayLocale()) : '—'}
              </Text>
              <Text style={styles.caption}>곳</Text>
            </View>
            <Text style={styles.caption}>{key === 'visited' ? '방문한 장소' : '저장한 장소'}</Text>
          </View>
        ))}
      </View>
      {state.countsPhase === 'loading' && (
        <Text style={styles.caption}>방문 기록을 불러오고 있어요.</Text>
      )}
      {state.countsPhase === 'error' && (
        <>
          <Text style={styles.caption}>장소 수를 확인하지 못했어요.</Text>
          <HomeAction label="장소 수 다시 확인" variant="secondary" onPress={onRetry} />
        </>
      )}
    </View>
  );
}

export function VisitFootprints({
  state,
  onOpen,
  onRetry,
  entryRef,
  compact = false,
}: {
  readonly state: MyHomeSnapshot;
  readonly onOpen?: () => void;
  readonly onRetry: () => void;
  readonly entryRef?: Ref<NativeView>;
  readonly compact?: boolean;
}) {
  const ready = state.recentVisitsPhase === 'ready' && state.recentVisits !== null;
  const count = ready
    ? getSavedPlaceVisitFootprintCount(state.recentVisits!.totalVisitCount)
    : null;
  if (compact) return <CompactVisitFootprints {...{ state, count, onOpen, onRetry, entryRef }} />;
  const title = '나의 발자국 수첩';
  const content = (
    <>
      <View style={[styles.alignedRow, { minHeight: 24 }]}>
        <Text style={[styles.sectionTitle, { flex: 1 }]}>{title}</Text>
        <Text style={visitStyles.boardCount}>{count === null ? '— / 10' : `${count} / 10`}</Text>
      </View>
      {count === null ? (
        <View style={visitStyles.loading}>
          <Text accessibilityLiveRegion="polite" style={styles.hint}>
            {state.recentVisitsPhase === 'loading'
              ? '발자국을 불러오고 있어요.'
              : state.recentVisitsPhase === 'unavailable'
                ? '발자국 기록을 잠시 확인할 수 없어요.'
                : '발자국을 불러오지 못했어요.'}
          </Text>
        </View>
      ) : (
        <View style={visitStyles.boardPaws} testID="visit-footprint-board">
          {Array.from({ length: 2 }, (_, row) => (
            <View key={row} style={visitStyles.pawRow}>
              {Array.from({ length: 5 }, (_, col) => {
                const index = row * 5 + col;
                return (
                  <View key={col} style={visitStyles.pawCell}>
                    <SquirrelPaw filled={index < count} />
                  </View>
                );
              })}
            </View>
          ))}
        </View>
      )}
      {!ready && state.recentVisitsPhase !== 'loading' && (
        <HomeAction label="발자국 다시 확인" variant="secondary" onPress={onRetry} />
      )}
    </>
  );
  return ready && onOpen ? (
    <Pressable
      ref={entryRef}
      accessibilityRole="button"
      accessibilityLabel={`${translateText(title)}, ${translateText(`누적 ${state.recentVisits!.totalVisitCount}회 방문, 현재 판 ${count}/10. 최근 방문 보기`)}`}
      onPress={onOpen}
      style={[styles.card, visitStyles.board]}
    >
      {content}
    </Pressable>
  ) : (
    <View style={[styles.card, visitStyles.board]}>{content}</View>
  );
}

/** Reserve the same title/count row and status slot in every landing-card state. */
function CompactVisitFootprints({
  state,
  count,
  onOpen,
  onRetry,
  entryRef,
}: {
  state: MyHomeSnapshot;
  count: number | null;
  onOpen?: () => void;
  onRetry: () => void;
  entryRef?: Ref<NativeView>;
}) {
  const { fontScale } = useWindowDimensions();
  const ready = count !== null;
  const loading = !ready && state.recentVisitsPhase === 'loading';
  const largeText = fontScale > 1.3;
  const headerHeight = Math.max(26, (largeText ? 44 : 24) * fontScale);
  const statusHeight = Math.max(44, 40 * fontScale);
  const height = 24 + 8 + headerHeight + statusHeight;
  const cardStyle = [styles.card, visitStyles.compactCard, { height }];
  const content = (
    <>
      <View style={[styles.alignedRow, { height: headerHeight }]}>
        <SquirrelPaw filled compact />
        <View
          style={[
            visitStyles.titleSummary,
            largeText && { flexDirection: 'column', alignItems: 'flex-start', gap: 4 },
          ]}
        >
          <Text style={styles.sectionTitle}>나의 발자국</Text>
          {loading ? (
            <View style={visitStyles.countPlaceholder} accessible={false} />
          ) : (
            <Text
              style={[styles.caption, { flexShrink: 1 }]}
              numberOfLines={1}
              adjustsFontSizeToFit
              minimumFontScale={0.5}
            >
              {ready
                ? `총 ${state.recentVisits!.totalVisitCount.toLocaleString(displayLocale())}회 방문`
                : '총 방문 횟수 미확인'}
            </Text>
          )}
        </View>
        <HomeChevron />
      </View>
      <View style={[visitStyles.compactStatus, { height: statusHeight }]}>
        {ready || loading ? (
          <View style={visitStyles.paws} testID="visit-footprint-board">
            {Array.from({ length: 10 }, (_, i) => (
              <View key={i} style={visitStyles.compactPawCell}>
                <SquirrelPaw filled={ready && i < count} compact />
              </View>
            ))}
          </View>
        ) : (
          <View style={visitStyles.failureRow}>
            <Text
              accessibilityLiveRegion="polite"
              style={[styles.caption, { flex: 1 }]}
              numberOfLines={2}
            >
              {state.recentVisitsPhase === 'unavailable'
                ? '발자국 기록을 잠시 확인할 수 없어요.'
                : '발자국을 불러오지 못했어요.'}
            </Text>
            <Pressable
              accessibilityRole="button"
              accessibilityLabel={translateText('발자국 다시 확인')}
              onPress={onRetry}
              style={visitStyles.retry}
            >
              <Text style={visitStyles.retryLabel}>다시 확인</Text>
            </Pressable>
          </View>
        )}
      </View>
    </>
  );
  return ready && onOpen ? (
    <Pressable
      testID="landing-footprints"
      ref={entryRef}
      accessibilityRole="button"
      accessibilityLabel={`${translateText('나의 발자국')}, ${translateText(`누적 ${state.recentVisits!.totalVisitCount}회 방문, 현재 판 ${count}/10. 최근 방문 보기`)}`}
      onPress={onOpen}
      style={cardStyle}
    >
      {content}
    </Pressable>
  ) : (
    <View
      testID="landing-footprints"
      style={cardStyle}
      accessible={loading}
      accessibilityLabel={loading ? translateText('나의 발자국, 발자국 불러오는 중') : undefined}
      accessibilityState={{ busy: loading }}
    >
      {content}
    </View>
  );
}

export function RecentVisitsContent({
  state,
  controller,
  onOpenCard,
}: {
  readonly state: MyHomeSnapshot;
  readonly controller: NativeMyHomeController;
  readonly onOpenCard?: (cardId: string) => void;
}) {
  const visits = state.recentVisits?.visits.slice().reverse() ?? [];
  const { fontScale } = useWindowDimensions();
  return (
    <>
      <Text accessibilityRole="header" style={visitStyles.heading}>
        {fontScale > 1.3 ? '차곡차곡,\n나의 발걸음' : '차곡차곡, 나의 발걸음'}
      </Text>
      <VisitCounts state={state} onRetry={() => void controller.refreshActivity()} />
      <VisitFootprints state={state} onRetry={() => void controller.refreshActivity()} />
      <View style={visitStyles.recent}>
        <Text accessibilityRole="header" style={styles.sectionTitle}>
          최근에 남긴 발걸음
        </Text>
        {state.recentVisitsPhase === 'ready' &&
          (visits.length ? (
            visits.map((visit) => (
              <Pressable
                key={visit.visitId}
                accessibilityRole="button"
                accessibilityLabel={`${visit.displayName}, ${new Date(visit.visitedAt).toLocaleString(displayLocale())}, ${translateText('장소 상세 보기')}`}
                accessibilityState={{ disabled: !onOpenCard }}
                disabled={!onOpenCard}
                style={[styles.card, visitStyles.visit]}
                onPress={() => onOpenCard?.(visit.cardId)}
              >
                <SquirrelPaw filled />
                <View style={styles.rowCopy}>
                  <Text style={visitStyles.placeName} translate={false}>{visit.displayName}</Text>
                  <Text style={styles.caption}>
                    {new Date(visit.visitedAt).toLocaleDateString(displayLocale(), {
                      month: 'long',
                      day: 'numeric',
                    })}
                    {' · '}
                    {new Date(visit.visitedAt).toLocaleTimeString(displayLocale(), {
                      hour: 'numeric',
                      minute: '2-digit',
                      hour12: true,
                    })}
                  </Text>
                </View>
                <HomeChevron />
              </Pressable>
            ))
          ) : (
            <View style={styles.card}>
              <Text style={styles.hint}>
                {state.recentVisits?.totalVisitCount
                  ? '보관 중인 장소의 최근 방문이 없어요. 이미 남긴 발자국은 그대로예요.'
                  : '아직 남긴 방문 기록이 없어요. 장소에서 다녀왔어요를 눌러 첫 발자국을 남겨보세요.'}
              </Text>
            </View>
          ))}
      </View>
      <Text style={visitStyles.retentionNote}>
        보관함에서 지운 장소는 목록에서 숨겨져요.{'\n'}이미 남긴 발자국은 그대로 간직해요.
      </Text>
    </>
  );
}
const visitStyles = StyleSheet.create({
  compactCard: {
    borderWidth: 0,
    borderRadius: 20,
    paddingHorizontal: 16,
    paddingVertical: 12,
    gap: 8,
  },
  countPlaceholder: {
    width: 96,
    maxWidth: '45%',
    height: 8,
    borderRadius: 4,
    backgroundColor: homeColors.borderSubtle,
  },
  titleSummary: { flex: 1, minWidth: 0, flexDirection: 'row', alignItems: 'center', gap: 8 },
  compactStatus: { justifyContent: 'center' },
  failureRow: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  retry: {
    minHeight: 44,
    minWidth: 64,
    justifyContent: 'center',
    alignItems: 'center',
    paddingHorizontal: 8,
  },
  retryLabel: { color: homeColors.brand, fontSize: 12, lineHeight: 18, fontWeight: '700' },
  pawSlot: {
    width: 28,
    flexShrink: 0,
    height: 36,
    justifyContent: 'center',
    alignItems: 'center',
  },
  paw: { width: 22.0004, height: 22.0025, opacity: 0.88 },
  paws: { flexDirection: 'row', width: '100%', justifyContent: 'space-between', gap: 4 },
  compactPawCell: { flex: 1, alignItems: 'center' },
  board: { padding: 16, paddingBottom: 10, minHeight: 160, gap: 12 },
  boardPaws: { gap: 8 },
  pawRow: { flexDirection: 'row', justifyContent: 'space-between', gap: 4 },
  pawCell: {
    width: 48,
    maxWidth: '20%',
    height: 44,
    justifyContent: 'center',
    alignItems: 'center',
  },
  heading: { fontSize: 22, lineHeight: 31, fontWeight: '700', color: homeColors.textPrimary },
  boardCount: { fontSize: 13, lineHeight: 18, fontWeight: '700', color: homeColors.brand },
  stat: {
    flex: 1,
    minWidth: 110,
    minHeight: 80,
    paddingHorizontal: 16,
    paddingVertical: 12,
    gap: 2,
    backgroundColor: homeColors.surface,
    borderRadius: 16,
  },
  statValue: { fontSize: 28, lineHeight: 36, fontWeight: '700', color: homeColors.textPrimary },
  recent: { gap: 8 },
  retentionNote: { fontSize: 11, lineHeight: 16, color: homeColors.textSecondary, marginTop: 16 },
  numberRow: { flexDirection: 'row', alignItems: 'baseline', flexWrap: 'wrap', gap: 4 },
  loading: { minHeight: 96, justifyContent: 'center' },
  visit: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 12,
    minHeight: 76,
    padding: 16,
    borderRadius: 16,
  },
  placeName: { fontSize: 14, lineHeight: 20, fontWeight: '700', color: homeColors.textPrimary },
});
