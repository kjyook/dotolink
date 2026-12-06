import {
  parseSavedPlaceMapPreviewProblem,
  parseSavedPlaceMapPreviewResponse,
  settleSavedPlaceMapPreviewWithinDeadline,
  type SavedPlaceMapPreviewFailureReason,
  type SavedPlaceMapPreviewRequest,
  type SavedPlaceMapPreviewResponse,
} from '@pinpop/shared/saved-place-map-preview';

export type SavedPlaceMapPreviewRequestResult =
  | Readonly<{ kind: 'success'; response: SavedPlaceMapPreviewResponse }>
  | Readonly<{ kind: 'failure'; reason: SavedPlaceMapPreviewFailureReason }>;

export type SavedPlaceMapPreviewRequester = (
  request: SavedPlaceMapPreviewRequest,
  signal?: AbortSignal,
) => Promise<SavedPlaceMapPreviewRequestResult>;

export class SavedPlaceMapPreviewRequestAborted extends Error {
  constructor() {
    super('Saved-place map preview request was cancelled');
    this.name = 'SavedPlaceMapPreviewRequestAborted';
  }
}

interface CompletedResponse {
  readonly status: number;
  readonly contentType: string | null;
  readonly body: Uint8Array;
}

function classify(completed: CompletedResponse): SavedPlaceMapPreviewRequestResult {
  if (completed.status === 200) {
    try {
      return {
        kind: 'success',
        response: parseSavedPlaceMapPreviewResponse(
          completed.body,
          completed.status,
          completed.contentType,
        ),
      };
    } catch {
      return { kind: 'failure', reason: 'INVALID_RESPONSE' };
    }
  }

  if (completed.status === 401 || completed.status === 403) {
    return { kind: 'failure', reason: 'AUTH' };
  }

  try {
    parseSavedPlaceMapPreviewProblem(completed.body, completed.status, completed.contentType);
    return { kind: 'failure', reason: 'HTTP' };
  } catch {
    return { kind: 'failure', reason: 'INVALID_RESPONSE' };
  }
}

export async function requestSavedPlaceMapPreview(
  request: SavedPlaceMapPreviewRequest,
  externalSignal?: AbortSignal,
): Promise<SavedPlaceMapPreviewRequestResult> {
  if (externalSignal?.aborted) throw new SavedPlaceMapPreviewRequestAborted();

  const controller = new AbortController();
  let callerAborted = false;
  let rejectCaller: ((reason: SavedPlaceMapPreviewRequestAborted) => void) | null = null;
  const callerCancellation = new Promise<never>((_resolve, reject) => {
    rejectCaller = reject;
  });
  const abortFromCaller = () => {
    callerAborted = true;
    controller.abort();
    rejectCaller?.(new SavedPlaceMapPreviewRequestAborted());
  };

  externalSignal?.addEventListener('abort', abortFromCaller, { once: true });
  if (externalSignal?.aborted) abortFromCaller();

  try {
    const settled = await settleSavedPlaceMapPreviewWithinDeadline(
      () =>
        Promise.race([
          (async (): Promise<SavedPlaceMapPreviewRequestResult> => {
            const response = await fetch(request.path + (process.env.NEXT_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED === 'true' ? (request.path.includes('?') ? '&' : '?') + 'includeUserConfirmed=true' : ''), {
              method: request.method,
              cache: request.cache,
              credentials: 'same-origin',
              headers: { Accept: request.accept },
              signal: controller.signal,
            });
            const body = new Uint8Array(await response.arrayBuffer());
            return classify({
              status: response.status,
              contentType: response.headers.get('Content-Type'),
              body,
            });
          })(),
          callerCancellation,
        ]),
      () => controller.abort(),
    );

    if (callerAborted) throw new SavedPlaceMapPreviewRequestAborted();
    if (settled.kind === 'DEADLINE') return { kind: 'failure', reason: 'DEADLINE' };
    if (settled.kind === 'FAILED') return { kind: 'failure', reason: 'NETWORK' };
    return settled.value;
  } finally {
    externalSignal?.removeEventListener('abort', abortFromCaller);
  }
}
