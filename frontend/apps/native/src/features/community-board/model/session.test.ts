import { describe, expect, it } from 'vitest';
import type { CommunityPort, CommunityWireRequest, CommunityWireResponse } from './client';
import { CommunitySession } from './session';

const POST = '0f8fad5b-d9cb-469f-a165-70867728950e';
const CARD = '7c9e6679-7425-40de-944b-e07fc1f90ae7';
const AT = '2026-11-19T01:02:03.123456Z';
const author = { displayName: '느긋한 수달 #2041', avatar: null, isMe: true };
const place = { position: 0, available: true, name: '느린 오후', categoryLabel: '양식', regionLabel: '마포구 망원동', thumbnailAvailable: false, savedByMe: false };
const post = (overrides: Record<string, unknown> = {}) => ({
  postId: POST, topic: 'FOOD', body: '파스타집 찾았어요\n라구가 맛있어요', bodyTruncated: false, author, places: [place],
  reactions: { like: { count: 1, mine: false }, wantToGo: { count: 0, mine: false } }, commentCount: 0, createdAt: AT, editedAt: null,
  revision: 1, review: null, ...overrides,
});
const json = (status: number, body: unknown): CommunityWireResponse => ({ kind: 'response', status, bytes: new TextEncoder().encode(JSON.stringify(body)) });
const v1 = (body: Record<string, unknown>) => ({ schemaVersion: 'community-board.v1', serverTime: AT, ...body });
const page = (items: unknown[]) => v1({ items, nextCursor: null });
const unavailable = () => json(503, { code: 'COMMUNITY_UNAVAILABLE', retryable: true });
const temporarily = () => json(503, { code: 'TEMPORARILY_UNAVAILABLE', retryable: true });
const transport = (outcomeUnknown = false): CommunityWireResponse => ({ kind: 'transport', outcomeUnknown });
const flush = () => new Promise(resolve => setTimeout(resolve, 0));

/** Scripted port: each request takes the next reply for its `METHOD path` prefix. */
function setup(script: Record<string, CommunityWireResponse[]> = {}, enabled = true) {
  let epoch = 1;
  let clock = 1_000_000;
  let ids = 0;
  let saved = 0;
  const requests: CommunityWireRequest[] = [];
  const port: CommunityPort = {
    request: async request => {
      requests.push(request);
      const line = `${request.method} ${request.path}`;
      const key = Object.keys(script).sort((a, b) => b.length - a.length).find(prefix => line.startsWith(prefix));
      return (key ? script[key]!.shift() : undefined) ?? transport();
    },
    newId: async () => `00000000-0000-4000-8000-${String(++ids).padStart(12, '0')}`,
    currentEpoch: () => epoch,
  };
  const session = new CommunitySession(port, 1, { enabled, onPlaceSaved: () => (saved += 1), now: () => clock });
  return { session, requests, changeOwner: () => (epoch += 1), saved: () => saved, advance: (ms: number) => (clock += ms) };
}

