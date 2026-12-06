import {hybridFixtureJob, savedCompletion, partialCompletion, unavailableCompletion} from './hybrid-job.test-fixtures';
vi.mock('expo-image', () => ({ Image: 'Image' }));
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { ExtractionJob, ExtractionNotificationItem } from '@pinpop/shared/extraction-job';
import { nativePlaceCandidateTokens as c } from '@pinpop/design-system/native';
import { myRoomColors } from '../../components/ui/my-room-colors';
import type { ExtractionQueueState } from './extraction-job-model';
import type { useExtractionQueue } from './use-extraction-queue';
import { createNativeStyleInteropProbe } from '../../components/ui/native-style-interop.test-helper';
import { createExtractionBannerStyleProbe } from './extraction-banner-native-runtime.test-helper';
import { Text as ProductionText } from '../../components/ui/text';

const hooks = vi.hoisted(() => {
  const states: unknown[] = [];
  let index = 0;
  return {
    reset() {
      states.length = 0;
      index = 0;
    },
    begin() {
      index = 0;
    },
    useState<T>(initial: T | (() => T)) {
      const slot = index++;
      if (!(slot in states))
        states[slot] = typeof initial === 'function' ? (initial as () => T)() : initial;
      return [
        states[slot] as T,
        (next: T | ((previous: T) => T)) => {
          states[slot] =
            typeof next === 'function' ? (next as (previous: T) => T)(states[slot] as T) : next;
        },
      ] as const;
    },
  };
});
const layout = vi.hoisted(() => ({
  platform: 'ios' as 'ios' | 'android',
  window: { width: 390, height: 844, scale: 3, fontScale: 1 },
  insets: { top: 0, left: 0, right: 0, bottom: 0 },
  reset() {
    this.platform = 'ios';
    this.window = { width: 390, height: 844, scale: 3, fontScale: 1 };
    this.insets = { top: 0, left: 0, right: 0, bottom: 0 };
  },
}));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useMemo: (fn: () => unknown) => fn(),
  useState: hooks.useState,
  useRef: (value: unknown) => hooks.useState(() => ({ current: value }))[0],
  useEffect: (effect: () => void | (() => void)) => {
    effect();
  },
}));
vi.mock('react-native', () => ({
  Platform: { get OS() { return layout.platform; } },
  Image: 'image',
  Text: 'native-text',
  PanResponder: { create: (handlers: unknown) => ({ panHandlers: handlers }) },
  View: 'view',
  Pressable: 'pressable',
  SectionList: 'list',
  ActivityIndicator: 'spinner',
  useWindowDimensions: () => layout.window,
  StyleSheet: { create: (value: unknown) => value, flatten: (value: unknown) => Object.assign({}, ...[value].flat(Infinity).filter(Boolean)) },
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => layout.insets,
}));
vi.mock('../../components/layout/feature-header', () => ({
  FeatureHeader: 'header',
  DotoLinkLogo: 'logo',
}));
vi.mock('../../components/ui', () => ({ Text: 'text', Button: 'button', Surface: 'surface' }));
import {
  ExtractionNotificationCard,
  ExtractionNotificationScreen,
} from './extraction-notification-screen';
import {
  ExtractionCompletionBanner,
  ExtractionSelectionBanner,
  ExtractionHomeFeed,
  useExtractionBannerDismissal,
} from './extraction-completion-banner';
import {
  extractionNotificationRows,
  extractionReadyHighlight,
  mergeExtractionNotifications,
} from './extraction-notification-model';
import { notificationItem, notificationJob } from './extraction-job.test-fixtures';

function state(...jobs: ExtractionJob[]): ExtractionQueueState {
  return { kind: 'ready', items: jobs, nextCursor: null };
}

