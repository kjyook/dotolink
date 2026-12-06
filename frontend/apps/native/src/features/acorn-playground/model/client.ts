import {
  readOddEvenCollectResult,
  readOddEvenRoundResult,
  readPlaygroundError,
  readPlaygroundSettings,
  readPlaygroundState,
  readRanking,
  readScratchOpenResult,
  readTenFinishResult,
  readTenStartResult,
  type AcornTenMove,
  type OddEvenGuess,
  type PlaygroundError,
  type RankingBoard,
} from '@pinpop/shared/acorn-playground';

/** Bearer transport supplied by app composition (auth owns tokens and the route allowlist). */
export type PlaygroundWireRequest = Readonly<{
  method: 'GET' | 'PUT' | 'POST';
  path: `/playground${string}`;
  body?: string;
}>;
export type PlaygroundWireResponse =
  | Readonly<{ kind: 'response'; status: number; bytes: Uint8Array }>
  | Readonly<{ kind: 'transport' | 'auth-required' }>;
export interface PlaygroundPort {
  request(request: PlaygroundWireRequest, signal: AbortSignal): Promise<PlaygroundWireResponse>;
  /** UUIDv4 for requestId (frozen for every retry of the same action). */
  newId(): Promise<string>;
  /** Owner epoch; a change discards late responses. */
  currentEpoch(): number;
}

export type PlaygroundFailure =
  | Readonly<{ kind: 'error'; error: PlaygroundError }>
  /** Transport failure or unreadable reply: the outcome of a monetary request is unknown. */
  | Readonly<{ kind: 'unknown' }>
  | Readonly<{ kind: 'auth-required' }>
  /** The owner changed or the request was cancelled; nothing may be shown. */
  | Readonly<{ kind: 'stale' }>;
export type PlaygroundResult<T> = Readonly<{ kind: 'ok'; value: T }> | PlaygroundFailure;

const decoder = new TextDecoder();
const parse = (bytes: Uint8Array): unknown => JSON.parse(decoder.decode(bytes));

/** Typed playground API: reads retry once, money-moving writes never retry automatically. */
export class PlaygroundClient {
  constructor(
    private readonly port: PlaygroundPort,
    private readonly epoch: number,
  ) {}

  owns(): boolean {
    return this.port.currentEpoch() === this.epoch;
  }
  newRequestId(): Promise<string> {
    return this.port.newId().then((id) => id.toLowerCase());
  }

  state(signal: AbortSignal) {
    return this.read({ method: 'GET', path: '/playground' }, signal, readPlaygroundState);
  }
  ranking(board: RankingBoard, signal: AbortSignal) {
    return this.read({ method: 'GET', path: `/playground/rankings?board=${board}` }, signal, readRanking);
  }
  openScratch(requestId: string, signal: AbortSignal) {
    return this.write('/playground/scratch-tickets/open', { requestId }, signal, readScratchOpenResult);
  }
  revealScratch(ticketId: string, signal: AbortSignal) {
    return this.empty(`/playground/scratch-tickets/${ticketId}/reveal`, signal);
  }
  startTen(requestId: string, signal: AbortSignal) {
    return this.write('/playground/acorn-ten/plays', { requestId }, signal, readTenStartResult);
  }
  finishTen(playId: string, requestId: string, moves: readonly AcornTenMove[], signal: AbortSignal) {
    return this.write(`/playground/acorn-ten/plays/${playId}/finish`, { requestId, moves }, signal, readTenFinishResult);
  }
  oddEvenRound(
    body: Readonly<{ requestId: string; guess: OddEvenGuess } & ({ stake: 5 | 10 | 20 } | { chainId: string })>,
    signal: AbortSignal,
  ) {
    return this.write('/playground/odd-even/rounds', body, signal, readOddEvenRoundResult);
  }
  collect(chainId: string, requestId: string, signal: AbortSignal) {
    return this.write(`/playground/odd-even/chains/${chainId}/collect`, { requestId }, signal, readOddEvenCollectResult);
  }
  settings(rankingVisible: boolean, signal: AbortSignal) {
    return this.send({ method: 'PUT', path: '/playground/settings', body: JSON.stringify({ rankingVisible }) }, signal, readPlaygroundSettings);
  }
  acknowledgeCelebration(weekKey: string, signal: AbortSignal) {
    return this.empty(`/playground/league/celebrations/${weekKey}/ack`, signal);
  }

  private async read<T>(request: PlaygroundWireRequest, signal: AbortSignal, reader: (value: unknown) => T) {
    const first = await this.send(request, signal, reader);
    const retry =
      first.kind === 'unknown' || (first.kind === 'error' && first.error.retryable && first.error.kind === 'playground'
        && first.error.code !== 'PLAYGROUND_UNAVAILABLE');
    return retry && !signal.aborted && this.owns() ? this.send(request, signal, reader) : first;
  }
  private write<T>(path: PlaygroundWireRequest['path'], body: unknown, signal: AbortSignal, reader: (value: unknown) => T) {
    return this.send({ method: 'POST', path, body: JSON.stringify(body) }, signal, reader);
  }
  private async empty(path: PlaygroundWireRequest['path'], signal: AbortSignal): Promise<PlaygroundResult<null>> {
    return this.send({ method: 'POST', path }, signal, () => null, 204);
  }
  private async send<T>(
    request: PlaygroundWireRequest,
    signal: AbortSignal,
    reader: (value: unknown) => T,
    success = 200,
  ): Promise<PlaygroundResult<T>> {
    if (signal.aborted || !this.owns()) return { kind: 'stale' };
    let response: PlaygroundWireResponse;
    try {
      response = await this.port.request(request, signal);
    } catch {
      response = { kind: 'transport' };
    }
    if (signal.aborted || !this.owns()) return { kind: 'stale' };
    if (response.kind !== 'response') return response.kind === 'auth-required' ? { kind: 'auth-required' } : { kind: 'unknown' };
    try {
      if (response.status === success)
        return { kind: 'ok', value: reader(success === 204 ? null : parse(response.bytes)) };
      if (response.status >= 400) return { kind: 'error', error: readPlaygroundError(response.status, parse(response.bytes)) };
    } catch {
      /* Unreadable or off-contract replies are treated as an unknown outcome. */
    }
    return { kind: 'unknown' };
  }
}

/** True when the playground is closed for this owner epoch (503 or My Home unavailable). */
export const isUnavailable = (failure: PlaygroundFailure): boolean =>
  failure.kind === 'error' &&
  ((failure.error.kind === 'playground' && failure.error.code === 'PLAYGROUND_UNAVAILABLE') ||
    (failure.error.kind === 'auth' && failure.error.status === 503));