describe('CommunitySession village entry', () => {
  it('opens only for 마을회관 without any request, and never when the flag is off', () => {
    const { session, requests } = setup();
    for (const index of [1, 2, 3, 4, 5]) expect(session.buildingPress(index)).toBe(false);
    expect(session.buildingPress(0)).toBe(true);
    expect(session.snapshot()).toMatchObject({ sheet: true, sheetSeen: true, pages: [] });
    expect(session.buildingPress(0)).toBe(false);
    expect(requests).toHaveLength(0);
    const off = setup({}, false);
    expect(off.session.buildingPress(0)).toBe(false);
  });

  it('shows "준비 중" after a closed gate, keeps the building glow-only for 60 seconds and then asks the server again', async () => {
    const { session, requests, advance } = setup({
      'GET /best': [unavailable(), json(200, v1({ weekKey: '2026-11-16', items: [] }))],
      'GET /posts': [unavailable(), json(200, page([post()]))],
    });
    session.buildingPress(0);
    session.openFromSheet();
    await flush();
    expect(session.snapshot()).toMatchObject({ unavailable: true, pages: ['home'] });
    session.leave();
    expect(session.buildingPress(0)).toBe(false);
    advance(59_999);
    expect(session.buildingPress(0)).toBe(false);
    expect(session.snapshot()).toMatchObject({ unavailable: true, sheet: false });
    advance(1);
    expect(session.buildingPress(0)).toBe(true);
    expect(session.snapshot()).toMatchObject({ unavailable: false, sheet: true });
    expect(requests).toHaveLength(2);
    session.openFromSheet();
    await flush();
    expect(requests).toHaveLength(4);
    expect(session.snapshot()).toMatchObject({ unavailable: false, pages: ['home'], home: { phase: 'ready', feed: [{ postId: POST }] } });
  });

  it('says "준비 중" on SHARE within 60 seconds and opens the share sheet after that', async () => {
    const { session, advance } = setup({ 'GET /attachable-places?cardId=': [unavailable()] });
    const card = { cardId: CARD, name: '느린 오후', categoryLabel: null, regionLabel: null };
    session.requestShare(card);
    await session.confirmShare();
    session.dismissNotice();
    advance(30_000);
    session.requestShare(card);
    expect(session.snapshot()).toMatchObject({ share: null, notice: { message: '커뮤니티를 준비 중이에요', icon: 'clock' } });
    advance(30_000);
    session.requestShare(card);
    expect(session.snapshot()).toMatchObject({ unavailable: false, share: { cardId: CARD } });
  });

  it('never shows "준비 중" for a general failure: reads retry once and then offer 다시 시도', async () => {
    const { session, requests } = setup({
      'GET /best': [temporarily(), temporarily(), json(200, v1({ weekKey: '2026-11-16', items: [] }))],
      'GET /posts': [temporarily(), json(500, { error: 'boom' }), json(200, page([post()]))],
    });
    session.buildingPress(0);
    session.openFromSheet();
    await flush();
    expect(requests.map(r => r.path)).toEqual(['/best', '/posts', '/best', '/posts']);
    expect(session.snapshot()).toMatchObject({ unavailable: false, pages: ['home'], home: { phase: 'error' } });
    await session.refreshHome(true);
    expect(session.snapshot()).toMatchObject({ unavailable: false, home: { phase: 'ready', feed: [{ postId: POST }] } });
    session.leave();
    expect(session.buildingPress(0)).toBe(true);
  });

  it('treats a server without community routes (off-contract 404) as unavailable', async () => {
    const { session } = setup({ 'GET /best': [json(404, { timestamp: AT, status: 404, error: 'Not Found' })], 'GET /posts': [json(404, { error: 'Not Found' })] });
    session.buildingPress(0);
    session.openFromSheet();
    await flush();
    expect(session.snapshot().unavailable).toBe(true);
  });

  it('shows "준비 중" for a server without community routes, on the board and on the first share', async () => {
    const board = setup({ 'GET /best': [{ kind: 'unsupported' }], 'GET /posts': [{ kind: 'unsupported' }] });
    board.session.buildingPress(0);
    board.session.openFromSheet();
    await flush();
    expect(board.session.snapshot()).toMatchObject({ unavailable: true, pages: ['home'] });
    const share = setup({ 'GET /attachable-places?cardId=': [{ kind: 'unsupported' }] });
    share.session.requestShare({ cardId: CARD, name: '느린 오후', categoryLabel: null, regionLabel: null });
    await share.session.confirmShare();
    expect(share.session.snapshot()).toMatchObject({ pages: [], compose: null, unavailable: true, notice: { message: '커뮤니티를 준비 중이에요' } });
  });

  it('loads BEST and the feed, filters by topic and discards replies after an owner change', async () => {
    const fake = setup({
      'GET /best': [json(200, v1({ weekKey: '2026-11-16', items: [{ rank: 1, post: post() }] }))],
      'GET /posts?topic=CAFE': [json(200, page([post({ topic: 'CAFE' })]))],
      'GET /posts': [json(200, page([post()]))],
    });
    fake.session.buildingPress(0);
    fake.session.openFromSheet();
    await flush();
    expect(fake.session.snapshot().home).toMatchObject({ phase: 'ready', best: [{ rank: 1 }], feed: [{ postId: POST }] });
    fake.changeOwner();
    fake.session.setTopic('CAFE');
    await flush();
    expect(fake.session.snapshot().home.feed).toHaveLength(0);
    expect(fake.requests.map(r => r.path)).toEqual(['/best', '/posts']);
  });
});

