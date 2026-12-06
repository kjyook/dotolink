import type { ButtonVariant } from '@pinpop/design-system/tokens';

export type MapChromeStatus = 'ready' | 'loading' | 'empty' | 'error' | 'fallback';
export type WebRendererStatus = 'initializing' | 'ready' | 'error';

export interface MapStatusAccessibility {
  readonly busy: boolean;
  readonly live: 'polite' | undefined;
  readonly role: 'alert' | 'status';
}

export function getMapStatusAccessibility(status: MapChromeStatus): MapStatusAccessibility {
  return {
    busy: status === 'loading',
    live: status === 'error' ? undefined : 'polite',
    role: status === 'error' ? 'alert' : 'status',
  };
}

export function getScenarioButtonVariant(isRetry: boolean, isSelected: boolean): ButtonVariant {
  return isRetry || isSelected ? 'primary' : 'secondary';
}

export function shouldRestoreRetryFocus(
  retryFocusPending: boolean,
  rendererStatus: WebRendererStatus,
): boolean {
  return retryFocusPending && rendererStatus !== 'initializing';
}
