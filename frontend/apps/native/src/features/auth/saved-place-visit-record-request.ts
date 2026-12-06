import {
  parseSavedPlaceVisitCardId,
  parseSavedPlaceVisitIdempotencyKey,
  parseSavedPlaceVisitRecordResponse,
  parseSavedPlaceVisitProblem,
  type SavedPlaceVisitRecordResponse,
  type SavedPlaceVisitProblem,
} from '@pinpop/shared/saved-place-visit';
import { NativeMyHomeRequester, type PrivateJsonResponse } from './my-home-request';
import type { NativePrivateRequestDependencies } from './saved-place-library-ux-request/native-request-identity';

export type SavedPlaceVisitRecordRequestResult =
  | Readonly<{ kind: 'success'; value: SavedPlaceVisitRecordResponse }>
  | Readonly<{ kind: 'problem'; problem: SavedPlaceVisitProblem }>
  | Readonly<{ kind: 'transport' | 'auth-required' }>;

export class AuthenticatedNativeSavedPlaceVisitRecordRequester {
  private readonly transport: NativeMyHomeRequester;
  constructor(dependencies: NativePrivateRequestDependencies) {
    this.transport = new NativeMyHomeRequester(dependencies);
  }
  async request(
    token: string,
    cardId: string,
    key: string,
    signal: AbortSignal,
  ): Promise<SavedPlaceVisitRecordRequestResult | Extract<PrivateJsonResponse, { kind: 'auth' }>> {
    try {
      const canonical = parseSavedPlaceVisitCardId(cardId);
      parseSavedPlaceVisitIdempotencyKey([key]);
      const result = await this.transport.json(
        token,
        `/api/v1/saved-place-cards/${encodeURIComponent(canonical)}/visits`,
        'POST',
        '{"completionMethod":"USER_CONFIRMED"}',
        signal,
        key,
        8192,
        false,
        true,
      );
      if (result.kind !== 'response') return result;
      if (result.status === 200)
        return { kind: 'success', value: parseSavedPlaceVisitRecordResponse(result.bytes, []) };
      return {
        kind: 'problem',
        problem: parseSavedPlaceVisitProblem(result.bytes, result.status, []),
      };
    } catch {
      return { kind: 'transport' };
    }
  }
}
