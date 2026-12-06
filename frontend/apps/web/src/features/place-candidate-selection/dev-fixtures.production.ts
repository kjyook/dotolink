import type {
  PlaceCandidateResolutionResponse,
  PlaceCandidateResolutionResponseV3,
} from '@pinpop/shared';

import type { WebPlaceResolutionDevFixtureId } from './dev-fixtures';

export function createWebPlaceResolutionDevFixture(
  id: WebPlaceResolutionDevFixtureId,
): PlaceCandidateResolutionResponse {
  void id;
  throw new Error('Place resolution development fixtures are disabled in production.');
}

export function createWebPlaceResolutionDevFixtureV3(
  id: WebPlaceResolutionDevFixtureId,
): PlaceCandidateResolutionResponseV3 {
  void id;
  throw new Error('Place resolution development fixtures are disabled in production.');
}
