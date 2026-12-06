import { describe, expect, it, vi } from 'vitest';
import { createSupportIdempotencyKey } from '@pinpop/shared/support';
import type { CommunicationOwner, WebCommunicationPort, WebCommunicationResult } from '../auth';
import { WebSupportSession } from './session';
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
describe('app-session inquiry admission and reservoir', () => {
  it('performs no Auth or feature IO during cold public entry and context-only changes', () => {
    const f = fixture(),
      session = new WebSupportSession();
    session.setContext(f.port, false, false, true);
    session.setContext(f.port, true, false, true);
    session.open();
    expect(f.prepare).not.toHaveBeenCalled();
    expect(f.request).not.toHaveBeenCalled();
    session.setContext(f.port, true, true, true);
    expect(f.prepare).not.toHaveBeenCalled();
    expect(session.snapshot().model).toBeNull();
  });
  it.each(['route', 'policy', 'close'] as const)(
    'never opens from a preparation completing after %s hides it',
    async (cause) => {
      const f = fixture(),
        waiting = deferred<CommunicationOwner | null>(),
        session = new WebSupportSession();
      f.prepare.mockImplementationOnce(() => waiting.promise);
      session.setContext(f.port, true, true, true);
      session.open();
      expect(session.snapshot().preparing).toBe(true);
      if (cause === 'route') session.setContext(f.port, true, false, true);
      else if (cause === 'policy') session.setContext(f.port, false, true, true);
      else session.closePreparation();
      waiting.resolve(f.state.owner);
      await flush();
      session.setContext(f.port, true, true, true);
      expect(session.snapshot()).toMatchObject({
        model: null,
        preparing: false,
        preparationOpen: false,
      });
      expect(f.request).not.toHaveBeenCalled();
      session.open();
      await flush();
      expect(session.snapshot().model?.snapshot().open).toBe(true);
    },
  );
  it('keeps same-owner input and an unknown body/key through policy and CSR route hides, with no automatic POST', async () => {
    const f = fixture(),
      session = new WebSupportSession();
    session.setContext(f.port, true, true, true);
    session.open();
    await flush();
    const model = session.snapshot().model!;
    model.edit({ title: '보존할 제목', body: '보존할 내용' });
    await model.submit();
    expect(model.snapshot().uncertain).toBe(true);
    expect(session.shouldWarn()).toBe(true);
    const first = f.request.mock.calls[0];
    session.setContext(f.port, false, true, true);
    session.setContext(f.port, true, false, true);
    session.setContext(f.port, true, true, true);
    expect(session.snapshot().model).toBe(model);
    expect(model.snapshot().open).toBe(false);
    expect(f.request).toHaveBeenCalledTimes(1);
    session.open();
    await model.submit();
    expect(f.request.mock.calls[1]![0]).toEqual(first![0]);
    expect(f.request.mock.calls[1]![2]).toBe(first![2]);
    expect(model.snapshot().draft.body).toBe('보존할 내용');
  });
  it('clears repeated A/B/C owner reservoirs and invalidates a late admission on root cleanup', async () => {
    const f = fixture(),
      session = new WebSupportSession();
    for (let i = 0; i < 3; i++) {
      f.state.owner = owner();
      session.setContext(f.port, true, true, true);
      session.open();
      await flush();
      const model = session.snapshot().model!;
      model.edit({ body: '비공개 ' + i });
      session.clear();
      expect(session.snapshot().model).toBeNull();
      expect(model.snapshot().draft.body).toBe('');
      expect(model.snapshot().open).toBe(false);
    }
    const waiting = deferred<CommunicationOwner | null>();
    f.prepare.mockImplementationOnce(() => waiting.promise);
    session.open();
    session.clear();
    waiting.resolve(f.state.owner);
    await flush();
    expect(session.snapshot().model).toBeNull();
  });
  it('drops prior-owner models on observed replacement before reopening', async () => {
    const f = fixture(),
      session = new WebSupportSession();
    session.setContext(f.port, true, true, true);
    session.open();
    await flush();
    const model = session.snapshot().model!;
    model.edit({ body: '이전 소유자 내용' });
    f.state.owner = owner();
    session.setContext(f.port, true, true, true);
    expect(session.snapshot().model).toBeNull();
    expect(model.snapshot().draft.body).toBe('');
    session.open();
    await flush();
    expect(session.snapshot().model?.owner).toBe(f.state.owner);
  });
});