describe('CommunitySession writes', () => {
  it('posts a story without places', async () => {
    const fake = setup({
      'POST /posts': [json(201, v1({ post: post({ topic: 'FREE', places: [] }) }))],
      'GET /best': [json(200, v1({ weekKey: '2026-11-16', items: [] }))],
      'GET /posts': [json(200, page([post({ topic: 'FREE', places: [] })]))],
    });
    fake.session.buildingPress(0);
    fake.session.openFromSheet();
    fake.session.startCompose();
    fake.session.editCompose({ topic: 'FREE', body: '동네 산책 같이 해요' });
    expect(fake.session.canSubmit()).toBe(true);
    await fake.session.submit();
    expect(bodyOf(fake.requests.find(r => r.method === 'POST'))).toMatchObject({ topic: 'FREE', body: '동네 산책 같이 해요', cardIds: [] });
    expect(fake.session.snapshot()).toMatchObject({ pages: ['home'], compose: null, unavailable: false, home: { feed: [{ postId: POST, places: [] }] } });
  });

  it('keeps the draft, the page and the requestId after a general failure and posts once on retry', async () => {
    const fake = setup({ 'POST /posts': [temporarily(), json(200, { unexpected: true }), json(201, v1({ post: post({ places: [] }) }))] });
    fake.session.startCompose();
    fake.session.editCompose({ body: '쓰던 글' });
    await fake.session.submit();
    expect(fake.session.snapshot()).toMatchObject({ unavailable: false, pages: ['compose'], compose: { body: '쓰던 글', submitting: false,
      error: '결과를 확인하지 못했어요. 다시 눌러 주세요' } });
    await fake.session.submit();
    expect(fake.session.snapshot()).toMatchObject({ unavailable: false, pages: ['compose'], compose: { body: '쓰던 글' } });
    await fake.session.submit();
    const ids = fake.requests.filter(r => r.method === 'POST').map(r => bodyOf(r).requestId);
    expect(ids).toHaveLength(3);
    expect(new Set(ids).size).toBe(1);
    expect(fake.session.snapshot()).toMatchObject({ pages: [], compose: null });
  });

  it('keeps the share sheet open after a general failure of 글 쓰러 가기', async () => {
    const fake = setup({ 'GET /attachable-places?cardId=': [temporarily(), temporarily()] });
    fake.session.requestShare({ cardId: CARD, name: '느린 오후', categoryLabel: null, regionLabel: null });
    await fake.session.confirmShare();
    expect(fake.requests).toHaveLength(2);
    expect(fake.session.snapshot()).toMatchObject({ unavailable: false, share: { cardId: CARD }, pending: {}, notice: { message: '잠시 후 다시 시도해 주세요' } });
  });

  it('closes the composer with "준비 중" only for a closed gate', async () => {
    const fake = setup({ 'POST /posts': [unavailable()] });
    fake.session.startCompose();
    fake.session.editCompose({ body: '쓰던 글' });
    await fake.session.submit();
    expect(fake.session.snapshot()).toMatchObject({ unavailable: true, compose: null, notice: { message: '커뮤니티를 준비 중이에요' } });
  });

  it('reuses the requestId after an unknown create outcome and posts once', async () => {
    const fake = setup({
      'GET /attachable-places?cardId=': [json(200, page([{ cardId: CARD, name: '느린 오후', categoryLabel: '양식', regionLabel: '마포구 망원동',
        thumbnailAvailable: false, shareable: true, reason: null }]))],
      'POST /posts': [transport(true), json(201, v1({ post: post() }))],
    });
    fake.session.requestShare({ cardId: CARD, name: '느린 오후', categoryLabel: '양식', regionLabel: null });
    expect(fake.requests).toHaveLength(0);
    await fake.session.confirmShare();
    expect(fake.session.snapshot()).toMatchObject({ pages: ['compose'], compose: { origin: 'share', places: [{ cardId: CARD }] } });
    fake.session.editCompose({ body: '  파스타집 찾았어요  ' });
    await fake.session.submit();
    expect(fake.session.snapshot().compose).toMatchObject({ submitting: false, error: expect.stringContaining('다시') });
    await fake.session.submit();
    const creates = fake.requests.filter(r => r.method === 'POST');
    expect(creates.map(r => JSON.parse(r.body!).requestId)).toEqual([expect.any(String), JSON.parse(creates[0]!.body!).requestId]);
    expect(JSON.parse(creates[1]!.body!)).toMatchObject({ topic: 'FOOD', body: '파스타집 찾았어요', cardIds: [CARD] });
    // Share origin returns to the saved-place detail with the result notice.
    expect(fake.session.snapshot()).toMatchObject({ pages: [], compose: null, notice: { message: '커뮤니티에 올렸어요' } });
  });

  it('stays on the detail with "준비 중" when the first 글 쓰러 가기 meets a closed server', async () => {
    const fake = setup({ 'GET /attachable-places?cardId=': [unavailable()] });
    fake.session.requestShare({ cardId: CARD, name: '느린 오후', categoryLabel: null, regionLabel: null });
    await fake.session.confirmShare();
    expect(fake.session.snapshot()).toMatchObject({ pages: [], compose: null, share: null, unavailable: true, notice: { message: '커뮤니티를 준비 중이에요' } });
    fake.session.requestShare({ cardId: CARD, name: '느린 오후', categoryLabel: null, regionLabel: null });
    expect(fake.session.snapshot().share).toBeNull();
  });

  it('shows the reason for an unshareable card and keeps 올리기 disabled', async () => {
    const fake = setup({ 'GET /attachable-places?cardId=': [json(200, page([{ cardId: CARD, name: '직접 등록', categoryLabel: '기타', regionLabel: null,
      thumbnailAvailable: false, shareable: false, reason: 'USER_CONFIRMED' }]))] });
    fake.session.requestShare({ cardId: CARD, name: '직접 등록', categoryLabel: null, regionLabel: null });
    await fake.session.confirmShare();
    fake.session.editCompose({ body: '본문' });
    expect(fake.session.snapshot().compose?.places[0]).toMatchObject({ shareable: false, reason: 'USER_CONFIRMED' });
    expect(fake.session.canSubmit()).toBe(false);
    // Removing it from the SHARE composer leaves a story without places, which may be posted.
    fake.session.removePlace(0);
    expect(fake.session.snapshot().compose).toMatchObject({ origin: 'share', places: [] });
    expect(fake.session.canSubmit()).toBe(true);
  });

  it('refetches the latest post on a revision conflict while editing', async () => {
    const fake = setup({
      'PUT /posts/': [json(409, { code: 'REVISION_CONFLICT', retryable: false })],
      'GET /posts/': [json(200, v1({ post: post({ revision: 3, body: '최신 본문' }) }))],
    });
    fake.session.startEdit(post() as never);
    fake.session.editCompose({ body: '내가 고친 본문' });
    await fake.session.submit();
    expect(fake.session.snapshot().compose).toMatchObject({ revision: 3, body: '최신 본문', submitting: false });
    expect(JSON.parse(fake.requests[0]!.body!)).toEqual({ expectedRevision: 1, topic: 'FOOD', body: '내가 고친 본문' });
  });

  it('caches a missing photo but leaves a 503 photo uncached for the next render', async () => {
    const fake = setup({ [`GET /posts/${POST}/places/0/image`]: [temporarily()], [`GET /posts/${POST}/places/1/image`]: [json(404, { code: 'PLACE_NOT_FOUND', retryable: false })] });
    await fake.session.loadImage(POST, 0);
    await fake.session.loadImage(POST, 1);
    expect(fake.session.snapshot().images).toEqual({ [`${POST}/1`]: 'missing' });
    expect(fake.session.snapshot().unavailable).toBe(false);
  });

  it('saves a place idempotently and asks the library and My Home to refresh', async () => {
    const fake = setup({ 'POST /posts/': [json(200, { schemaVersion: 'community-board.v1', cardId: CARD, outcome: 'CREATED' })] });
    await fake.session.savePlace(post() as never, 0);
    expect(fake.requests[0]).toMatchObject({ method: 'POST', path: `/posts/${POST}/places/0/save` });
    expect(fake.saved()).toBe(1);
    expect(fake.session.snapshot().notice?.message).toBe('내 보관함에 담았어요');
  });

  it('ticks up to five places in the sheet and adds them together', async () => {
    const items = Array.from({ length: 7 }, (_, i) => ({ cardId: `0f8fad5b-d9cb-469f-a165-7086772895${String(i).padStart(2, '0')}`, name: `장소 ${i}`,
      categoryLabel: '카페', regionLabel: null, thumbnailAvailable: false, shareable: i !== 6, reason: i === 6 ? 'USER_CONFIRMED' : null }));
    const fake = setup({ 'GET /attachable-places': [json(200, page(items))] });
    fake.session.startCompose();
    await fake.session.openAttach();
    for (const item of fake.session.snapshot().attach.items) fake.session.togglePick(item);
    expect(fake.session.snapshot().attach.selected.map(item => item.name)).toEqual(['장소 0', '장소 1', '장소 2', '장소 3', '장소 4']);
    fake.session.togglePick(fake.session.snapshot().attach.items[1]!);
    fake.session.confirmPicks();
    expect(fake.session.snapshot()).toMatchObject({ attach: { open: false, selected: [] } });
    expect(fake.session.snapshot().compose?.places.map(place => place.name)).toEqual(['장소 0', '장소 2', '장소 3', '장소 4']);
  });

  it('returns to the board with the new story on top after posting from the board', async () => {
    const fake = setup({
      'GET /attachable-places': [json(200, page([{ cardId: CARD, name: '느린 오후', categoryLabel: '양식', regionLabel: null, thumbnailAvailable: false,
        shareable: true, reason: null }]))],
      'POST /posts': [json(201, v1({ post: post() }))],
      'GET /best': [json(200, v1({ weekKey: '2026-11-16', items: [] }))],
      'GET /posts': [json(200, page([post()]))],
    });
    fake.session.buildingPress(0);
    fake.session.openFromSheet();
    fake.session.startCompose();
    await fake.session.openAttach();
    fake.session.togglePick(fake.session.snapshot().attach.items[0]!);
    fake.session.confirmPicks();
    fake.session.editCompose({ body: '파스타집 찾았어요' });
    await fake.session.submit();
    expect(fake.session.snapshot()).toMatchObject({ pages: ['home'], compose: null, home: { feed: [{ postId: POST }] },
      notice: { message: '장소 이야기를 올렸어요', icon: 'check' } });
  });

  it('discards drafts and late replies on reset', async () => {
    const fake = setup({
      'GET /attachable-places?cardId=': [json(200, page([{ cardId: CARD, name: '느린 오후', categoryLabel: '양식', regionLabel: null,
        thumbnailAvailable: false, shareable: true, reason: null }]))],
      'POST /posts': [json(201, v1({ post: post() }))],
    });
    fake.session.requestShare({ cardId: CARD, name: '느린 오후', categoryLabel: null, regionLabel: null });
    await fake.session.confirmShare();
    fake.session.editCompose({ body: '쓰던 글' });
    expect(fake.session.canSubmit()).toBe(true);
    fake.requests.length = 0;
    fake.session.reset();
    expect(fake.session.isDisposed).toBe(true);
    await fake.session.submit();
    expect(fake.requests).toHaveLength(0);
  });
});

