import { useMemo } from 'react';
import { ActivityIndicator, Pressable, SectionList, StyleSheet, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { nativePlaceCandidateTokens } from '@pinpop/design-system/native';
import { myRoomColors } from '../../components/ui/my-room-colors';
import { ListSeparator } from '../../components/ui/list-separator';
import { translateText } from '../../components/ui/localization';
const c = {
  ...nativePlaceCandidateTokens,
  surface: myRoomColors.paper,
  page: myRoomColors.page,
  textPrimary: myRoomColors.ink,
  textSecondary: myRoomColors.muted,
  brand: '#BC724B',
};
import { FeatureHeader } from '../../components/layout/feature-header';
import { usePageBack, type PageNavigation } from '../../components/layout/page-navigation';
import { Button, Text } from '../../components/ui';
import { DpIcon } from '../../components/ui/dp-icon';
import {
  extractionNotificationRows,
  extractionNotificationTime,
  type ExtractionNotificationRow,
} from './extraction-notification-model';
import type { useExtractionQueue } from './use-extraction-queue';
import { canManuallyRecoverExtractionJob } from './extraction-job-model';

type Queue = ReturnType<typeof useExtractionQueue>;

export function ExtractionNotificationScreen({
  queue,
  authenticated,
  onRequireAuth,
  onClose,
  navigation,
}: {
  readonly queue: Queue;
  readonly authenticated: boolean;
  readonly onRequireAuth: () => void;
  readonly onClose: () => void;
  readonly navigation?: PageNavigation;
}) {
  const back = usePageBack(navigation, { onBack: onClose });
  const insets = useSafeAreaInsets();
  const rows = useMemo(
    () =>
      extractionNotificationRows(
        queue.state,
        queue.notificationItems,
        queue.pollingExhaustedJobIds,
        queue.unavailableResultKeys,
      ),
    [
      queue.state,
      queue.notificationItems,
      queue.pollingExhaustedJobIds,
      queue.unavailableResultKeys,
    ],
  );
  const unread = queue.notificationSummary?.unreadCount ?? rows.filter((row) => row.unread).length;
  const visible = rows;
  const today = new Date().toDateString();
  const sections = [
    {
      title: '오늘',
      data: visible.filter((row) => new Date(row.occurredAt).toDateString() === today),
    },
    {
      title: '이전',
      data: visible.filter((row) => new Date(row.occurredAt).toDateString() !== today),
    },
  ].filter((section) => section.data.length > 0);
  const observedUnread = visible.flatMap((row) =>
    row.unread && row.notification ? [row.notification] : [],
  );
  const error = queue.notificationError || queue.state.kind === 'error';
  const loading = queue.state.kind === 'loading';

  const activate = (row: ExtractionNotificationRow) => {
    if (isActive(row) || (row.job && canManuallyRecoverExtractionJob(row.job))) {
      queue.openResolvedJob(row.jobId);
      return;
    }
    if (row.action === 'RETRY' && row.job) {
      if (row.notification?.unread) queue.markNotificationsRead([row.notification]);
      queue.retry(row.job);
      return;
    }
    if (row.action === 'REFRESH') {
      queue.refresh();
      return;
    }
    if (row.notification) queue.openNotification(row.notification);
    else if (row.action === 'RESULT') queue.openResolvedJob(row.jobId);
  };

  return (
    <View
      style={[styles.root, { paddingLeft: insets.left, paddingRight: insets.right }]}
      testID="extraction-notification-screen"
    >
      <FeatureHeader
        appearance="my-room"
        title="알림"
        leading={
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={translateText('알림 닫기')}
            onPress={back}
            style={styles.back}
          >
            <DpIcon name="back" />
          </Pressable>
        }
      />
      {!authenticated ? (
        <View style={styles.empty}>
          <Text style={styles.heading}>로그인하고 추출 소식을 확인하세요</Text>
          <Button label="로그인하기" onPress={onRequireAuth} />
        </View>
      ) : (
        <>
          <View style={styles.readAllRow}>
            <Text style={styles.firstSectionTitle}>{sections[0]?.title}</Text>
            <Pressable
              accessibilityRole="button"
              accessibilityState={{
                disabled: observedUnread.length === 0 || queue.notificationReadBusy,
              }}
              disabled={observedUnread.length === 0 || queue.notificationReadBusy}
              onPress={() => queue.markNotificationsRead(observedUnread)}
              style={styles.readAll}
            >
              <Text
                style={[
                  styles.action,
                  (observedUnread.length === 0 || queue.notificationReadBusy) && styles.disabled,
                ]}
              >
                {queue.notificationReadBusy
                  ? '읽음 처리 중'
                  : unread === 0 && !loading && !error
                    ? '읽음 완료'
                    : queue.notificationNextCursor
                      ? '목록 읽음'
                      : '모두 읽음'}
              </Text>
            </Pressable>
          </View>
          {queue.notificationReadError ? (
            <Text accessibilityRole="alert" style={styles.error}>
              읽음 처리에 실패했어요. 다시 시도해 주세요.
            </Text>
          ) : null}
          {queue.actionError ? (
            <Text accessibilityRole="alert" style={styles.error}>
              {queue.actionError}
            </Text>
          ) : null}
          {error ? (
            <View style={styles.notice}>
              <Text style={styles.detail}>최신 알림을 불러오지 못했어요.</Text>
              <Button label="새로고침" variant="tertiary" onPress={queue.refresh} />
            </View>
          ) : null}
          <View style={styles.listContainer}>
            <SectionList
              sections={sections}
              keyExtractor={(row) => row.jobId}
              stickySectionHeadersEnabled={false}
              refreshing={false}
              onRefresh={queue.refresh}
              contentContainerStyle={[
                styles.list,
                visible.length === 0 && styles.emptyList,
                {
                  paddingBottom: 24 + insets.bottom,
                },
              ]}
              showsVerticalScrollIndicator={false}
              scrollIndicatorInsets={{ bottom: insets.bottom }}
              contentInsetAdjustmentBehavior="never"
              renderSectionHeader={({ section }) =>
                section === sections[0] ? null : (
                  <Text style={styles.sectionTitle}>{section.title}</Text>
                )
              }
              renderItem={({ item }) => (
                <ExtractionNotificationCard row={item} onPress={() => activate(item)} />
              )}
              ItemSeparatorComponent={ListSeparator}
              ListEmptyComponent={
                visible.length > 0 || loading || error ? null : (
                  <View style={styles.empty}>
                    <View style={styles.emptyIcon}>
                      <DpIcon name="bell" size={28} />
                    </View>
                    <Text style={styles.emptyTitle}>
                      {queue.notificationNextCursor
                        ? '이 목록에는 소식이 없어요'
                        : '아직 알림이 없어요'}
                    </Text>
                    <Text style={styles.emptyDetail}>
                      {'링크를 공유하면 추출 과정과\n완료된 장소 후보를 여기에서 확인할 수 있어요.'}
                    </Text>
                  </View>
                )
              }
              ListFooterComponent={
                queue.notificationNextCursor ||
                (queue.state.kind === 'ready' && queue.state.nextCursor) ? (
                  <View style={styles.footer}>
                    <Text style={styles.detail}>이전 알림을 더 확인할 수 있어요.</Text>
                    {queue.notificationNextCursor ? (
                      <Button
                        label={queue.notificationLoadingMore ? '불러오는 중' : '이전 알림 더 보기'}
                        disabled={queue.notificationLoadingMore || loading}
                        variant="secondary"
                        onPress={queue.loadMoreNotifications}
                      />
                    ) : null}
                    {queue.state.kind === 'ready' && queue.state.nextCursor ? (
                      <Button
                        label="이전 추출 작업 더 보기"
                        variant="secondary"
                        onPress={queue.loadMore}
                      />
                    ) : null}
                  </View>
                ) : visible.length > 0 && !loading && !error ? (
                  <Text style={styles.endOfList}>알림을 모두 확인했어요</Text>
                ) : null
              }
            />
          </View>
        </>
      )}
      {authenticated && loading && (
        <View style={styles.loadingOverlay} pointerEvents="none">
          <ActivityIndicator accessibilityLabel={translateText('알림 불러오는 중')} color={myRoomColors.primary} />
        </View>
      )}
    </View>
  );
}

function isActive(row: ExtractionNotificationRow) {
  return row.status === 'PROCESSING' || row.status === 'QUEUED';
}

export function ExtractionNotificationCard({
  row,
  onPress,
}: {
  readonly row: ExtractionNotificationRow;
  readonly onPress: () => void;
}) {
  const recovery = row.job !== undefined && canManuallyRecoverExtractionJob(row.job);
  const interactive = recovery || row.notification?.kind === 'FAILED' || isActive(row) || row.action !== 'NONE' || row.unread;
  return (
    <Pressable
      // NativeWind 4 flattens function-valued styles to {}; let RN resolve pressed styles.
      cssInterop={false}
      accessibilityRole={interactive ? 'button' : undefined}
      disabled={!interactive}
      accessibilityLabel={`${row.unread ? translateText('읽지 않음, ') : ''}${translateText(row.label)}, ${translateText(row.title)}, ${translateText(row.detail)}`}
      accessibilityHint={
        recovery ? translateText('직접 찾기로 저장할 수 있는지 현재 추출 상태를 확인합니다') : row.action === 'RESULT'
          ? translateText('장소 후보 선택 화면으로 이동합니다')
          : row.action === 'RETRY'
            ? translateText('추출을 다시 시도합니다')
            : undefined
      }
      onPress={onPress}
      style={({ pressed }) => [
        styles.card,
        row.unread && styles.unreadCard,
        pressed && styles.pressed,
      ]}
    >
      <View style={styles.iconWell}>
        <DpIcon name="bell" size={20} />
      </View>
      <View style={styles.copy}>
        <View style={styles.titleRow}>
          <Text style={styles.cardTitle}>{row.title}</Text>
          {row.unread ? <View style={styles.unreadDot} /> : null}
        </View>
        {row.status !== 'READY' ? <Text style={styles.cardDetail}>{row.detail}</Text> : null}
        <View style={styles.meta}>
          <Text style={styles.detail}>{extractionNotificationTime(row.occurredAt)}</Text>
          {recovery || row.action !== 'NONE' ? (
            <Text style={styles.action}>
              {recovery ? '장소 확인하기 →' : row.action === 'RESULT'
                ? '장소 선택하기 →'
                : row.action === 'RETRY'
                  ? '다시 시도 →'
                  : '상태 새로고침 →'}
            </Text>
          ) : null}
        </View>
      </View>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1, backgroundColor: c.surface },
  back: { width: 48, height: 48, alignItems: 'center', justifyContent: 'center' },
  heading: { color: c.textPrimary, fontSize: 18, lineHeight: 26, fontWeight: '700' },
  detail: { color: c.textSecondary, fontSize: 12, lineHeight: 18 },
  readAllRow: {
    paddingHorizontal: 24,
    paddingTop: 12,
    flexDirection: 'row',
    justifyContent: 'space-between',
    alignItems: 'center',
  },
  firstSectionTitle: { fontSize: 12, lineHeight: 18, fontWeight: '700', color: c.textSecondary },
  readAll: { minHeight: 44, justifyContent: 'center' },
  disabled: { color: c.textTertiary },
  listContainer: { flex: 1 },
  loadingOverlay: {
    position: 'absolute',
    top: 0,
    right: 0,
    bottom: 0,
    left: 0,
    alignItems: 'center',
    justifyContent: 'center',
  },
  list: { paddingTop: 0 },
  emptyList: { flexGrow: 1 },
  sectionTitle: {
    paddingHorizontal: 24,
    paddingTop: 16,
    paddingBottom: 12,
    fontSize: 12,
    lineHeight: 18,
    fontWeight: '700',
    color: c.textSecondary,
  },
  card: {
    flexDirection: 'row',
    alignItems: 'flex-start',
    paddingHorizontal: 24,
    paddingVertical: 16,
    gap: 12,
    backgroundColor: c.surface,
  },
  unreadCard: { backgroundColor: '#FBF6F0' },
  iconWell: {
    width: 40,
    height: 40,
    borderRadius: 20,
    backgroundColor: c.page,
    alignItems: 'center',
    justifyContent: 'center',
  },
  unreadDot: { width: 6, height: 6, borderRadius: 3, backgroundColor: c.brand },
  copy: { flex: 1, minWidth: 0, gap: 4 },
  titleRow: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  meta: {
    flexDirection: 'row',
    justifyContent: 'space-between',
    alignItems: 'center',
    gap: 8,
    flexWrap: 'wrap',
    minHeight: 26,
  },
  cardTitle: {
    flex: 1,
    fontSize: 15,
    lineHeight: 22,
    fontWeight: '700',
    color: c.textPrimary,
  },
  cardDetail: { color: c.textSecondary, fontSize: 14, lineHeight: 20 },
  action: { color: c.brand, fontSize: 12, lineHeight: 18 },
  pressed: { opacity: 0.75 },
  empty: { flex: 1, justifyContent: 'center', alignItems: 'center', gap: 16, padding: 24 },
  emptyIcon: {
    width: 64,
    height: 64,
    borderRadius: 32,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: c.page,
  },
  emptyTitle: {
    fontSize: 18,
    lineHeight: 26,
    fontWeight: '700',
    textAlign: 'center',
    color: c.textPrimary,
  },
  emptyDetail: { fontSize: 14, lineHeight: 20, textAlign: 'center', color: c.textSecondary },
  notice: { marginHorizontal: 24, padding: 16, gap: 8, borderRadius: 16, backgroundColor: c.page },
  error: {
    paddingHorizontal: 24,
    paddingBottom: 8,
    fontSize: 12,
    lineHeight: 18,
    color: c.errorInk,
  },
  footer: { gap: 12, alignItems: 'center', padding: 24 },
  endOfList: {
    color: c.textSecondary,
    fontSize: 12,
    lineHeight: 18,
    textAlign: 'center',
    padding: 24,
  },
});
