import type { CompletionClientExtractionJob as ExtractionJob } from '@pinpop/shared';
import { completionPushTarget } from '@pinpop/shared/extraction-job';
import type { CompletionClientNotificationResolution as ExtractionNotificationResolution } from '@pinpop/shared';
import { useEffect, useRef } from 'react';
import type { Notification, NotificationResponse } from 'expo-notifications';
import { parseHybridNativeExtractionPushPayload } from '@pinpop/shared/extraction-job';

import type { ExtractionJobRequestResult } from '../extraction-jobs/extraction-job-request';
import {
  ExtractionNotificationBridge,
  type ExtractionNotificationIntent,
} from './extraction-notification-bridge';

function pushFromResponse(response: NotificationResponse): { identifier: string; payload: unknown } | null {
  if (response.actionIdentifier !== 'expo.modules.notifications.actions.DEFAULT') return null;
  const request = response.notification.request;
  const trigger = request.trigger;
  if (
    trigger === null ||
    !('type' in trigger) ||
    trigger.type !== 'push' ||
    !('payload' in trigger) ||
    trigger.payload === undefined
  )
    return null;
  return { identifier: request.identifier, payload: trigger.payload };
}

export function useExtractionNotificationResponses(
  options: Readonly<{
    enabled: boolean;
    authenticated: boolean;
    /** Wait for foreground/session restoration without consuming the tap. */
    ready?: boolean;
    /** Stable session identity, not the foreground request-lease generation. */
    principalEpoch: number;
    /** Invalidates in-flight work without discarding a same-session pending tap. */
    bindingEpoch?: number;
    resolve: (
      resumeId: string,
      signal: AbortSignal,
    ) => Promise<ExtractionJobRequestResult<ExtractionNotificationResolution>>;
    readJob: (jobId: string, signal: AbortSignal) => Promise<ExtractionJobRequestResult<ExtractionJob>>;
    onAppEntry: () => void;
    onResolved: (jobId: string) => void;
    onUnavailable: () => void;
    onArrival: () => void;
    onRetentionTap?: (identifier: string, payload: unknown) => void;
  }>,
): void {
  const bridgeRef = useRef(new ExtractionNotificationBridge());
  const pendingRef = useRef<ExtractionNotificationIntent | null>(null);
  const optionsRef = useRef(options);
  const priorRef = useRef({
    authenticated: options.authenticated,
    principalEpoch: options.principalEpoch,
  });
  optionsRef.current = options;
  const retentionListening = options.onRetentionTap !== undefined;

  useEffect(() => {
    const prior = priorRef.current;
    if (
      prior.authenticated &&
      (!options.authenticated || prior.principalEpoch !== options.principalEpoch)
    ) {
      pendingRef.current = null;
    }
    priorRef.current = {
      authenticated: options.authenticated,
      principalEpoch: options.principalEpoch,
    };
    if (!options.enabled) {
      pendingRef.current = null;
      bridgeRef.current.clear();
      if (!retentionListening) return;
    }
    const controller = new AbortController();
    let resolving: ExtractionNotificationIntent | null = null;
    const resolvePending = async () => {
      const pending = pendingRef.current;
      if (
        controller.signal.aborted ||
        !optionsRef.current.enabled ||
        pending === null ||
        resolving === pending ||
        !optionsRef.current.authenticated ||
        optionsRef.current.ready === false
      )
        return;
      resolving = pending;
      try {
        const response = await optionsRef.current.resolve(pending.resumeId, controller.signal);
        if (controller.signal.aborted || pendingRef.current !== pending) return;
        if (response.kind !== 'success') {
          pendingRef.current = null;
          // Opening the app never waits on the network and network errors never replace the screen.
          return;
        }
        const resolution = response.value;
        const fresh = await optionsRef.current.readJob(resolution.jobId, controller.signal);
        if (controller.signal.aborted || pendingRef.current !== pending) return;
        pendingRef.current = null;
        if (fresh.kind !== 'success' || fresh.value.jobId !== resolution.jobId) return;
        const job = fresh.value;
        if ('dataEpoch' in resolution && (!('dataEpoch' in job) || job.dataEpoch !== resolution.dataEpoch || job.profile !== resolution.profile)) return;
        const target = 'completion' in job ? completionPushTarget(job)
          : job.status === 'EXPIRED' || job.failureCode === 'RETENTION_NOT_AUTHORIZED' ? 'INBOX' : 'RESULT';
        if (target === 'APP_ENTRY') optionsRef.current.onAppEntry();
        else if (target === 'INBOX') optionsRef.current.onUnavailable();
        else optionsRef.current.onResolved(job.jobId);
      } catch {
        if (controller.signal.aborted || pendingRef.current !== pending) return;
        pendingRef.current = null;
      } finally {
        if (resolving === pending) resolving = null;
      }
    };
    const consume = (response: NotificationResponse | null, retention = true) => {
      if (controller.signal.aborted || response === null) return;
      const push = pushFromResponse(response);
      if (push === null) return;
      if (retention) optionsRef.current.onRetentionTap?.(push.identifier, push.payload);
      if (!optionsRef.current.enabled) return;
      const intent = bridgeRef.current.consume(push.identifier, push.payload);
      if (intent === null) return;
      pendingRef.current = intent;
      void resolvePending();
    };
    const receive = (notification: Notification) => {
      if (controller.signal.aborted || !optionsRef.current.enabled) return;
      const trigger = notification.request.trigger;
      if (
        trigger === null ||
        !('type' in trigger) ||
        trigger.type !== 'push' ||
        !('payload' in trigger) ||
        trigger.payload === undefined
      )
        return;
      try {
        parseHybridNativeExtractionPushPayload(trigger.payload);
        if (optionsRef.current.ready !== false) optionsRef.current.onArrival();
      } catch {
        // Ignore notifications outside this feature's exact payload contract.
      }
    };
    let removeResponseListener: (() => void) | null = null;
    let removeArrivalListener: (() => void) | null = null;
    void import('expo-notifications')
      .then((Notifications) => {
        if (controller.signal.aborted) return;
        let receivedWarmResponse = false;
        const responseSubscription = Notifications.addNotificationResponseReceivedListener(response => {
          receivedWarmResponse = true;
          consume(response);
        });
        void Notifications.getLastNotificationResponseAsync()
          .then(response => consume(response, !receivedWarmResponse))
          .catch(() => undefined);
        const arrivalSubscription = Notifications.addNotificationReceivedListener(receive);
        removeResponseListener = () => responseSubscription.remove();
        removeArrivalListener = () => arrivalSubscription.remove();
      })
      .catch(() => undefined);
    void resolvePending();
    return () => {
      controller.abort();
      removeResponseListener?.();
      removeArrivalListener?.();
    };
  }, [
    options.authenticated,
    options.enabled,
    options.principalEpoch,
    options.bindingEpoch,
    options.ready,
    retentionListening,
  ]);
}
