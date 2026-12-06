// Synthetic opt-in successor. The historical v3 fixtures remain byte-identical.
import {naverRaw as legacy, naverBase, naverCardId, naverEpoch, naverResponse} from '../naver-direct-test-fixtures';
export {naverBase, naverCardId, naverEpoch, naverResponse};
export function naverRaw(status = 'READY') {
  return {...legacy(status), schemaVersion: 'saved-place-detail.neutral.v4', fieldSummaries: {}};
}
