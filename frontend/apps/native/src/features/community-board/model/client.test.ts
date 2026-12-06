import { describe, expect, it } from 'vitest';
import { CommunityClient, type CommunityPort, type CommunityWireRequest, type CommunityWireResponse } from './client';

const POST = '0f8fad5b-d9cb-469f-a165-70867728950e';
const AT = '2026-11-19T01:02:03.123456Z';
const json = (status: number, body: unknown): CommunityWireResponse => ({ kind: 'response', status, bytes: new TextEncoder().encode(JSON.stringify(body)) });
const text = (status: number, body: string): CommunityWireResponse => ({ kind: 'response', status, bytes: new TextEncoder().encode(body) });
const authProblem = (status: number, code: string) =>
  json(status, { type: 'https://pinpop.example/problems/auth', title: 'Auth', status, code, retryable: status === 503 });

/** Every request gets the same reply; the requests are recorded. */
function client(reply: CommunityWireResponse) {
  const requests: CommunityWireRequest[] = [];
  const port: CommunityPort = {
    request: async request => (requests.push(request), reply),
    newId: async () => '00000000-0000-4000-8000-000000000001',
    currentEpoch: () => 1,
  };
  return { api: new CommunityClient(port, 1), requests };
}
const signal = () => new AbortController().signal;
const read = (reply: CommunityWireResponse) => {
  const { api, requests } = client(reply);
  return api.best(signal()).then(result => ({ result, calls: requests.length }));
};
const write = (reply: CommunityWireResponse) => {
  const { api, requests } = client(reply);
  return api.create({ requestId: '00000000-0000-4000-8000-000000000001', topic: 'FREE', body: '안녕하세요', cardIds: [] }, signal())
    .then(result => ({ result, calls: requests.length }));
};

const UNAVAILABLE = { kind: 'unavailable' };
const GENERAL_READ = { kind: 'unknown', outcomeUnknown: false };
const GENERAL_WRITE = { kind: 'unknown', outcomeUnknown: true };

describe('CommunityClient response classification (R8)', () => {
  it.each<[string, CommunityWireResponse]>([
    ['503 COMMUNITY_UNAVAILABLE (closed gate)', json(503, { code: 'COMMUNITY_UNAVAILABLE', retryable: true })],
    ['requester unsupported (no community routes, refresh replay 401/403)', { kind: 'unsupported' }],
    ['an off-contract 404 JSON body', json(404, { timestamp: AT, status: 404, error: 'Not Found' })],
    ['an off-contract 404 non-JSON body', text(404, '<html>Not Found</html>')],
  ])('treats %s as "준비 중" and does not retry', async (_name, reply) => {
    expect(await read(reply)).toEqual({ result: UNAVAILABLE, calls: 1 });
    expect((await write(reply)).result).toEqual(UNAVAILABLE);
  });

  it.each<[string, CommunityWireResponse]>([
    ['503 TEMPORARILY_UNAVAILABLE', json(503, { code: 'TEMPORARILY_UNAVAILABLE', retryable: true })],
    ['an inherited auth 503', authProblem(503, 'AUTH_TEMPORARILY_UNAVAILABLE')],
    ['an unknown error code', json(503, { code: 'SOMETHING_NEW', retryable: true })],
    ['a mismatched status/retry policy', json(500, { code: 'TEMPORARILY_UNAVAILABLE', retryable: true })],
    ['an off-contract 500 body', text(500, 'Internal Server Error')],
    ['an off-contract 502 JSON body', json(502, { message: 'Bad Gateway' })],
    ['a 2xx the reader refuses', json(200, { schemaVersion: 'community-board.v1', serverTime: AT, items: 'nope' })],
    ['a 2xx with another schemaVersion', json(200, { schemaVersion: 'community-board.v2', serverTime: AT, weekKey: '2026-11-16', items: [] })],
    ['an unexpected 2xx status', json(202, {})],
    ['a non-JSON 2xx body', text(200, 'ok')],
  ])('treats %s as a general failure: a read retries once, a write keeps its outcome unknown', async (_name, reply) => {
    expect(await read(reply)).toEqual({ result: GENERAL_READ, calls: 2 });
    expect(await write(reply)).toEqual({ result: GENERAL_WRITE, calls: 1 });
  });

  it('keeps closed-union errors and non-503 auth problems as they are', async () => {
    expect((await read(json(429, { code: 'RATE_LIMITED', retryable: true }))).result).toMatchObject({ kind: 'error', code: 'RATE_LIMITED' });
    expect((await read(json(404, { code: 'POST_NOT_FOUND', retryable: false }))).result).toMatchObject({ kind: 'error', code: 'POST_NOT_FOUND' });
    expect((await read(authProblem(403, 'AUTH_FORBIDDEN'))).result).toMatchObject({ kind: 'error', code: 'AUTH' });
    expect((await read({ kind: 'auth-required' })).result).toEqual({ kind: 'auth-required' });
  });

  it('retries a transport failure of a read once and reports a write as outcome unknown', async () => {
    expect(await read({ kind: 'transport', outcomeUnknown: false })).toEqual({ result: GENERAL_READ, calls: 2 });
    expect(await write({ kind: 'transport', outcomeUnknown: true })).toEqual({ result: GENERAL_WRITE, calls: 1 });
  });

  it('accepts a post without places', async () => {
    const post = { postId: POST, topic: 'FREE', body: '안녕하세요', bodyTruncated: false, author: { displayName: '익명 다람쥐', avatar: null, isMe: true },
      places: [], reactions: { like: { count: 0, mine: false }, wantToGo: { count: 0, mine: false } }, commentCount: 0, createdAt: AT,
      editedAt: null, revision: 1, review: null };
    const { result } = await write(json(201, { schemaVersion: 'community-board.v1', serverTime: AT, post }));
    expect(result).toMatchObject({ kind: 'ok', value: { post: { places: [] } } });
  });
});

describe('CommunityClient images', () => {
  const image = (reply: CommunityWireResponse) => client(reply).api.image(POST, 0, signal());

  it('leaves 503 and 429 uncached (unknown) and a missing photo as PLACE_NOT_FOUND', async () => {
    expect(await image(json(503, { code: 'TEMPORARILY_UNAVAILABLE', retryable: true }))).toEqual(GENERAL_READ);
    expect(await image(json(429, { code: 'RATE_LIMITED', retryable: true }))).toEqual(GENERAL_READ);
    expect(await image(json(404, { code: 'PLACE_NOT_FOUND', retryable: false }))).toMatchObject({ kind: 'error', code: 'PLACE_NOT_FOUND' });
    expect(await image({ kind: 'unsupported' })).toMatchObject({ kind: 'error', code: 'PLACE_NOT_FOUND' });
    expect(await image({ kind: 'image', dataUri: 'data:image/jpeg;base64,AA==' })).toEqual({ kind: 'ok', value: 'data:image/jpeg;base64,AA==' });
  });
});