describe('legacy home candidate selection entry', () => {
  it.each(['READY', 'NO_CANDIDATE'] as const)('opens the unread %s job only on an explicit tap', (status) => {
    const open = vi.fn();
    const banner = ExtractionSelectionBanner({
      state: state(notificationJob({ status })),
      notifications: [notificationItem({ kind: status })],
      summary: null,
      onOpenResult: open,
    })!;
    const message = status === 'NO_CANDIDATE'
      ? '장소를 직접 찾아 저장하세요'
      : '장소 후보를 선택하고 저장하세요';
    expect(text(banner)).toContain(message);
    expect(banner.props.accessibilityLabel).toBe(message);
    expect(open).not.toHaveBeenCalled();
    banner.props.onPress();
    expect(open).toHaveBeenCalledExactlyOnceWith(notificationJob().jobId);
    expect(banner.props.style({ pressed: false })[0]).toMatchObject({
      backgroundColor: '#F1E7DC', borderRadius: 20, minHeight: 78,
    });
  });

  it.each([
    { job: notificationJob(), notification: notificationItem({ unread: false }) },
    { job: notificationJob({ dismissed: true }), notification: notificationItem() },
    ...(['QUEUED', 'PROCESSING', 'FAILED', 'EXPIRED'] as const).map(status => ({
      job: notificationJob({ status }),
      notification: notificationItem({ kind: status === 'QUEUED' ? 'PROCESSING' : status }),
    })),
  ])('hides a read, dismissed or non-actionable legacy result: $job.status', ({ job, notification }) => {
    expect(ExtractionSelectionBanner({
      state: state(job), notifications: [notification], summary: null, onOpenResult: vi.fn(),
    })).toBeNull();
  });
});
type Element = { type: unknown; props: Record<string, any> };
function nodes(root: any): Element[] {
  if (Array.isArray(root)) return root.flatMap(nodes);
  return root?.props ? [root, ...nodes(root.props.children)] : [];
}
function text(root: any): string {
  if (Array.isArray(root)) return root.map(text).join('');
  if (typeof root === 'string' || typeof root === 'number') return String(root);
  return root?.props ? text(root.props.children) : '';
}
function style(value: any): Record<string, any> {
  if (Array.isArray(value)) return Object.assign({}, ...value.filter(Boolean).map(style));
  return value && typeof value === 'object' ? value : {};
}
function queue(items: ExtractionNotificationItem[] = [notificationItem()]): {
  -readonly [K in keyof ReturnType<typeof useExtractionQueue>]: ReturnType<
    typeof useExtractionQueue
  >[K];
} {
  return {
    state: state(notificationJob()),
    resultState: { kind: 'closed' },
    loadingState: null,
    notificationItems: items,
    notificationError: false,
    notificationNextCursor: null,
    notificationLoadingMore: false,
    notificationReadBusy: false,
    notificationReadError: false,
    notificationSummary: null,
    actionError: null,
    pollingExhaustedJobIds: new Set(),
    unavailableResultKeys: new Set(),
    refresh: vi.fn(),
    loadMore: vi.fn(),
    loadMoreNotifications: vi.fn(),
    markNotificationsRead: vi.fn(),
    markRecoveryDisplayed: vi.fn(),
    openResult: vi.fn(),
    closeResult: vi.fn(),
    openNotification: vi.fn(),
    openResolvedJob: vi.fn(),
    retry: vi.fn(),
    dismiss: vi.fn(),
  };
}

