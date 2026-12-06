vi.mock('expo-image', () => ({ Image: 'Image' }));
import { describe, expect, it, vi } from 'vitest';
import type { ExtractionJob, ExtractionNotificationSummary } from '@pinpop/shared/extraction-job';

vi.mock('react-native', () => ({
  ActivityIndicator: 'mock-activity-indicator',
  Pressable: 'mock-pressable',
  StyleSheet: { create: (styles: unknown) => styles },
  View: 'mock-view',
}));
vi.mock('../../components/ui', () => ({
  Button: 'mock-button',
  Surface: 'mock-surface',
  Text: 'mock-text',
}));

import { ExtractionHomeStatus, ExtractionNotificationBell } from './extraction-home-status';

interface ElementLike {
  readonly type: unknown;
  readonly props: Readonly<Record<string, any>>;
}

const isElement = (value: unknown): value is ElementLike =>
  typeof value === 'object' && value !== null && 'type' in value && 'props' in value;

function elements(root: unknown, predicate: (value: ElementLike) => boolean): ElementLike[] {
  const result: ElementLike[] = [];
  const visit = (value: unknown): void => {
    if (Array.isArray(value)) return value.forEach(visit);
    if (!isElement(value)) return;
    if (predicate(value)) result.push(value);
    visit(value.props.children);
  };
  visit(root);
  return result;
}

function text(root: unknown): string {
  const result: string[] = [];
  const visit = (value: unknown): void => {
    if (typeof value === 'string' || typeof value === 'number') result.push(String(value));
    else if (Array.isArray(value)) value.forEach(visit);
    else if (isElement(value)) visit(value.props.children);
  };
  visit(root);
  return result.join('|');
}

function job(
  jobId: string,
  status: ExtractionJob['status'],
  overrides: Partial<ExtractionJob> = {},
): ExtractionJob {
  const terminal = !['QUEUED', 'PROCESSING'].includes(status);
  return {
    schemaVersion: 'extraction-job.v1',
    jobId,
    status,
    revision: terminal ? 2 : 1,
    notificationRevision: terminal ? 2 : 1,
    createdAt: '2026-09-15T00:00:00Z',
    processingDeadlineAt: '2026-09-15T00:15:00Z',
    expiresAt: '2026-09-16T00:00:00Z',
    completedAt: terminal ? '2026-09-15T00:01:00Z' : null,
    failureCode: null,
    retryable: false,
    candidateCount: status === 'READY' ? 1 : null,
    dismissed: false,
    ...overrides,
  };
}

describe('Extraction home status components', () => {
  it('prioritizes ready work and opens the execution queue', () => {
    const onOpen = vi.fn();
    const summary: ExtractionNotificationSummary = {
      schemaVersion: 'native-extraction-notification-summary.v1',
      processingCount: 2,
      readyCount: 3,
      attentionCount: 1,
      unreadCount: 4,
      highlight: null,
    };
    const root = ExtractionHomeStatus({
      state: { kind: 'ready', items: [job('ready', 'READY')], nextCursor: null },
      summary,
      onOpen,
    });

    expect(text(root)).toContain('추출 완료 3건');
    const button = elements(root, (value) => value.props.label === '결과 보기')[0]!;
    button.props.onPress();
    expect(onOpen).toHaveBeenCalledOnce();
  });

  it('moves a bounded-polling unknown from processing to attention', () => {
    const active = job('active', 'PROCESSING');
    const root = ExtractionHomeStatus({
      state: { kind: 'ready', items: [active], nextCursor: null },
      summary: {
        schemaVersion: 'native-extraction-notification-summary.v1',
        processingCount: 1,
        readyCount: 0,
        attentionCount: 0,
        unreadCount: 0,
        highlight: null,
      },
      pollingExhaustedJobIds: new Set([active.jobId]),
      onOpen: vi.fn(),
    });

    expect(text(root)).toContain('확인 필요 1건');
    expect(text(root)).not.toContain('추출 진행 중');
  });

  it('does not render dismissed or empty ready work and exposes loading progress', () => {
    expect(
      ExtractionHomeStatus({
        state: {
          kind: 'ready',
          items: [job('dismissed', 'READY', { dismissed: true })],
          nextCursor: null,
        },
        summary: null,
        onOpen: vi.fn(),
      }),
    ).toBeNull();

    expect(
      ExtractionHomeStatus({
        state: { kind: 'loading', retained: [] },
        summary: null,
        onOpen: vi.fn(),
      }),
    ).toBeNull();

    const loading = ExtractionHomeStatus({
      state: { kind: 'loading', retained: [job('processing', 'PROCESSING')] },
      summary: null,
      onOpen: vi.fn(),
    });
    expect(
      elements(loading, (value) => value.props.accessibilityLabel === '추출 상태 갱신 중'),
    ).toHaveLength(1);
  });

  it('caps only the visible bell label while preserving the exact accessibility count', () => {
    const onOpen = vi.fn();
    const root = ExtractionNotificationBell({ unreadCount: 123, onOpen });
    const button = elements(root, (value) => value.type === 'mock-pressable')[0]!;

    expect(text(button)).toBe('99+');
    expect(button.props.accessibilityLabel).toBe('추출 알림, 읽지 않은 알림 123개');
    button.props.onPress();
    expect(onOpen).toHaveBeenCalledOnce();
  });
});
