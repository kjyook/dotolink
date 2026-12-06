import { createElement, useEffect, useState, useSyncExternalStore } from 'react';
import type { NotificationEducationProps } from './notification-education';

export {
  createInstalledNotificationEducationStore,
  mountNotificationEducationStorage,
} from './platform';
export { createNotificationEducationStore, NOTIFICATION_EDUCATION_KEY } from './education-store';
export type { NotificationEducationStore } from './education-store';

/** Load the Native presentation only when this installation has an education to show. */
export function NotificationEducation(props: NotificationEducationProps) {
  const snapshot = useSyncExternalStore(
    props.store.subscribe,
    props.store.getSnapshot,
    props.store.getSnapshot,
  );
  const [lifetime] = useState(() => ({ engaged: false }));
  const eligibleRestoredSession =
    props.authenticated && props.sessionReady && !props.signedOut && props.mapAvailable;
  if (snapshot.readable && (snapshot.marker === 'pending' ||
      (snapshot.marker === 'unseen' && eligibleRestoredSession))) lifetime.engaged = true;
  useEffect(() => {
    if (!props.supported) props.onPresentationChange?.({ owner: props.owner, state: 'not-applicable' });
    else if (!lifetime.engaged) props.onPresentationChange?.({ owner: props.owner,
      state: !snapshot.readable ? 'unresolved' : snapshot.marker === 'pending' ? 'waiting' : 'idle' });
  }, [props.owner, props.supported, props.onPresentationChange, snapshot.readable, snapshot.marker, lifetime.engaged]);
  if (!props.supported || !lifetime.engaged) return null;
  // Consuming the marker must NOT unmount an already-open permission/settings round trip.
  const presentation =
    require('./notification-education') as typeof import('./notification-education');
  return createElement(presentation.NotificationEducationPresentation, props);
}

export {
  createNotificationEducationReplayStore,
  createNotificationEducationReplaySession,
  NotificationEducationReplayButton,
} from './onboarding-replay';

export type { NotificationEducationProps } from './notification-education';
export type { NotificationEducationPresentationEvent, NotificationEducationPresentationState } from './presentation-lifecycle';

/** 영어 표시 사전. 표시 언어가 영어일 때만 app root가 불러온다. */
export function loadEnglishCopy() {
  return (require('./copy.en') as typeof import('./copy.en')).englishCopy;
}