describe('Figma extraction notification presentation', () => {
  beforeEach(() => {
    hooks.reset();
    layout.reset();
  });

  it('preserves Figma card layout through the installed iOS NativeWind runtime', () => {
    const resolve = createNativeStyleInteropProbe();
    const row = extractionNotificationRows(state(notificationJob()), [notificationItem()])[0]!;
    const onPress = vi.fn();
    const card = ExtractionNotificationCard({ row, onPress });
    const native = resolve(card.props);
    expect(native.style).toMatchObject({
      backgroundColor: '#FBF6F0',
      flexDirection: 'row',
      paddingHorizontal: 24,
      paddingVertical: 16,
      gap: 12,
    });
    native.onPress();
    expect(onPress).toHaveBeenCalledOnce();
    expect(resolve(card.props, true).style).toMatchObject({ opacity: 0.75, flexDirection: 'row' });
    const read = ExtractionNotificationCard({
      row: { ...row, action: 'NONE', unread: false },
      onPress,
    });
    expect(resolve(read.props)).toMatchObject({
      disabled: true,
      style: { paddingVertical: 16, backgroundColor: myRoomColors.paper },
    });
  });

  it('preserves the completion banner icon/text row through iOS NativeWind', () => {
    const resolve = createNativeStyleInteropProbe();
    const row = extractionNotificationRows(state(notificationJob()), [notificationItem()])[0]!;
    const banner = ExtractionCompletionBanner({ row, onOpen: vi.fn(), onClose: vi.fn() });
    const body = nodes(banner).find((node) => node.type === 'pressable')!;
    expect(resolve(body.props).style).toMatchObject({
      minHeight: 96,
      padding: 12,
      paddingRight: 56,
      gap: 8,
    });
    const close = nodes(banner).find(
      (node) => node.props.accessibilityLabel === '추출 완료 배너 닫기',
    )!;
    expect(style(close.props.style)).toMatchObject({ right: 0, width: 44 });
    expect(resolve(body.props, true).style.opacity).toBe(0.8);
  });

  it('keeps failure recovery guidance visible in compact notification cards', () => {
    for (const [failureCode, retryable, guidance] of [
      ['RETENTION_NOT_AUTHORIZED', false, '이 결과는 더 이상 확인할 수 없어요'],
      ['PROVIDER_BUDGET_EXHAUSTED', true, '사용량이 초기화된 뒤 다시 시도해 주세요'],
      [null, false, '잠시 후 다시 시도해 주세요'],
    ] as const) {
      const row = extractionNotificationRows(
        state(notificationJob({ status: 'FAILED', failureCode, retryable })),
        [notificationItem({ kind: 'FAILED' })],
      )[0]!;
      expect(text(ExtractionNotificationCard({ row, onPress: vi.fn() }))).toContain(guidance);
    }
    const active = extractionNotificationRows(state(notificationJob({ status: 'PROCESSING' })), [
      notificationItem({ kind: 'PROCESSING' }),
    ])[0]!;
    expect(text(ExtractionNotificationCard({ row: active, onPress: vi.fn() }))).toContain(
      active.detail,
    );
  });

  it('uses authoritative job state over an older READY notification and never exposes withdrawn results', () => {
    const job = notificationJob({
      status: 'FAILED',
      revision: 3,
      notificationRevision: 3,
      failureCode: 'RETENTION_NOT_AUTHORIZED',
      candidateCount: null,
    });
    const rows = extractionNotificationRows(state(job), [notificationItem()]);
    expect(rows[0]).toMatchObject({ status: 'FAILED', action: 'NONE' });
    expect(extractionReadyHighlight(state(job), [notificationItem()], null)).toBeNull();
  });

  it('treats notification expiry as terminal even when a retained job has the same READY revision', () => {
    expect(
      extractionNotificationRows(state(notificationJob()), [
        notificationItem({ kind: 'EXPIRED' }),
      ])[0],
    ).toMatchObject({ status: 'EXPIRED', action: 'NONE', unread: false });
  });

  it('does not invent a candidate count from an older processing job', () => {
    const stale = notificationJob({
      status: 'PROCESSING',
      notificationRevision: 1,
      candidateCount: null,
    });
    expect(extractionNotificationRows(state(stale), [notificationItem()])[0]).toMatchObject({
      status: 'READY',
      title: '장소 후보를 찾았어요',
      action: 'RESULT',
    });
  });

  it('deduplicates pages without replacing a newer notification revision', () => {
    const fresh = notificationItem({ notificationRevision: 3, kind: 'FAILED' });
    expect(mergeExtractionNotifications([fresh], [notificationItem()])).toEqual([fresh]);
  });

  it('keeps same-revision terminal state and read acknowledgement monotonic', () => {
    const expired = notificationItem({
      notificationRevision: 3,
      kind: 'EXPIRED',
      unread: false,
    });
    expect(
      mergeExtractionNotifications(
        [expired],
        [
          notificationItem({ notificationRevision: 3, kind: 'FAILED', unread: true }),
          notificationItem({ notificationRevision: 3, kind: 'NO_CANDIDATE', unread: true }),
          notificationItem({ notificationRevision: 3, kind: 'PROCESSING', unread: true }),
        ],
      ),
    ).toEqual([expired]);

    expect(
      mergeExtractionNotifications(
        [notificationItem({ notificationRevision: 3, kind: 'READY', unread: false })],
        [notificationItem({ notificationRevision: 3, kind: 'FAILED', unread: true })],
      ),
    ).toEqual([notificationItem({ notificationRevision: 3, kind: 'FAILED', unread: false })]);

    expect(
      mergeExtractionNotifications(
        [notificationItem({ notificationRevision: 2, kind: 'EXPIRED', unread: false })],
        [notificationItem({ notificationRevision: 3, kind: 'READY', unread: true })],
      ),
    ).toEqual([notificationItem({ notificationRevision: 3, kind: 'READY', unread: true })]);
  });

  it('shows bounded polling uncertainty and only retryable failures get a retry action', () => {
    const active = notificationJob({ status: 'PROCESSING' });
    expect(
      extractionNotificationRows(state(active), [notificationItem()], new Set([active.jobId]))[0]
        ?.action,
    ).toBe('REFRESH');
    expect(
      extractionNotificationRows(state(notificationJob({ status: 'FAILED', retryable: false })), [
        notificationItem(),
      ])[0]?.action,
    ).toBe('NONE');
    expect(
      extractionNotificationRows(state(notificationJob({ status: 'FAILED', retryable: true })), [
        notificationItem(),
      ])[0]?.action,
    ).toBe('RETRY');
  });

  it('separates banner close from selection and keeps the revision dismissed across tab switches', () => {
    const row = extractionNotificationRows(state(notificationJob()), [notificationItem()])[0]!;
    const open = vi.fn();
    let dismissal = useExtractionBannerDismissal(1);
    const feed = ExtractionHomeFeed({
      state: state(notificationJob()),
      notifications: [notificationItem()],
      summary: null,
      pollingExhaustedJobIds: new Set(),
      onOpenNotifications: vi.fn(),
      dismissal,
      onOpenResult: open,
    });
    const banner = ExtractionCompletionBanner(feed!.props);
    nodes(banner)
      .find((node) => node.props.accessibilityActions)!
      .props.onAccessibilityAction({ nativeEvent: { actionName: 'dismiss' } });
    expect(open).not.toHaveBeenCalled();
    hooks.begin();
    dismissal = useExtractionBannerDismissal(1);
    expect(dismissal.closed.has(`${row.jobId}:2`)).toBe(true);
    expect(
      ExtractionHomeFeed({
        ...feed!.props,
        state: state(notificationJob()),
        notifications: [notificationItem()],
        summary: null,
        dismissal,
        onOpenResult: open,
      }),
    ).toBeNull();
    hooks.begin();
    expect(useExtractionBannerDismissal(2).closed.size).toBe(0);
  });

  it.each([{ kind: 'loading', retained: [] }, state()] satisfies ExtractionQueueState[])(
    'hides zero-count status during empty queue refreshes while queue state is $kind',
    (queueState) => {
      expect(
        ExtractionHomeFeed({
          state: queueState,
          notifications: [],
          summary: null,
          pollingExhaustedJobIds: new Set(),
          onOpenNotifications: vi.fn(),
          dismissal: { closed: new Set(), close: vi.fn() },
          onOpenResult: vi.fn(),
        }),
      ).toBeNull();
    },
  );

  it.each(['PROCESSING', 'FAILED', 'NO_CANDIDATE'] as const)(
    'retains progress or recovery for actual %s work without a ready banner',
    (status) => {
      const open = vi.fn();
      const exhausted = new Set<string>();
      const feed = ExtractionHomeFeed({
        state: state(notificationJob({ status })),
        notifications: [],
        summary: null,
        pollingExhaustedJobIds: exhausted,
        onOpenNotifications: open,
        dismissal: { closed: new Set(), close: vi.fn() },
        onOpenResult: vi.fn(),
      });
      expect(feed).not.toBeNull();
      expect(feed!.props.state.items).toHaveLength(1);
      feed!.props.onOpen();
      expect(open).toHaveBeenCalledTimes(1);
      expect(feed!.props.pollingExhaustedJobIds).toBe(exhausted);
    },
  );

  it('uses app typography and semantic card tokens while preserving banner tap and swipe actions', () => {
    const open = vi.fn();
    const close = vi.fn();
    const row = extractionNotificationRows(state(notificationJob()), [notificationItem()])[0]!;
    const banner = ExtractionCompletionBanner({ row, onOpen: open, onClose: close });
    expect(text(banner)).toContain('추출 완료');
    expect(text(banner)).toContain(row.title);
    expect(text(banner)).toContain('지금 장소 선택하기');
    expect(banner.props.style).toMatchObject({
      borderRadius: 16,
      backgroundColor: c.surface,
      borderColor: c.accent,
      shadowOpacity: 0.06,
    });
    const title = nodes(banner).find((n) => n.type === 'text' && text(n) === row.title)!;
    expect(title.props.style).toMatchObject({
      fontSize: 16,
      fontWeight: '700',
      color: c.textPrimary,
    });
    expect(nodes(banner).some((n) => n.type === 'native-text')).toBe(false);
    const body = nodes(banner).find((n) => n.type === 'pressable')!;
    expect(body.props.style({ pressed: false })[0]).toMatchObject({ minHeight: 96 });
    body.props.onPress();
    expect(open).toHaveBeenCalledOnce();
    banner.props.onPanResponderRelease({}, { dx: 1, dy: -30 });
    expect(close).toHaveBeenCalledOnce();
  });

  it.each([false, true])(
    'uses a single centered spinner while loading with retained rows=%s',
    (retained) => {
      const q = queue(retained ? [notificationItem()] : []);
      q.state = { kind: 'loading', retained: retained ? [notificationJob()] : [] };
      const root = ExtractionNotificationScreen({
        queue: q,
        authenticated: true,
        onRequireAuth: vi.fn(),
        onClose: vi.fn(),
      });
      const tree = nodes(root);
      expect(tree.filter((node) => node.type === 'spinner')).toHaveLength(1);
      const list = tree.find((node) => node.type === 'list')!;
      expect(list.props.refreshing).toBe(false);
      expect(list.props.ListEmptyComponent).toBeNull();
      list.props.onRefresh();
      expect(q.refresh).toHaveBeenCalledOnce();
      const overlay = tree.find(
        (node) => node.props.children?.type === 'spinner' && node.type === 'view',
      )!;
      expect(overlay.props.style).toMatchObject({
        position: 'absolute',
        top: 0,
        bottom: 0,
        alignItems: 'center',
        justifyContent: 'center',
      });
    },
  );
  it('renders the Figma date sections and observed-revision read action without status cards', () => {
    const q = queue([notificationItem(), notificationItem({ jobId: 'read', unread: false })]);
    q.state = state(
      notificationJob(),
      notificationJob({ jobId: 'processing', status: 'PROCESSING', notificationRevision: 1 }),
    );
    const close = vi.fn();
    const root = ExtractionNotificationScreen({
      queue: q,
      authenticated: true,
      onRequireAuth: vi.fn(),
      onClose: close,
    });
    const header = nodes(root).find((n) => n.type === 'header')!;
    expect(header.props.appearance).toBe('my-room');
    header.props.leading.props.onPress();
    expect(close).toHaveBeenCalledOnce();
    const list = nodes(root).find((n) => n.type === 'list')!;
    const rows = list.props.sections.flatMap((section: any) => section.data);
    expect(rows.map((r: any) => r.jobId).sort()).toEqual([
      'notification-fixture',
      'processing',
      'read',
    ]);
    expect(
      list.props.sections.every((section: any) => ['오늘', '이전'].includes(section.title)),
    ).toBe(true);
    nodes(root)
      .find((n) => n.type === 'pressable' && text(n) === '모두 읽음')!
      .props.onPress();
    expect(q.markNotificationsRead).toHaveBeenCalledWith([notificationItem()]);
    const row = rows.find((r: any) => r.jobId === 'notification-fixture');
    ExtractionNotificationCard(list.props.renderItem({ item: row }).props).props.onPress();
    expect(q.openNotification).toHaveBeenCalledWith(notificationItem());
    expect(nodes(root).some((n) => n.props.label?.startsWith('읽지 않음'))).toBe(false);
  });

  it('allows read progress selection and recovers terminal jobs without notification pages', () => {
    const q = queue([]);
    q.state = {
      kind: 'ready',
      items: [
        notificationJob(),
        notificationJob({ jobId: 'waiting', status: 'PROCESSING', notificationRevision: 1 }),
      ],
      nextCursor: 'job-page',
    };
    const root = ExtractionNotificationScreen({
      queue: q,
      authenticated: true,
      onRequireAuth: vi.fn(),
      onClose: vi.fn(),
    });
    const list = nodes(root).find((n) => n.type === 'list')!;
    const rows = list.props.sections.flatMap((section: any) => section.data);
    expect(rows.find((row: any) => row.status === 'READY').action).toBe('RESULT');
    const waiting = rows.find((row: any) => row.jobId === 'waiting');
    const card = ExtractionNotificationCard(list.props.renderItem({ item: waiting }).props);
    expect(card.props.disabled).toBe(false);
    card.props.onPress();
    expect(q.openResolvedJob).toHaveBeenCalledWith('waiting');
    nodes(list.props.ListFooterComponent)
      .find((n) => n.props.label === '이전 추출 작업 더 보기')!
      .props.onPress();
    expect(q.loadMore).toHaveBeenCalledOnce();
  });

  it('uses honest empty/error/partial-page states and exposes recoverable result errors', () => {
    const q = queue([]);
    q.state = state();
    q.notificationNextCursor = 'more';
    q.notificationReadError = true;
    q.resultState = { kind: 'transient-error', job: notificationJob() };
    const props = { queue: q, authenticated: true, onRequireAuth: vi.fn(), onClose: vi.fn() };
    const root = ExtractionNotificationScreen(props);
    expect(text(root)).toContain('읽음 처리에 실패');
    expect(text(root)).not.toContain('결과를 불러오지 못했어요');
    const list = nodes(root).find((n) => n.type === 'list')!;
    expect(text(list.props.ListEmptyComponent)).toContain('이 목록에는 소식이 없어요');
    const more = nodes(list.props.ListFooterComponent).find(
      (n) => n.props.label === '이전 알림 더 보기',
    )!;
    more.props.onPress();
    expect(q.loadMoreNotifications).toHaveBeenCalledOnce();
  });

  it('shows safe permanent recovery without a retry action or indefinite loading spinner', () => {
    const q = queue([]);
    q.resultState = { kind: 'projection-invalid', job: notificationJob() };
    const root = ExtractionNotificationScreen({
      queue: q,
      authenticated: true,
      onRequireAuth: vi.fn(),
      onClose: vi.fn(),
    });

    expect(text(root)).not.toContain('닫고 새 링크를 공유해 주세요');
    expect(nodes(root).some((node) => node.type === 'spinner')).toBe(false);
    expect(nodes(root).some((node) => node.props.label === '다시 확인')).toBe(false);
    expect(q.closeResult).not.toHaveBeenCalled();
  });

  it('keeps read notifications visible and disables read-all when nothing is unread', () => {
    const q = queue([notificationItem({ unread: false })]);
    const root = ExtractionNotificationScreen({
      queue: q,
      authenticated: true,
      onRequireAuth: vi.fn(),
      onClose: vi.fn(),
    });
    expect(
      nodes(root).find((n) => n.type === 'pressable' && text(n) === '읽음 완료')!.props.disabled,
    ).toBe(true);
    const list = nodes(root).find((n) => n.type === 'list')!;
    expect(list.props.sections.flatMap((section: any) => section.data)).toHaveLength(1);
  });

  it.each([
    { width: 320, height: 568, fontScale: 1, insets: { top: 20, left: 0, right: 0, bottom: 0 } },
    { width: 390, height: 844, fontScale: 1, insets: { top: 47, left: 0, right: 0, bottom: 34 } },
    { width: 390, height: 844, fontScale: 1.6, insets: { top: 47, left: 4, right: 4, bottom: 34 } },
  ])(
    'keeps inbox actions and footer reachable at $width px with font scale $fontScale',
    ({ width, height, fontScale, insets }) => {
      layout.window = { width, height, scale: 3, fontScale };
      layout.insets = insets;
      const q = queue([notificationItem()]);
      q.state = { kind: 'ready', items: [notificationJob()], nextCursor: 'jobs-next' };
      q.notificationNextCursor = 'notifications-next';
      q.notificationReadError = true;
      q.resultState = { kind: 'transient-error', job: notificationJob() };

      const root = ExtractionNotificationScreen({
        queue: q,
        authenticated: true,
        onRequireAuth: vi.fn(),
        onClose: vi.fn(),
      });
      expect(style(root.props.style)).toMatchObject({
        paddingLeft: insets.left,
        paddingRight: insets.right,
      });
      const list = nodes(root).find((node) => node.type === 'list')!;
      expect(style(list.props.contentContainerStyle)).toMatchObject({
        paddingBottom: 24 + insets.bottom,
      });
      expect(list.props.scrollIndicatorInsets).toEqual({ bottom: insets.bottom });
      expect(text(root)).toContain('읽음 처리에 실패');
      expect(text(root)).not.toContain('결과를 불러오지 못했어요');

      expect(nodes(root).some((node) => node.props.label === '다시 확인')).toBe(false);
      nodes(list.props.ListFooterComponent)
        .find((node) => node.props.label === '이전 알림 더 보기')!
        .props.onPress();
      nodes(list.props.ListFooterComponent)
        .find((node) => node.props.label === '이전 추출 작업 더 보기')!
        .props.onPress();
      expect(q.loadMoreNotifications).toHaveBeenCalledOnce();
      expect(q.loadMore).toHaveBeenCalledOnce();
    },
  );
});

