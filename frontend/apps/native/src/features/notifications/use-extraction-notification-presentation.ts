import { useEffect } from 'react';
import type { Notification, NotificationBehavior } from 'expo-notifications';
import { parseHybridNativeExtractionPushPayload } from '@pinpop/shared/extraction-job';
import { parseNativeRetentionPush } from '../retention-notifications';

const HIDDEN_NOTIFICATION: NotificationBehavior = {
  shouldPlaySound: false,
  shouldSetBadge: false,
  shouldShowBanner: false,
  shouldShowList: false,
};

const PRESENTED_EXTRACTION_NOTIFICATION: NotificationBehavior = {
  shouldPlaySound: true,
  shouldSetBadge: false,
  shouldShowBanner: true,
  shouldShowList: true,
};

export function extractionNotificationPresentationBehavior(
  notification: Notification,
  extraction = true,
  retention = false,
): NotificationBehavior {
  const trigger = notification.request.trigger;
  if (
    trigger === null ||
    !('type' in trigger) ||
    trigger.type !== 'push' ||
    !('payload' in trigger) ||
    trigger.payload === undefined
  ) {
    return HIDDEN_NOTIFICATION;
  }
  if (retention && parseNativeRetentionPush(trigger.payload) !== null) {
    return { ...PRESENTED_EXTRACTION_NOTIFICATION, shouldPlaySound: false };
  }
  if (!extraction) return HIDDEN_NOTIFICATION;
  try {
    parseHybridNativeExtractionPushPayload(trigger.payload);
    return PRESENTED_EXTRACTION_NOTIFICATION;
  } catch {
    return HIDDEN_NOTIFICATION;
  }
}

/**
 * Expo suppresses foreground notifications until the app installs a handler.
 * Install one only for the feature's exact, generic push contract and clear it
 * when the feature flag is withdrawn.
 */
export function useExtractionNotificationPresentation(enabled: boolean, retention = false): void {
  useEffect(() => {
    if (!enabled && !retention) return undefined;
    let active = true;
    let clear: (() => void) | null = null;
    void import('expo-notifications')
      .then((Notifications) => {
        if (!active) return;
        Notifications.setNotificationHandler({
          handleNotification: async (notification) =>
            extractionNotificationPresentationBehavior(notification, enabled, retention),
        });
        clear = () => Notifications.setNotificationHandler(null);
      })
      .catch(() => undefined);
    return () => {
      active = false;
      clear?.();
    };
  }, [enabled, retention]);
}
