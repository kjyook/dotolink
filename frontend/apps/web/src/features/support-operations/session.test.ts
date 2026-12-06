import { describe, expect, it, vi } from 'vitest';
import { createSupportIdempotencyKey } from '@pinpop/shared/support';
import type { CommunicationOwner, WebCommunicationPort, WebCommunicationResult } from '../auth';
import { WebOperatorSession } from './session';
const owner = () => Object.freeze({}) as CommunicationOwner;
function deferred<T>() {
  let resolve!: (value: T) => void;
  return {
    promise: new Promise<T>((done) => {
      resolve = done;
    }),
    resolve: (value: T) => resolve(value),
  };
}
async function flush() {
  for (let i = 0; i < 30; i++) await Promise.resolve();
}
function fixture() {
  const state = { owner: owner() as CommunicationOwner | null };
  const prepare = vi.fn(async () => state.owner);
  const request = vi.fn<WebCommunicationPort['request']>(
    async (): Promise<WebCommunicationResult> => ({
      kind: 'transport',
      reason: 'network',
      outcomeUnknown: true,
    }),
  );
  const port: WebCommunicationPort = {
    prepare,
    request,
    currentOwner: () => state.owner,
    checkOwner: (value) => value === state.owner,
    registerCleanup: () => () => undefined,
    createKey: async () =>
      createSupportIdempotencyKey(Date.now(), '11111111-1111-4111-8111-111111111111'),
  };
  return { port, state, prepare, request };
}
describe('operator route admission', () => {
  it('does not prepare on public or blocked routes and discards late preparation after a route hide', async () => {
    const f = fixture(),
      session = new WebOperatorSession(),
      waiting = deferred<CommunicationOwner | null>();
    session.setContext(f.port, true, false, true);
    session.setContext(f.port, false, true, true);
    expect(f.prepare).not.toHaveBeenCalled();
    f.prepare.mockImplementationOnce(() => waiting.promise);
    session.setContext(f.port, true, true, true);
    session.setContext(f.port, true, false, true);
    waiting.resolve(f.state.owner);
    await flush();
    expect(session.snapshot().model).toBeNull();
    expect(f.request).not.toHaveBeenCalled();
    session.setContext(f.port, true, true, true);
    await flush();
    expect(session.snapshot().model?.owner).toBe(f.state.owner);
    session.clear();
    expect(session.snapshot().model).toBeNull();
  });
});