it('uses the same accepted native Back for the notification header and edge swipe', () => {
  const close = vi.fn();
  const requestBack = vi.fn();
  let policy: import('../../components/layout/page-navigation').PageBackPolicy | undefined;
  const root = ExtractionNotificationScreen({
    queue: queue(),
    authenticated: true,
    onRequireAuth: vi.fn(),
    onClose: close,
    navigation: {
      requestBack,
      setPolicy: (value) => {
        policy = value;
        return () => undefined;
      },
    },
  });
  const header = nodes(root).find((n) => n.type === 'header')!;
  header.props.leading.props.onPress();
  expect(requestBack).toHaveBeenCalledOnce();
  expect(close).not.toHaveBeenCalled();
  // The page adapter calls this only after a completed pop, not gesture start/cancel.
  policy!.onBack();
  expect(close).toHaveBeenCalledOnce();
});

 it('shows saved count in the existing notification card without a selection CTA',()=>{
   for (const completion of [savedCompletion,{...savedCompletion,createdPlaceCount:0}]) {
     const saved={...hybridFixtureJob,completion};
     const rows=extractionNotificationRows(state(saved as any),[{...notificationItem(),profile:'NAVER_V1',dataEpoch:saved.dataEpoch,completion} as any]);
     expect(rows[0]!.action).toBe('NONE');
     expect(rows[0]!.title).toBe(completion.createdPlaceCount ? '장소가 1곳 저장되었어요.' : '이미 저장된 장소 1곳을 확인했어요.');
     expect(text(ExtractionNotificationCard({row:rows[0]!,onPress:vi.fn()}))).not.toContain('장소 선택하기');
     expect(ExtractionSelectionBanner({state:state(saved as any),notifications:[],summary:null,onOpenResult:vi.fn()})).toBeNull();
   }
 });
 it('surfaces an older actionable summary outside 50 saved notifications and preserves direct-find copy/read boundaries',()=>{
   const saved={...notificationItem(),profile:'NAVER_V1',dataEpoch:hybridFixtureJob.dataEpoch,completion:savedCompletion};
   const actionable={...saved,jobId:'00000000-0000-4000-8000-000000000051',completion:partialCompletion};
   const items=Array.from({length:50},(_,i)=>({...saved,jobId:String(i)}));
   const summary:any={schemaVersion:'native-extraction-notification-summary.v3',profile:'NAVER_V1',dataEpoch:hybridFixtureJob.dataEpoch,processingCount:0,readyCount:51,attentionCount:0,unreadCount:51,highlight:saved,unreadActionRequiredCount:1,actionRequiredHighlight:actionable};
   const onOpenResult=vi.fn();
   let banner=ExtractionSelectionBanner({state:state(),notifications:items as any,summary,onOpenResult});
   expect(text(banner)).toContain('장소 후보를 선택하고 저장하세요'); banner!.props.onPress(); expect(onOpenResult).toHaveBeenCalledWith(actionable.jobId);
   const direct={...actionable,kind:'NO_CANDIDATE',completion:{...partialCompletion,reason:'NO_CANDIDATE'}};
   banner=ExtractionSelectionBanner({state:state(),notifications:items as any,summary:{...summary,actionRequiredHighlight:direct},onOpenResult});
   expect(text(banner)).toContain('장소를 직접 찾아 저장하세요');
   const recovery={...actionable,kind:'FAILED',completion:{...partialCompletion,reason:'RECOVERY_REQUIRED'}};
   expect(text(ExtractionSelectionBanner({state:state(),notifications:items as any,summary:{...summary,actionRequiredHighlight:recovery},onOpenResult}))).toContain('장소를 직접 찾아 저장하세요');
   expect(ExtractionSelectionBanner({state:state(),notifications:[...items,{...actionable,unread:false}] as any,summary,onOpenResult})).toBeNull();
   expect(ExtractionSelectionBanner({state:state({...hybridFixtureJob,jobId:actionable.jobId,dismissed:true} as any),notifications:items as any,summary,onOpenResult})).toBeNull();
   expect(ExtractionSelectionBanner({state:state(),notifications:[{...actionable,kind:'EXPIRED',completion:unavailableCompletion}] as any,summary,onOpenResult})).toBeNull();
 });

