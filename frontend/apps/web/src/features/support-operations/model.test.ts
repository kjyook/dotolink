import { describe, expect, it, vi } from 'vitest';
import {
  createSupportIdempotencyKey,
  encodeCommunicationCursor,
  type OperatorCapability,
} from '@pinpop/shared/support';
import type {
  CommunicationOwner,
  PrivateCommunicationRequest,
  WebCommunicationPort,
  WebCommunicationResult,
} from '../auth';
import { WebOperatorController } from './model';

const NOW = Date.UTC(2026, 9, 22, 12);
const ID = '11111111-1111-4111-8111-111111111111';
const receivedAt = new Date(NOW).toISOString(),
  expiresAt = new Date(NOW + 90 * 86_400_000).toISOString();
const summary = {
  ticketId: ID,
  ticketNumber: 'SUP-AAAAAAAAAAAA',
  receivedAt,
  expiresAt,
  category: 'BUG',
  title: '합성 문의',
  replyState: 'WAITING_FOR_REPLY',
};
const initialDetail = () => ({
  schemaVersion: 1,
  ...summary,
  body: '합성 원문',
  diagnostics: null,
  reply: null,
  review: { state: 'UNREVIEWED', reviewedAt: null, reviewedBy: null },
  delivery: {
    state: 'FAILED',
    attempts: 6,
    manualAttempts: 0,
    lastFailure: 'RETRY_EXHAUSTED',
    nextAttemptAt: null,
    sentAt: null,
  },
  replyActorId: null,
});
const ok = (body: unknown, status = 200): WebCommunicationResult => ({
  kind: 'response',
  status,
  body,
  retryAfterSeconds: null,
});
const failure = (code: string, status: number): WebCommunicationResult => ({
  kind: 'response',
  status,
  body: { schemaVersion: 1, code, field: null },
  retryAfterSeconds: null,
});
function notice(index = 1, revision = 1, title = '공지 ' + index) {
  return {
    id: '00000000-0000-4000-8000-' + String(index).padStart(12, '0'),
    category: 'GENERAL',
    title,
    body: '합성 공지 본문',
    pinned: false,
    status: 'DRAFT',
    revision,
    publishedAt: null,
    createdAt: new Date(NOW - index * 1000).toISOString(),
    updatedAt: new Date(NOW - index * 1000).toISOString(),
  };
}
function fixture(
  capabilities: OperatorCapability[] = ['announcement.manage', 'support.manage', 'support.read'],
) {
  const owner = {} as CommunicationOwner;
  const environment = { owner: owner as CommunicationOwner | null, capabilities, serial: 0 };
  let detail: Record<string, unknown> = initialDetail();
  const notices: Record<string, unknown>[] = [notice()];
  const request = vi.fn(
    async (request: PrivateCommunicationRequest): Promise<WebCommunicationResult> => {
      switch (request.kind) {
        case 'capabilities':
          return ok({ schemaVersion: 1, capabilities: environment.capabilities });
        case 'operator-tickets':
          return ok({
            schemaVersion: 1,
            items: [{ ...summary, reviewState: 'UNREVIEWED', deliveryState: 'FAILED' }],
            nextCursor: null,
          });
        case 'operator-ticket':
          return ok(detail);
        case 'operator-announcements':
          return ok({ schemaVersion: 1, items: notices, nextCursor: null });
        case 'reply':
          detail = {
            ...detail,
            replyState: 'REPLIED',
            reply: {
              body: JSON.parse(request.body).body,
              publishedAt: new Date(NOW + 1000).toISOString(),
              authorLabel: '운영팀',
            },
            replyActorId: ID,
          };
          return ok({ schemaVersion: 1, ...(detail.reply as object) }, 201);
        case 'acknowledge':
          return ok({
            schemaVersion: 1,
            ticketId: ID,
            reviewedAt: new Date(NOW + 1000).toISOString(),
          });
        case 'retry-notification':
          return ok(
            {
              schemaVersion: 1,
              ticketId: ID,
              eventId: ID,
              attemptNumber: 1,
              requestedAt: new Date(NOW).toISOString(),
            },
            202,
          );
        case 'update-announcement': {
          const body = JSON.parse(request.body);
          notices[0] = { ...notices[0], ...body, revision: body.expectedRevision + 1 };
          delete notices[0]!.schemaVersion;
          delete notices[0]!.expectedRevision;
          return ok({ schemaVersion: 1, id: request.id, revision: body.expectedRevision + 1 });
        }
        default:
          throw new Error('Unexpected operator test request');
      }
    },
  );
  const port: WebCommunicationPort = {
    currentOwner: () => environment.owner,
    checkOwner: (value) => value === environment.owner,
    prepare: async () => environment.owner,
    registerCleanup: () => () => undefined,
    createKey: async () =>
      createSupportIdempotencyKey(
        NOW,
        '00000000-0000-4000-8000-' + String(++environment.serial).padStart(12, '0'),
      ),
    request,
  };
  const model = new WebOperatorController(port, owner, () => NOW);
  model.setVisible(true);
  return { owner, model, environment, port, request, notices };
}
async function flush() {
  for (let i = 0; i < 80; i++) await Promise.resolve();
}
const writes = (calls: readonly (readonly [PrivateCommunicationRequest, ...unknown[]])[]) =>
  calls
    .map(([request]) => request)
    .filter((request) =>
      [
        'reply',
        'acknowledge',
        'retry-notification',
        'create-announcement',
        'update-announcement',
      ].includes(request.kind),
    );

