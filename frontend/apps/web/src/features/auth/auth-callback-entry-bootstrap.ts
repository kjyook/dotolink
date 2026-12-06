import type { WebAuthCallbackOutcome } from '@pinpop/shared';

import { snapshotAuthCallbackEntry } from './auth-url';

let initialized = false;
let pendingOutcome: WebAuthCallbackOutcome | null = null;

export function initializeAuthCallbackEntry(location: Location, history: History): void {
  if (initialized) return;
  initialized = true;
  pendingOutcome = snapshotAuthCallbackEntry(location, history);
}

export function takeInitialAuthCallbackOutcome(): WebAuthCallbackOutcome | null {
  if (!initialized) throw new Error('auth callback entry bootstrap unavailable');
  const outcome = pendingOutcome;
  pendingOutcome = null;
  return outcome;
}