it('retains retry/direct recovery for ordinary unavailable failures while keeping them out of the home banner',()=>{
 const failed={...hybridFixtureJob,status:'FAILED',failureCode:'PROVIDER_BUDGET_EXHAUSTED',retryable:true,completion:unavailableCompletion};
 const notice={...notificationItem(),jobId:failed.jobId,kind:'FAILED',completion:unavailableCompletion};
 const rows=extractionNotificationRows(state(failed as any),[notice as any]);
 expect(rows[0]!.action).toBe('RETRY');
 expect(ExtractionSelectionBanner({state:state(failed as any),notifications:[notice] as any,summary:null,onOpenResult:vi.fn()})).toBeNull();
 const recovery={...failed,failureCode:'PROCESSING_DEADLINE_EXCEEDED',completion:{...partialCompletion,reason:'RECOVERY_REQUIRED'}};
 expect(text(ExtractionSelectionBanner({state:state(recovery as any),notifications:[{...notice,completion:recovery.completion}] as any,summary:null,onOpenResult:vi.fn()}))).toContain('장소를 직접 찾아 저장하세요');
 const withdrawn={...failed,failureCode:'RETENTION_NOT_AUTHORIZED'};
 expect(extractionNotificationRows(state(withdrawn as any),[notice as any])[0]!.action).toBe('NONE');
});


