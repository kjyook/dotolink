import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { PlaceImagesProjection, PlaceImagesReadResult } from '@pinpop/shared/place-images';
const foreground = vi.hoisted(() => ({ active: true, listener: (() => undefined) as () => void }));
vi.mock('react', async (original) => {
  const actual = await original<typeof import('react')>();
  const { hooks } = await import('./place-images-lifecycle-test-support');
  return {
    ...actual,
    useState: hooks.useState.bind(hooks),
    useRef: hooks.useRef.bind(hooks),
    useMemo: hooks.useMemo.bind(hooks),
    useEffect: hooks.useEffect.bind(hooks),
    useLayoutEffect: hooks.useEffect.bind(hooks),
  };
});
vi.mock('./auth-provider', () => ({ useOptionalAuthForPlaceImages: () => null }));
import { SavedPlaceImagesQuery, type PlaceImagesClientPort } from './saved-place-images-query';
import { hooks } from './place-images-lifecycle-test-support';
import { imageTestId, imageTestValue, imageTestOrigin } from './place-images-test-fixtures';
const ids = Array.from({ length: 60 }, (_, i) => imageTestId(i + 1));
let owner: number | null, shown: PlaceImagesProjection;
const success = (selected: readonly string[], pending = false): PlaceImagesReadResult => ({
  kind: 'success',
  response: imageTestValue([...selected], pending ? 'PENDING' : 'READY'),
});
async function drain() {
  for (let i = 0; i < 30; i++) await Promise.resolve();
}
function subject(request: NonNullable<PlaceImagesClientPort['request']>) {
  let selected = ids.slice(0, 20),
    generation = 0,
    active = true;
  const render = () =>
    hooks.render(() =>
      SavedPlaceImagesQuery({
        cardIds: selected,
        generation,
        active,
        ownerEpoch: owner ?? 0,
        port: { ownerEpoch: owner, ready: owner !== null, currentOwner: () => owner, request },
        children: (value) => {
          shown = value;
          return null;
        },
      }),
    );
  return {
    render,
    append: () => {
      selected = ids;
      render();
    },
    route: () => {
      generation++;
      render();
    },
    active: (value: boolean) => {
      active = value;
      render();
    },
  };
}
beforeEach(() => {
  hooks.reset();
  owner = 7;
  shown = {};
  foreground.active = true;
  foreground.listener = () => undefined;
  vi.useFakeTimers();
  vi.setSystemTime(0);
  vi.stubEnv('NEXT_PUBLIC_PINPOP_PLACE_IMAGES_ENABLED', '1');
  vi.stubEnv('NEXT_PUBLIC_PINPOP_PLACE_IMAGES_PUBLIC_ORIGIN', imageTestOrigin);
  vi.stubGlobal('document', {
    get visibilityState() {
      return foreground.active ? 'visible' : 'hidden';
    },
    addEventListener: (_name: string, listener: () => void) => {
      foreground.listener = listener;
    },
    removeEventListener: () => {
      foreground.listener = () => undefined;
    },
  });
});
afterEach(() => {
  hooks.reset();
  vi.useRealTimers();
  vi.unstubAllEnvs();
  vi.unstubAllGlobals();
});
describe('web app-owned photo query lifecycle', () => {
  it('queries one batch per page and only new IDs on append, never on presentation rerenders', async () => {
    const request = vi.fn(async (cards: readonly string[]) => success(cards));
    const f = subject(request);
    f.render();
    await drain();
    f.render();
    expect(Object.keys(shown)).toHaveLength(20);
    f.append();
    await drain();
    f.render();
    f.render();
    expect(request.mock.calls.map((call) => call[0])).toEqual([ids.slice(0, 20), ids.slice(20)]);
    expect(Object.keys(shown)).toHaveLength(60);
  });
  it('refreshes only pending cards within six dispatches / twelve seconds', async () => {
    const request = vi.fn(async (cards: readonly string[]) => success(cards, true));
    const f = subject(request);
    f.render();
    await drain();
    await vi.advanceTimersByTimeAsync(12000);
    f.render();
    expect(request).toHaveBeenCalledTimes(6);
    expect(Object.keys(shown)).toHaveLength(20);
    await vi.advanceTimersByTimeAsync(40000);
    expect(request).toHaveBeenCalledTimes(6);
  });
  it('rejects late owner/route results synchronously and after completion', async () => {
    const pending: Array<(result: PlaceImagesReadResult) => void> = [];
    const request = vi.fn(
      (_cards: readonly string[], _signal: AbortSignal) =>
        new Promise<PlaceImagesReadResult>((resolve) => {
          void _cards;
          void _signal;
          pending.push(resolve);
        }),
    );
    const f = subject(request);
    f.render();
    await drain();
    owner = 8;
    f.render();
    await drain();
    expect(request.mock.calls[0]![1].aborted).toBe(true);
    expect(shown).toEqual({});
    pending[0]!(success(ids.slice(0, 20)));
    await drain();
    f.render();
    expect(shown).toEqual({});
    f.route();
    await drain();
    pending[1]!(success(ids.slice(0, 20)));
    await drain();
    f.render();
    expect(shown).toEqual({});
    pending[2]!(success(ids.slice(0, 20)));
    await drain();
    f.render();
    expect(Object.keys(shown)).toHaveLength(20);
    owner = null;
    f.render();
    expect(shown).toEqual({});
  });
  it('aborts background requests and cannot reset a spent budget by resuming', async () => {
    const request = vi.fn(
      (_cards: readonly string[], _signal: AbortSignal) =>
        new Promise<PlaceImagesReadResult>(() => {
          void _cards;
          void _signal;
        }),
    );
    const f = subject(request);
    f.render();
    await drain();
    foreground.active = false;
    foreground.listener();
    f.render();
    expect(request.mock.calls[0]![1].aborted).toBe(true);
    expect(shown).toEqual({});
    await vi.advanceTimersByTimeAsync(12000);
    foreground.active = true;
    foreground.listener();
    f.render();
    await drain();
    expect(request).toHaveBeenCalledOnce();
    f.active(false);
    expect(shown).toEqual({});
  });
  it('keeps unavailable and a non-cooperative timeout local, without retries', async () => {
    const request = vi.fn(async () => ({ kind: 'unavailable' }) as const);
    const f = subject(request);
    f.render();
    await drain();
    f.render();
    expect(shown).toEqual({});
    await vi.advanceTimersByTimeAsync(40000);
    expect(request).toHaveBeenCalledOnce();
    hooks.reset();
    const hanging = vi.fn(() => new Promise<PlaceImagesReadResult>(() => undefined));
    const h = subject(hanging);
    h.render();
    await drain();
    await vi.advanceTimersByTimeAsync(8000);
    h.render();
    expect(shown).toEqual({});
    expect(hanging).toHaveBeenCalledOnce();
  });
  it('default-off and invalid origin never issue a request', async () => {
    const request = vi.fn(async (cards: readonly string[]) => success(cards));
    vi.stubEnv('NEXT_PUBLIC_PINPOP_PLACE_IMAGES_ENABLED', '0');
    const f = subject(request);
    f.render();
    await drain();
    expect(request).not.toHaveBeenCalled();
    vi.stubEnv('NEXT_PUBLIC_PINPOP_PLACE_IMAGES_ENABLED', '1');
    vi.stubEnv('NEXT_PUBLIC_PINPOP_PLACE_IMAGES_PUBLIC_ORIGIN', 'http://bad.test');
    f.render();
    await drain();
    expect(request).not.toHaveBeenCalled();
    expect(shown).toEqual({});
  });
});