describe('capability-driven operator workflow', () => {
  it('reads capabilities first and gives support.read no mutation or editor authority', async () => {
    const f = fixture(['support.read']);
    await flush();
    expect(f.request.mock.calls[0]![0].kind).toBe('capabilities');
    f.model.openTicket(ID);
    await flush();
    expect(f.model.snapshot().ticket?.body).toBe('합성 원문');
    f.model.editReply('권한 없는 입력');
    f.model.ask('reply');
    f.model.ask('acknowledge');
    expect(f.model.snapshot().replyDraft).toBe('');
    expect(f.model.snapshot().confirm).toBeNull();
    expect(writes(f.request.mock.calls)).toEqual([]);
  });
  it('does not turn a read or posted reply into an acknowledgement', async () => {
    const f = fixture();
    await flush();
    f.model.openTicket(ID);
    await flush();
    expect(f.model.snapshot().ticket?.review.state).toBe('UNREVIEWED');
    f.model.editReply('운영팀의 단일 답변');
    f.model.ask('reply');
    expect(writes(f.request.mock.calls)).toHaveLength(0);
    await f.model.confirmMutation();
    await flush();
    expect(writes(f.request.mock.calls).map((request) => request.kind)).toEqual(['reply']);
    expect(f.model.snapshot().ticket?.reply?.body).toBe('운영팀의 단일 답변');
    expect(f.model.snapshot().ticket?.review.state).toBe('UNREVIEWED');
    f.model.ask('reply');
    expect(f.model.snapshot().confirm).toBeNull();
  });
  it('retains a concurrent-reply conflict draft and does not auto-repost', async () => {
    const f = fixture();
    await flush();
    f.model.openTicket(ID);
    await flush();
    const original = f.request.getMockImplementation()!;
    f.request.mockImplementation(async (request) =>
      request.kind === 'reply' ? failure('REPLY_ALREADY_EXISTS', 409) : original(request),
    );
    f.model.editReply('나의 미게시 초안');
    f.model.ask('reply');
    await f.model.confirmMutation();
    expect(f.model.snapshot().replyDraft).toBe('나의 미게시 초안');
    expect(f.model.snapshot().uncertain).toBe(false);
    expect(f.model.locked()).toBe(false);
    expect(writes(f.request.mock.calls)).toHaveLength(1);
  });
  it('preserves one unknown mutation across hide/close and only explicitly retries the same body/key', async () => {
    const f = fixture();
    await flush();
    f.model.openTicket(ID);
    await flush();
    const original = f.request.getMockImplementation()!;
    let attempts = 0;
    f.request.mockImplementation(async (request) =>
      request.kind === 'reply' && ++attempts === 1
        ? { kind: 'transport', reason: 'network', outcomeUnknown: true }
        : original(request),
    );
    f.model.editReply('미확정 답변');
    f.model.ask('reply');
    await f.model.confirmMutation();
    expect(f.model.snapshot().uncertain).toBe(true);
    f.model.closeEditor();
    f.model.setVisible(false);
    f.model.setVisible(true);
    await flush();
    expect(writes(f.request.mock.calls)).toHaveLength(1);
    await f.model.retryMutation();
    await flush();
    const actual = writes(f.request.mock.calls);
    expect(actual).toHaveLength(2);
    expect(actual[1]).toEqual(actual[0]);
    expect(f.model.snapshot().uncertain).toBe(false);
  });
  it('clears ops data on feature403 without ending the shared authenticated owner', async () => {
    const f = fixture();
    await flush();
    f.model.openTicket(ID);
    await flush();
    const original = f.request.getMockImplementation()!;
    f.request.mockImplementation(async (request) =>
      request.kind === 'reply' ? failure('OPERATOR_FORBIDDEN', 403) : original(request),
    );
    f.model.editReply('권한 회수 전 초안');
    f.model.ask('reply');
    await f.model.confirmMutation();
    expect(f.environment.owner).toBe(f.owner);
    expect(f.model.snapshot()).toMatchObject({
      capabilities: [],
      ticket: null,
      tickets: [],
      replyDraft: '',
      uncertain: false,
      pendingLabel: null,
    });
  });
  it('rechecks capabilities immediately before mutation and sends nothing after revoke', async () => {
    const f = fixture();
    await flush();
    f.model.openTicket(ID);
    await flush();
    f.model.editReply('답변');
    f.model.ask('reply');
    f.environment.capabilities = [];
    await f.model.confirmMutation();
    expect(writes(f.request.mock.calls)).toHaveLength(0);
    expect(f.model.snapshot().ticket).toBeNull();
  });
  it('keeps revision-conflict input until explicit fresh reload, then uses the new expectedRevision', async () => {
    const f = fixture(['announcement.manage']);
    await flush();
    f.model.openAnnouncement(String(f.notices[0]!.id));
    f.model.editNotice({ title: '내 수정안' });
    const original = f.request.getMockImplementation()!;
    let conflict = true;
    f.request.mockImplementation(async (request) =>
      request.kind === 'update-announcement' && conflict
        ? failure('REVISION_CONFLICT', 409)
        : original(request),
    );
    f.model.ask('update-announcement');
    await f.model.confirmMutation();
    expect(f.model.snapshot()).toMatchObject({ conflict: true, draft: { title: '내 수정안' } });
    f.model.ask('update-announcement');
    expect(f.model.snapshot().confirm).toBeNull();
    f.notices[0] = notice(1, 2, '다른 운영자의 최신본');
    f.model.reloadAnnouncement();
    expect(f.model.snapshot().discard).toBe(true);
    expect(f.model.snapshot().draft.title).toBe('내 수정안');
    f.model.confirmDiscard();
    await flush();
    expect(f.model.snapshot()).toMatchObject({
      conflict: false,
      draft: { title: '다른 운영자의 최신본' },
      announcement: { revision: 2 },
    });
    conflict = false;
    f.model.editNotice({ body: '최신본 기준 변경' });
    f.model.ask('update-announcement');
    await f.model.confirmMutation();
    const mutation = writes(f.request.mock.calls).at(-1)!;
    expect('body' in mutation && JSON.parse(mutation.body).expectedRevision).toBe(2);
  });
  it('preserves paginated list/cursor and an absent page2 editor draft without inferring deletion', async () => {
    const f = fixture(['announcement.manage']);
    const first = Array.from({ length: 20 }, (_, index) => notice(index + 1));
    const second = [notice(21), notice(22)];
    const cursor = (item: ReturnType<typeof notice>) =>
      encodeCommunicationCursor({
        v: 1,
        kind: 'operator-announcements',
        filters: { status: null },
        anchor: { updatedAt: item.updatedAt, id: item.id },
      });
    const c1 = cursor(first.at(-1)!),
      c2 = cursor(second.at(-1)!);
    let missing = false;
    const original = f.request.getMockImplementation()!;
    f.request.mockImplementation(async (request) => {
      if (request.kind !== 'operator-announcements') return original(request);
      const page2 = request.query.some(([key, value]) => key === 'cursor' && value === c1);
      return ok({
        schemaVersion: 1,
        items: page2 ? (missing ? [] : second) : first,
        nextCursor: page2 ? (missing ? null : c2) : c1,
      });
    });
    await flush();
    await f.model.refresh();
    f.model.next();
    await flush();
    expect(f.model.snapshot().notices).toHaveLength(22);
    expect(f.model.snapshot().cursor).toBe(c2);
    f.model.openAnnouncement(second[0]!.id);
    f.model.editNotice({ title: '보존할 page2 초안' });
    missing = true;
    f.model.reloadAnnouncement();
    f.model.confirmDiscard();
    await flush();
    expect(f.model.snapshot()).toMatchObject({
      editor: 'announcement',
      conflict: true,
      draft: { title: '보존할 page2 초안' },
      cursor: c2,
    });
    expect(f.model.snapshot().notices).toHaveLength(22);
    f.model.closeEditor();
    f.model.confirmDiscard();
    await flush();
    expect(f.model.snapshot().notices).toHaveLength(20);
    expect(f.model.snapshot().cursor).toBe(c1);
    missing = false;
    f.model.next();
    await flush();
    expect(f.model.snapshot().notices).toHaveLength(22);
  });
  it('rejects a late old-owner write result and disposes all private model state', async () => {
    const f = fixture();
    await flush();
    f.model.openTicket(ID);
    await flush();
    let release!: (response: WebCommunicationResult) => void;
    const waiting = new Promise<WebCommunicationResult>((resolve) => {
      release = resolve;
    });
    const original = f.request.getMockImplementation()!;
    f.request.mockImplementation((request) =>
      request.kind === 'reply' ? waiting : original(request),
    );
    f.model.editReply('old owner body');
    f.model.ask('reply');
    const pending = f.model.confirmMutation();
    await flush();
    f.environment.owner = {} as CommunicationOwner;
    f.model.dispose();
    release(
      ok(
        {
          schemaVersion: 1,
          body: 'old owner body',
          publishedAt: new Date(NOW + 1000).toISOString(),
          authorLabel: '운영팀',
        },
        201,
      ),
    );
    await pending;
    expect(f.model.snapshot()).toMatchObject({
      ticket: null,
      replyDraft: '',
      capabilities: [],
      notices: [],
      draft: { title: '', body: '' },
    });
  });
});
