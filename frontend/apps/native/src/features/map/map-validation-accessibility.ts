import type { ButtonVariant } from '@pinpop/design-system/tokens';

export type NativeMapChromeStatus = 'ready' | 'loading' | 'empty' | 'error' | 'fallback';
export type NativeRendererStatus = 'initializing' | 'ready' | 'error';

export interface StatusAnnouncement {
  readonly message: string;
  readonly scenario: string;
  readonly status: NativeMapChromeStatus;
}

export type StatusAnnouncementSink = (message: string) => void;

export interface DispatchStatusAnnouncementInput {
  readonly announce: StatusAnnouncementSink;
  readonly current: StatusAnnouncement;
  readonly platform: string;
  readonly previous: StatusAnnouncement | null;
  readonly rendererStatus: NativeRendererStatus;
}

export function getStatusLiveRegion(status: NativeMapChromeStatus): 'assertive' | 'polite' {
  return status === 'error' ? 'assertive' : 'polite';
}

export function getScenarioButtonVariant(isRetry: boolean, isSelected: boolean): ButtonVariant {
  return isRetry || isSelected ? 'primary' : 'secondary';
}

export function shouldAnnounceTransition(
  previous: StatusAnnouncement | null,
  next: StatusAnnouncement,
): boolean {
  return (
    previous == null ||
    previous.scenario !== next.scenario ||
    previous.status !== next.status ||
    previous.message !== next.message
  );
}

export function dispatchStatusAnnouncement({
  announce,
  current,
  platform,
  previous,
  rendererStatus,
}: DispatchStatusAnnouncementInput): StatusAnnouncement | null {
  if (
    platform !== 'ios' ||
    rendererStatus === 'initializing' ||
    !shouldAnnounceTransition(previous, current)
  ) {
    return previous;
  }

  announce(current.message);

  return current;
}

export function shouldRestoreRetryFocus(
  retryFocusPending: boolean,
  rendererStatus: NativeRendererStatus,
): boolean {
  return retryFocusPending && rendererStatus !== 'initializing';
}