const COMMENT = '3f2504e0-4f89-41d3-9a0c-0305e82c3301';
const BLOCK = '9b2c1c3e-6f4a-4a7e-8d2b-1e2f3a4b5c6d';
const neighbor = { displayName: '졸린 너구리 #3318', avatar: null, isMe: false };
const comment = (overrides: Record<string, unknown> = {}) => ({
  commentId: COMMENT, body: '저도 단골이에요', author, createdAt: AT, editedAt: null, revision: 1, review: null, ...overrides,
});
const bodyOf = (request: CommunityWireRequest | undefined) => JSON.parse(request?.body ?? 'null') as Record<string, unknown>;

/** Opens the detail of POST with the given comments already loaded. */
async function openThread(script: Record<string, CommunityWireResponse[]>, comments: unknown[] = [], postOverrides: Record<string, unknown> = {}) {
  const harness = setup({
    'GET /posts/': [json(200, v1({ post: post({ commentCount: comments.length, ...postOverrides }) }))],
    [`GET /posts/${POST}/comments`]: [json(200, page(comments))],
    ...script,
  });
  harness.session.openPost(POST);
  await flush();
  return harness;
}

describe('CommunitySession comments, reports and blocks', () => {
  it('posts a comment, appends it and counts it on the post', async () => {
    const { session, requests } = await openThread({ [`POST /posts/${POST}/comments`]: [json(201, v1({ comment: comment() }))] });
    expect(await session.submitComment(POST, '  저도 단골이에요  ')).toBe(true);
    expect(bodyOf(requests.at(-1))).toMatchObject({ body: '저도 단골이에요' });
    expect(session.snapshot().posts[POST]).toMatchObject({ comments: [{ commentId: COMMENT }], post: { commentCount: 1 } });
    expect(session.snapshot().commentInput).toBe(1);
  });

  it('keeps the requestId for a retry after an unknown outcome and refuses an empty or too long comment', async () => {
    const { session, requests } = await openThread({ [`POST /posts/${POST}/comments`]: [transport(true), json(201, v1({ comment: comment() }))] });
    expect(await session.submitComment(POST, '   ')).toBe(false);
    expect(await session.submitComment(POST, '가'.repeat(301))).toBe(false);
    expect(await session.submitComment(POST, '저도 단골이에요')).toBe(false);
    expect(await session.submitComment(POST, '저도 단골이에요')).toBe(true);
    const writes = requests.filter(request => request.method === 'POST');
    expect(writes).toHaveLength(2);
    expect(bodyOf(writes[0]).requestId).toBe(bodyOf(writes[1]).requestId);
  });

  it('says how often comments may be written after a 429', async () => {
    const { session } = await openThread({ [`POST /posts/${POST}/comments`]: [json(429, { code: 'RATE_LIMITED', retryable: true })] });
    expect(await session.submitComment(POST, '또 써요')).toBe(false);
    expect(session.snapshot().notice).toMatchObject({ message: '조금 뒤에 다시 쓸 수 있어요', icon: 'clock' });
  });

  it('edits my comment with its revision and reloads the thread on a conflict', async () => {
    const { session, requests } = await openThread({
      [`PUT /comments/${COMMENT}`]: [json(200, v1({ comment: comment({ body: '고쳤어요', revision: 2 }) })), json(409, { code: 'REVISION_CONFLICT', retryable: false })],
    }, [comment()]);
    session.startCommentEdit(POST, comment() as never);
    expect(session.snapshot().commentEdit).toMatchObject({ commentId: COMMENT, revision: 1 });
    expect(await session.submitComment(POST, '고쳤어요')).toBe(true);
    expect(bodyOf(requests.at(-1))).toEqual({ expectedRevision: 1, body: '고쳤어요' });
    expect(session.snapshot()).toMatchObject({ commentEdit: null, posts: { [POST]: { comments: [{ body: '고쳤어요', revision: 2 }] } } });
    session.startCommentEdit(POST, comment({ revision: 2 }) as never);
    expect(await session.submitComment(POST, '다시 고쳐요')).toBe(false);
    expect(session.snapshot()).toMatchObject({ commentEdit: null, notice: { message: '다른 곳에서 댓글이 바뀌었어요. 최신 댓글을 다시 불러왔어요' } });
    expect(requests.filter(request => request.path === `/posts/${POST}`)).toHaveLength(2);
  });

  it('never edits a neighbor comment and deletes mine with a lower count', async () => {
    const { session } = await openThread({ [`DELETE /comments/${COMMENT}`]: [{ kind: 'response', status: 204, bytes: new Uint8Array(0) }] }, [comment()]);
    session.startCommentEdit(POST, comment({ author: neighbor }) as never);
    expect(session.snapshot().commentEdit).toBeNull();
    await session.deleteComment(POST, COMMENT);
    expect(session.snapshot()).toMatchObject({ posts: { [POST]: { comments: [], post: { commentCount: 0 } } }, notice: { message: '댓글을 지웠어요' } });
  });

  it('keeps the visible count when my comment under review is deleted', async () => {
    const { session } = await openThread({ [`DELETE /comments/${COMMENT}`]: [{ kind: 'response', status: 204, bytes: new Uint8Array(0) }] },
      [comment({ review: 'UNDER_REVIEW' })], { commentCount: 0 });
    await session.deleteComment(POST, COMMENT);
    expect(session.snapshot().posts[POST]).toMatchObject({ comments: [], post: { commentCount: 0 } });
  });

  it('reports a post or a comment with one closed reason and keeps the sheet on an unknown outcome', async () => {
    const done: CommunityWireResponse = { kind: 'response', status: 204, bytes: new Uint8Array(0) };
    const { session, requests } = await openThread({ 'POST /reports': [transport(true), done, done] }, [comment({ author: neighbor })], { author: neighbor });
    session.openReport({ kind: 'POST', postId: POST });
    await session.submitReport('SPAM');
    expect(session.snapshot().report).toMatchObject({ kind: 'POST' });
    await session.submitReport('SPAM');
    expect(session.snapshot()).toMatchObject({ report: null, notice: { message: '신고했어요. 운영자가 확인할게요', icon: 'flag' } });
    session.openReport({ kind: 'COMMENT', postId: POST, commentId: COMMENT });
    await session.submitReport('ABUSE');
    const reports = requests.filter(request => request.path === '/reports').map(bodyOf);
    expect(reports).toEqual([
      { targetKind: 'POST', postId: POST, reason: 'SPAM' }, { targetKind: 'POST', postId: POST, reason: 'SPAM' },
      { targetKind: 'COMMENT', commentId: COMMENT, reason: 'ABUSE' },
    ]);
  });

  it('blocks a post author, closes the story and lists then unblocks the neighbor', async () => {
    const { session, requests } = await openThread({
      'POST /blocks': [json(200, { schemaVersion: 'community-board.v1', blockId: BLOCK, displayName: neighbor.displayName })],
      'GET /blocks': [json(200, page([{ blockId: BLOCK, displayName: neighbor.displayName, avatar: null, createdAt: AT }]))],
      [`DELETE /blocks/${BLOCK}`]: [{ kind: 'response', status: 204, bytes: new Uint8Array(0) }],
    }, [], { author: neighbor });
    await session.block(POST, { postId: POST });
    expect(bodyOf(requests.find(request => request.path === '/blocks'))).toEqual({ postId: POST });
    expect(session.snapshot()).toMatchObject({ pages: [], notice: { message: '졸린 너구리 #3318님을 차단했어요', icon: 'slash' } });
    session.openBlocks();
    await flush();
    expect(session.snapshot()).toMatchObject({ pages: ['blocks'], blocks: { phase: 'ready', items: [{ blockId: BLOCK }] } });
    await session.unblock(BLOCK);
    expect(session.snapshot()).toMatchObject({ blocks: { items: [] }, notice: { message: '차단을 해제했어요' } });
  });

  it('reloads the thread after blocking a comment author and says when the block limit is reached', async () => {
    const { session, requests } = await openThread({
      'POST /blocks': [json(200, { schemaVersion: 'community-board.v1', blockId: BLOCK, displayName: neighbor.displayName }), json(409, { code: 'BLOCK_LIMIT', retryable: false })],
      'GET /posts/': [json(200, v1({ post: post() }))],
    }, [comment({ author: neighbor })]);
    const before = requests.length;
    await session.block(POST, { commentId: COMMENT });
    await flush();
    expect(bodyOf(requests[before])).toEqual({ commentId: COMMENT });
    expect(requests.slice(before + 1).some(request => request.path === `/posts/${POST}`)).toBe(true);
    await session.block(POST, { commentId: COMMENT });
    expect(session.snapshot().notice).toMatchObject({ message: '최대 500명까지 차단할 수 있어요' });
  });
});
