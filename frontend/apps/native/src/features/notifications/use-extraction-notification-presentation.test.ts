import { beforeEach, describe, expect, it, vi } from 'vitest';

const harness = vi.hoisted(() => {
  let cleanup: (() => void) | undefined;
  const setNotificationHandler = vi.fn();
  return {
    cleanup: () => cleanup?.(),
    reset: () => {
      cleanup = undefined;
      setNotificationHandler.mockReset();
    },
    setNotificationHandler,
    useEffect: (effect: () => void | (() => void)) => {
      const result = effect();
      cleanup = typeof result === 'function' ? result : undefined;
    },
  };
});

vi.mock('react', async (importOriginal) => ({
  ...(await importOriginal<typeof import('react')>()),
  useEffect: harness.useEffect,
}));
vi.mock('expo-notifications', () => ({
  setNotificationHandler: harness.setNotificationHandler,
}));

import { useExtractionNotificationPresentation } from './use-extraction-notification-presentation';

const payload = {
  aps: {
    alert: { title: '도토링크', body: '추출이 완료되었어요. 장소를 선택해 주세요!' },
    sound: 'default',
  },
  schemaVersion: 'native-extraction-notification.v1',
  type: 'EXTRACTION_READY',
  resumeId: 'A'.repeat(43),
};

function notification(nextPayload: object = payload) {
  return {
    request: {
      identifier: 'notification-1',
      trigger: { type: 'push', payload: nextPayload },
    },
  } as never;
}

describe('foreground extraction notification presentation', () => {
  beforeEach(() => harness.reset());

  it('shows banner, list, and sound only for the exact extraction push contract', async () => {
    useExtractionNotificationPresentation(true);
    await vi.waitFor(() => expect(harness.setNotificationHandler).toHaveBeenCalledOnce());
    const handler = harness.setNotificationHandler.mock.calls[0]![0];

    await expect(handler.handleNotification(notification())).resolves.toEqual({
      shouldPlaySound: true,
      shouldSetBadge: false,
      shouldShowBanner: true,
      shouldShowList: true,
    });
    await expect(
      handler.handleNotification(notification({ ...payload, resumeId: 'raw-job-id' })),
    ).resolves.toEqual({
      shouldPlaySound: false,
      shouldSetBadge: false,
      shouldShowBanner: false,
      shouldShowList: false,
    });

    harness.cleanup();
    expect(harness.setNotificationHandler).toHaveBeenLastCalledWith(null);
  });

  it('allows the exact retention family to present a tappable banner without enabling extraction', async () => {
    useExtractionNotificationPresentation(false, true);
    await vi.waitFor(() => expect(harness.setNotificationHandler).toHaveBeenCalledOnce());
    const { handleNotification } = harness.setNotificationHandler.mock.calls[0]![0];
    const retention = { aps: { alert: { title: '제목', body: '내용' } }, family: 'retention.v1', locator: 'A'.repeat(43) };
    expect(await handleNotification(notification(retention))).toMatchObject({ shouldShowBanner: true, shouldPlaySound: false });
    expect(await handleNotification(notification(payload))).toMatchObject({ shouldShowBanner: false });
    expect(await handleNotification(notification({ ...retention, cardId: 'raw' }))).toMatchObject({ shouldShowBanner: false });
  });

  it('does not load or install a handler when the push feature is disabled', async () => {
    useExtractionNotificationPresentation(false);
    await Promise.resolve();
    expect(harness.setNotificationHandler).not.toHaveBeenCalled();
  });
});
