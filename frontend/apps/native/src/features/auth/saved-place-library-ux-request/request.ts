import type {ClientLibraryProblem} from '@pinpop/shared';
import type { AuthProblem } from '@pinpop/shared/auth';
import {
  type SavedPlaceLibraryFavoriteResponse,
} from '@pinpop/shared/saved-place-library-ux';

import { type NativePrivateRequestDependencies } from './native-request-identity';
import {
  AuthenticatedNativeSavedPlaceLibraryRequester,
  NativeSavedPlaceLibraryRequestAborted,
  type NativePrivateRequestResult,
} from '../saved-place-library-list-request';

export type SavedPlaceLibraryRequestResult<T> =
  | Readonly<{ kind: 'success'; value: T }>
  | Readonly<{ kind: 'problem'; problem: ClientLibraryProblem }>
  | Readonly<{ kind: 'auth'; problem: AuthProblem; retryNotBeforeEpochMs: number | null }>
  | Readonly<{ kind: 'transport'; outcomeUnknown: boolean }>;

const preserveDetailResult = async <T>(
  operation: Promise<NativePrivateRequestResult<T>>,
): Promise<SavedPlaceLibraryRequestResult<T>> => {
  try {
    const result = await operation;
    return result.kind === 'auth-problem'
      ? {
          kind: 'auth',
          problem: result.problem,
          retryNotBeforeEpochMs:
            result.retryAfterSeconds === null
              ? null
              : Date.now() + result.retryAfterSeconds * 1_000,
        }
      : result;
  } catch (error) {
    if (error instanceof NativeSavedPlaceLibraryRequestAborted) {
      return { kind: 'transport', outcomeUnknown: false };
    }
    throw error;
  }
};

export class AuthenticatedNativeSavedPlaceFavoriteRequester {
  private readonly requester: AuthenticatedNativeSavedPlaceLibraryRequester;

  constructor(dependencies: NativePrivateRequestDependencies) {
    this.requester = new AuthenticatedNativeSavedPlaceLibraryRequester(dependencies);
  }

  mutate(
    accessToken: string,
    cardId: string,
    revision: number,
    favorite: boolean,
    idempotencyKey: string,
    signal?: AbortSignal,
  ): Promise<SavedPlaceLibraryRequestResult<SavedPlaceLibraryFavoriteResponse>> {
    return preserveDetailResult(
      this.requester.requestFavorite(
        accessToken,
        cardId,
        revision,
        favorite,
        idempotencyKey,
        signal,
      ),
    );
  }

  read(
    accessToken: string,
    cardId: string,
    signal?: AbortSignal,
  ): Promise<SavedPlaceLibraryRequestResult<SavedPlaceLibraryFavoriteResponse>> {
    return preserveDetailResult(this.requester.requestFavoriteState(accessToken, cardId, signal));
  }
}
