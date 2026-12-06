import { describe, expect, it } from 'vitest';
import { PlaygroundClient } from './client';
import { fakePort, json, PLAY, stateBody, TICKET } from './playground-test-support';

const signal = () => new AbortController().signal;

describe('PlaygroundClient', () => {
  it('retries a read once after an unknown reply but never a money-moving write', async () => {
    const { port, requests } = fakePort({ '/playground/scratch': [], '/playground': [{ kind: 'transport' }, json(200, stateBody())] });
    const client = new PlaygroundClient(port, 1);
    expect((await client.state(signal())).kind).toBe('ok');
    expect(await client.openScratch('00000000-0000-4000-8000-000000000001', signal())).toEqual({ kind: 'unknown' });
    expect(requests.map((r) => r.path)).toEqual(['/playground', '/playground', '/playground/scratch-tickets/open']);
  });

  it('sends the frozen requestId bodies and exact routes', async () => {
    const { port, requests } = fakePort({});
    const client = new PlaygroundClient(port, 1);
    await client.finishTen(PLAY, 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', [[0, 0, 0, 1, 0, 100]], signal());
    await client.oddEvenRound({ requestId: 'r', guess: 'ODD', stake: 10 }, signal());
    await client.oddEvenRound({ requestId: 'r', guess: 'EVEN', chainId: TICKET }, signal());
    await client.ranking('TEN_LAST_WEEK', signal());
    expect(requests).toEqual([
      { method: 'POST', path: `/playground/acorn-ten/plays/${PLAY}/finish`, body: '{"requestId":"aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa","moves":[[0,0,0,1,0,100]]}' },
      { method: 'POST', path: '/playground/odd-even/rounds', body: '{"requestId":"r","guess":"ODD","stake":10}' },
      { method: 'POST', path: '/playground/odd-even/rounds', body: `{"requestId":"r","guess":"EVEN","chainId":"${TICKET}"}` },
      { method: 'GET', path: '/playground/rankings?board=TEN_LAST_WEEK' },
      { method: 'GET', path: '/playground/rankings?board=TEN_LAST_WEEK' },
    ]);
  });

  it('reads closed-union errors and treats off-contract replies as unknown', async () => {
    const { port } = fakePort({
      '/playground/odd-even': [
        json(409, { code: 'DOUBLE_UP_UNAVAILABLE', retryable: false, blockedReason: 'DOUBLE_UP_LIMIT' }),
        json(409, { code: 'SOMETHING_ELSE', retryable: false }),
      ],
    });
    const client = new PlaygroundClient(port, 1);
    expect(await client.collect(TICKET, 'r', signal())).toEqual({
      kind: 'error',
      error: { kind: 'playground', code: 'DOUBLE_UP_UNAVAILABLE', retryable: false, blockedReason: 'DOUBLE_UP_LIMIT' },
    });
    expect(await client.collect(TICKET, 'r', signal())).toEqual({ kind: 'unknown' });
  });

  it('accepts a bodiless 204 for reveal and drops replies after an owner change', async () => {
    const fake = fakePort({ '/playground/scratch': [{ kind: 'response', status: 204, bytes: new Uint8Array() }] });
    const client = new PlaygroundClient(fake.port, 1);
    expect(await client.revealScratch(TICKET, signal())).toEqual({ kind: 'ok', value: null });
    fake.changeOwner();
    expect(await client.state(signal())).toEqual({ kind: 'stale' });
    expect(fake.requests).toHaveLength(1);
  });
});
