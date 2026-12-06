import { describe, expect, it, vi } from 'vitest';
import { AnnouncementController } from './model';
import type { PublicCommunicationRequest, WebCommunicationResult } from '../auth';
const ID = '11111111-1111-4111-8111-111111111111';
const summary = {
  id: ID,
  category: 'GENERAL',
  title: '새 소식',
  pinned: false,
  publishedAt: '2026-10-22T12:00:00.000Z',
  updatedAt: '2026-10-22T12:00:00.000Z',
};
const ok = (body: unknown): WebCommunicationResult => ({
  kind: 'response',
  status: 200,
  body,
  retryAfterSeconds: null,
});
async function flush() {
  for (let i = 0; i < 30; i++) await Promise.resolve();
}
describe('public announcement reads', () => {
  it('drops a stale detail after Back, preserving the public list and plain-text detail', async () => {
    let finish!: (value: WebCommunicationResult) => void;
    const request = vi.fn(
      async (value: PublicCommunicationRequest): Promise<WebCommunicationResult> =>
        value.kind === 'announcements'
          ? ok({ schemaVersion: 1, items: [summary], nextCursor: null })
          : new Promise((done) => {
              finish = done;
            }),
    );
    const model = new AnnouncementController(request);
    model.setVisible(true);
    await flush();
    expect(model.snapshot().items).toHaveLength(1);
    model.select(ID);
    model.list();
    await flush();
    finish(ok({ schemaVersion: 1, ...summary, body: '<script>합성 텍스트</script>' }));
    await flush();
    expect(model.snapshot()).toMatchObject({ selected: null, detail: null, error: null });
    expect(model.snapshot().items).toHaveLength(1);
  });
  it('rejects malformed success instead of displaying an empty state and refreshes explicitly', async () => {
    const request = vi.fn(async (): Promise<WebCommunicationResult> =>
      ok({ schemaVersion: 1, items: [], nextCursor: null, debug: 'invalid' }),
    );
    const model = new AnnouncementController(request);
    model.setVisible(true);
    await flush();
    expect(model.snapshot().error).not.toBeNull();
    request.mockResolvedValueOnce(ok({ schemaVersion: 1, items: [], nextCursor: null }));
    await model.refresh();
    expect(model.snapshot()).toMatchObject({ error: null, loading: false, items: [] });
  });
  it('aborts a hidden read and ignores its late result before refreshing on foreground', async () => {
    let finish!: (value: WebCommunicationResult) => void;
    const request = vi.fn(
      async (): Promise<WebCommunicationResult> =>
        new Promise((done) => {
          finish = done;
        }),
    );
    const model = new AnnouncementController(request);
    model.setVisible(true);
    model.setVisible(false);
    finish(ok({ schemaVersion: 1, items: [summary], nextCursor: null }));
    await flush();
    expect(model.snapshot().items).toEqual([]);
    request.mockResolvedValueOnce(ok({ schemaVersion: 1, items: [summary], nextCursor: null }));
    model.setVisible(true);
    await flush();
    expect(model.snapshot().items).toHaveLength(1);
  });
});
