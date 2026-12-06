import { useSyncExternalStore } from 'react';
import type { CommunitySession, CommunitySnapshot } from './session';

/** Subscribes a component to one owner-epoch community session. */
export function useCommunitySnapshot(session: CommunitySession): CommunitySnapshot {
  return useSyncExternalStore(session.subscribe, session.snapshot, session.snapshot);
}
