import { expect, it, vi } from 'vitest';
import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { PhotoRepairPanel } from './photo-repair-panel';
import type { CommunicationOwner, WebCommunicationPort, WebCommunicationResult } from '../auth';
import { PhotoRepairController } from './photo-repair-model';

const candidates = Array.from({ length: 52 }, (_, i) => ({
  publicPlaceId: '00000000-0000-5000-8000-' + String(i).padStart(12, '0'),
  name: '장소 ' + i,
  address: '합성 주소',
  selectionVersion: 'a'.repeat(64),
}));
const ok = (body: unknown, status = 200): WebCommunicationResult => ({
  kind: 'response', status, body, retryAfterSeconds: null,
});

it('selects across pages, sends only checked places, and retries an unknown second chunk with the same key', async () => {
  const owner = {} as CommunicationOwner;
  const dispatched: { key: string; body: string }[] = [];
  let serial = 0;
  const request = vi.fn<WebCommunicationPort['request']>(async (request) => {
    if (request.kind === 'operator-photo-repairs') {
      return request.cursor === null
        ? ok({ items: candidates.slice(0, 50), nextCursor: candidates[49]?.publicPlaceId })
        : ok({ items: candidates.slice(50), nextCursor: null });
    }
    if (request.kind !== 'operator-photo-repair-submit') throw new Error('Unexpected operation');
    dispatched.push({ key: request.key, body: request.body });
    if (dispatched.length === 2) return { kind: 'transport', reason: 'network', outcomeUnknown: true };
    const selections = JSON.parse(request.body).selections as typeof candidates;
    return ok({ items: selections.map(({ publicPlaceId }, index) => ({
      publicPlaceId, status: index === 0 ? 'SKIPPED' : 'ACCEPTED',
      reason: index === 0 ? 'GLOBAL_CAPACITY' : null, retryAt: null,
    })) });
  });
  const port: WebCommunicationPort = {
    currentOwner: () => owner, checkOwner: (value) => value === owner, prepare: async () => owner,
    registerCleanup: () => () => undefined, createKey: async () => 'test-key-' + ++serial, request,
  };
  const model = new PhotoRepairController(port, owner);
  model.setVisible(true);
  await vi.waitFor(() => expect(model.snapshot().items).toHaveLength(50));
  for (const candidate of candidates.slice(0, 50)) model.toggle(candidate.publicPlaceId);
  await model.more();
  model.toggle(candidates[50]!.publicPlaceId);
  expect(model.snapshot().selected).toHaveLength(51);
  expect(dispatched).toHaveLength(0);
  model.ask();
  await model.submit();
  expect(dispatched).toHaveLength(2);
  expect(model.snapshot().outcomes).toHaveLength(50);
  expect(model.snapshot().pending).toEqual([candidates[50]]);
  expect(model.snapshot().uncertainCount).toBe(1);

  await model.resume();
  expect(dispatched[2]).toEqual(dispatched[1]);
  expect(model.snapshot().outcomes).toHaveLength(51);
  expect(model.snapshot().outcomes.map((result) => result.publicPlaceId))
    .toEqual(candidates.slice(0, 51).map((candidate) => candidate.publicPlaceId));
  expect(model.snapshot().outcomes.filter((result) => result.reason === 'GLOBAL_CAPACITY')).toHaveLength(2);
  expect(model.snapshot().pending).toEqual([]);
});

it('clears the photo tab and private state if authorization disappears', async () => {
  const owner = {} as CommunicationOwner;
  const request = vi.fn<WebCommunicationPort['request']>()
    .mockResolvedValueOnce(ok({ items: [candidates[0]], nextCursor: null }))
    .mockResolvedValueOnce(ok({ schemaVersion: 1, code: 'OPERATOR_FORBIDDEN', field: null }, 403));
  const model = new PhotoRepairController({
    currentOwner: () => owner, checkOwner: () => true, prepare: async () => owner,
    registerCleanup: () => () => undefined, createKey: async () => 'key', request,
  }, owner);
  model.setVisible(true);
  await vi.waitFor(() => expect(model.snapshot().allowed).toBe(true));
  model.toggle(candidates[0]!.publicPlaceId);
  await model.refresh();
  expect(model.snapshot()).toMatchObject({ allowed: false, items: [], selected: [], pending: [], outcomes: [] });
});

it('moves past a page where current rights hide all scanned places', async () => {
  const owner = {} as CommunicationOwner;
  const cursor = candidates[49]!.publicPlaceId;
  const request = vi.fn<WebCommunicationPort['request']>()
    .mockResolvedValueOnce(ok({ items: [], nextCursor: cursor }))
    .mockResolvedValueOnce(ok({ items: candidates.slice(50), nextCursor: null }));
  const model = new PhotoRepairController({
    currentOwner: () => owner, checkOwner: () => true, prepare: async () => owner,
    registerCleanup: () => () => undefined, createKey: async () => 'key', request,
  }, owner);
  model.setVisible(true);
  await vi.waitFor(() => expect(model.snapshot().nextCursor).toBe(cursor));
  await model.more();
  expect(request.mock.calls[1]?.[0]).toEqual({ kind: 'operator-photo-repairs', cursor });
  expect(model.snapshot().items).toEqual(candidates.slice(50));
});

it('keeps a place selectable by public ID when its labels cannot be displayed', async () => {
  const owner = {} as CommunicationOwner;
  const place = { ...candidates[0]!, name: null, address: null };
  const model = new PhotoRepairController({
    currentOwner: () => owner, checkOwner: () => true, prepare: async () => owner,
    registerCleanup: () => () => undefined, createKey: async () => 'key',
    request: async () => ok({ items: [place], nextCursor: null }),
  }, owner);
  model.setVisible(true);
  await vi.waitFor(() => expect(model.snapshot().items).toEqual([place]));
  model.toggle(place.publicPlaceId);
  expect(model.snapshot().selected).toEqual([place]);
  expect(renderToStaticMarkup(createElement(PhotoRepairPanel, { model, state: model.snapshot() })))
    .toContain('장소 ' + place.publicPlaceId);
});
