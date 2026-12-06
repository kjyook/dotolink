import type { ExtractionCompletion } from '@pinpop/shared/extraction-job';
import {naverFixtureJob, naverFixtureSelection} from './naver-job.test-fixtures';

export const manualCompletion: ExtractionCompletion = {schemaVersion: 'extraction-completion.v1', mode: 'MANUAL', outcome: 'ACTION_REQUIRED', reason: 'MANUAL_SELECTION', savedPlaceCount: 0, createdPlaceCount: 0, newlyLinkedPlaceCount: 0};
export const savedCompletion: ExtractionCompletion = {...manualCompletion, mode: 'HYBRID', outcome: 'AUTO_SAVED', reason: null, savedPlaceCount: 1, createdPlaceCount: 1};
export const partialCompletion: ExtractionCompletion = {...manualCompletion, mode: 'HYBRID', reason: 'PARTIAL_RESULT'};
export const pendingCompletion: ExtractionCompletion = {...manualCompletion, mode: 'HYBRID', outcome: 'PENDING', reason: null};
export const unavailableCompletion: ExtractionCompletion = {...manualCompletion, mode: 'HYBRID', outcome: 'UNAVAILABLE', reason: 'RESULT_UNAVAILABLE'};
export const hybridFixtureJob = {...naverFixtureJob, schemaVersion: 'extraction-job.v3' as const, completion: manualCompletion};
export const hybridFixtureSelection = {...naverFixtureSelection, schemaVersion: 'extraction-job-selection.v5', job: hybridFixtureJob};

/** Upgrade synthetic neutral fixtures explicitly; production readers never fall back. */
export function hybridFixtureWire(value: any, completion?: ExtractionCompletion): any {
  if (!value || typeof value !== 'object') return value;
  const inferred = completion ?? (['QUEUED','PROCESSING'].includes(value.status ?? value.kind) ? pendingCompletion
    : value.status === 'EXPIRED' || value.kind === 'EXPIRED' ? unavailableCompletion : manualCompletion);
  const item = (i: any) => ({...i, completion: i.kind === 'PROCESSING' ? pendingCompletion : i.kind === 'EXPIRED' ? unavailableCompletion : inferred});
  switch (value.schemaVersion) {
    case 'extraction-job.v2': return {...value, schemaVersion: 'extraction-job.v3', completion: inferred};
    case 'extraction-job-list.v2': return {...value, schemaVersion: 'extraction-job-list.v3', items: value.items.map((i: any) => hybridFixtureWire(i, completion))};
    case 'extraction-job-progress.v2': return {...value, schemaVersion: 'extraction-job-progress.v3', job: hybridFixtureWire(value.job, completion)};
    case 'extraction-job-selection.v4': return {...value, schemaVersion: 'extraction-job-selection.v5', job: hybridFixtureWire(value.job, completion)};
    case 'native-extraction-notification-list.v2': return {...value, schemaVersion: 'native-extraction-notification-list.v3', items: value.items.map(item)};
    case 'native-extraction-notification-summary.v2': return {...value, schemaVersion: 'native-extraction-notification-summary.v3', highlight: value.highlight ? item(value.highlight) : null, unreadActionRequiredCount: value.highlight?.unread && inferred.outcome === 'ACTION_REQUIRED' ? 1 : 0, actionRequiredHighlight: value.highlight?.unread && inferred.outcome === 'ACTION_REQUIRED' ? item(value.highlight) : null};
    case 'native-notification-resolution.v2': return {...value, schemaVersion: 'native-notification-resolution.v3', completion: inferred, target: inferred.outcome === 'UNAVAILABLE' ? 'INBOX' : inferred.outcome === 'PENDING' ? 'RESULT' : 'APP_ENTRY'};
    default: return value;
  }
}