it.each([
  { platform: 'ios' as const, width: 320, fontScale: 1 },
  { platform: 'ios' as const, width: 320, fontScale: 2 },
  { platform: 'android' as const, width: 320, fontScale: 1 },
  { platform: 'android' as const, width: 320, fontScale: 2 },
])('keeps the selection banner scalable and actionable through $platform NativeWind at $width / $fontScale', (metrics) => {
  layout.platform = metrics.platform;
  layout.window = { ...layout.window, ...metrics };
  const resolve = createExtractionBannerStyleProbe(metrics);
  try {
    for (const direct of [false, true]) {
      const completion = direct ? { ...partialCompletion, reason: 'NO_CANDIDATE' as const } : partialCompletion;
      const job = { ...hybridFixtureJob, status: direct ? 'NO_CANDIDATE' : 'READY', completion };
      const onOpenResult = vi.fn();
      const notice = { ...notificationItem(), jobId: job.jobId, profile: job.profile, dataEpoch: job.dataEpoch, kind: job.status, completion };
      const banner = ExtractionSelectionBanner({ state: state(job as any), notifications: [notice as any], summary: null, onOpenResult })!;
      const resolved = resolve(banner.props);
      const label = direct ? '장소를 직접 찾아 저장하세요' : '장소 후보를 선택하고 저장하세요';
      expect(resolved.accessibilityRole).toBe('button');
      expect(resolved.accessibilityLabel).toBe(label);
      expect(resolved.accessibilityHint).toContain(direct ? '직접 찾는 화면' : '후보 선택 화면');
      expect(resolved.style.minHeight).toBeGreaterThanOrEqual(44);
      expect(resolved.style.height).toBeUndefined();
      expect(resolved.style.maxHeight).toBeUndefined();
      expect(resolved.style.overflow).not.toBe('hidden');
      const copy = nodes(banner).find((node) => node.type === 'view')!;
      expect(style(copy.props.style)).toMatchObject({ flex: 1, minWidth: 0 });
      const labels = nodes(banner).filter((node) => node.type === 'text');
      expect(labels).toHaveLength(2);
      for (const labelNode of labels) {
        const nativeText = ProductionText(labelNode.props);
        const textProps = resolve(nativeText.props);
        expect(textProps.allowFontScaling).not.toBe(false);
        expect(textProps.maxFontSizeMultiplier).toBeUndefined();
        expect(textProps.numberOfLines).toBeUndefined();
        expect(textProps.ellipsizeMode).toBeUndefined();
        expect(textProps.style.height).toBeUndefined();
        expect(textProps.style.maxHeight).toBeUndefined();
      }
      const chevron = nodes(banner).find((node) => node.type === 'Image')!;
      expect(chevron.props.accessible).toBe(false);
      expect(resolve(banner.props, true).style.opacity).toBe(0.8);
      resolved.onPress();
      expect(onOpenResult).toHaveBeenCalledExactlyOnceWith(job.jobId);
    }
  } finally {
    layout.reset();
  }
});
