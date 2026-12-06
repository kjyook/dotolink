import {buildSavedPlaceMapPreviewV2Request, buildSavedPlaceMapPreviewV2Collection, type NeutralMapPreview,
  type SavedPlaceMapPreviewV2Snapshot} from '@pinpop/shared/saved-place-map-preview';
import type {SavedPlaceMapPreviewRequestResult} from '../auth/saved-place-map-preview-request';
import type {SavedPlaceMapPreviewRequest} from '@pinpop/shared/saved-place-map-preview';
import type {SavedPlaceMapPreviewRuntime} from './saved-place-map-preview-runtime';
/** Native presentation state consumes the real neutral envelope, never a fabricated legacy response. */
export function createNeutralMapPreviewRuntime(dependencies: {request: (request: SavedPlaceMapPreviewRequest, signal?: AbortSignal) => Promise<SavedPlaceMapPreviewRequestResult>;
  currentAuthenticatedPrincipalEpoch: () => number | null}): SavedPlaceMapPreviewRuntime {
  let generation = 0, active: AbortController | null = null, disposed = false;
  let snapshot: SavedPlaceMapPreviewV2Snapshot = {phase: 'NO_SESSION', principalEpoch: null, traversalGeneration: 0, activeRequest: null, collection: null, failureReason: null, canRetry: false};
  const listeners = new Set<() => void>();
  const publish = (next: SavedPlaceMapPreviewV2Snapshot) => {snapshot = next; listeners.forEach(listener => listener());};
  const clear = () => {generation++; active?.abort(); active = null; publish({phase: 'NO_SESSION', principalEpoch: null, traversalGeneration: generation, activeRequest: null, collection: null, failureReason: null, canRetry: false});};
  const start = (owner: number) => {
    if (disposed) return;
    clear(); const lease = generation; const abort = new AbortController(); active = abort;
    const current = () => !disposed && !abort.signal.aborted && generation === lease && dependencies.currentAuthenticatedPrincipalEpoch() === owner;
    publish({...snapshot, phase: 'LOADING', principalEpoch: owner});
    void (async () => {
      let cursor: string | null = null, epoch: string | null = null;
      const rows: NeutralMapPreview['items'] = [], seen = new Set<string>(), cursors = new Set<string>();
      try {
        do {
          const result = await dependencies.request(buildSavedPlaceMapPreviewV2Request(cursor, true, true), abort.signal);
          if (!current()) return;
          if (result.kind !== 'success' || result.response.schemaVersion !== 'saved-place-map.neutral.v2') throw new Error('Map page unavailable');
          const page = result.response;
          if (epoch !== null && epoch !== page.dataEpoch) throw new Error('Map epoch changed'); epoch = page.dataEpoch;
          for (const row of page.items) {if (seen.has(row.cardId)) throw new Error('Map traversal invalid'); seen.add(row.cardId); rows.push(row);}
          cursor = page.page.nextCursor;
          if (cursor !== null) {if (cursors.has(cursor)) throw new Error('Map cursor loop'); cursors.add(cursor);}
        } while (cursor !== null);
        if (!current()) return;
        const collection = buildSavedPlaceMapPreviewV2Collection(rows.map(row => ({
          cardId: row.cardId, displayName: row.displayName,
          longitude: row.longitude, latitude: row.latitude,
          libraryCategory: row.libraryCategory, displayCategoryLabel: row.displayCategoryLabel,
          displayKeywords: row.displayKeywords, displayAddress: row.displayAddress,
        })));
        publish({...snapshot, phase: rows.length ? 'READY' : 'EMPTY', collection, activeRequest: null, failureReason: null, canRetry: false});
      } catch {if (current()) publish({...snapshot, phase: 'ERROR', collection: null, activeRequest: null, failureReason: 'HTTP', canRetry: true});}
      finally {if (active === abort) active = null;}
    })();
  };
  return {snapshot: () => snapshot, subscribe: listener => {listeners.add(listener); return () => listeners.delete(listener);}, start, foreground: start,
    retry: owner => {if (snapshot.phase === 'ERROR' || snapshot.phase === 'NO_SESSION') start(owner);}, clear,
    dispose: () => {if (!disposed) {clear(); disposed = true; listeners.clear();}}};
}
