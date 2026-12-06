import { describe, expect, it, vi } from 'vitest';
import {
  NativeMapEntryLocationFocus,
  getNativeMapEntryLocationFocus,
} from './native-map-entry-location-focus';

function setup() {
  const runtime = new NativeMapEntryLocationFocus();
  const context = {
    epoch: 1,
    principalEpoch: 7,
    admission: 'enabled' as const,
    active: true,
    isCurrent: () => true,
  };
  const renderer = {};
  const stops: ReturnType<typeof vi.fn>[] = [];
  const calls: { id: number; active: () => boolean; complete: (moved: boolean) => void }[] = [];
  const start = vi.fn((id: number, active: () => boolean, complete: (moved: boolean) => void) => {
    calls.push({ id, active, complete });
    const stop = vi.fn();
    stops.push(stop);
    return stop;
  });
  return { runtime, context, renderer, start, calls, stops };
}

describe('entry camera ownership independently of renderer lifetime', () => {
  it('ignores an old entry completion after a genuine new entry starts', () => {
    const s = setup();
    s.runtime.setContext(s.context);
    s.runtime.attachRenderer(s.renderer, s.start);
    s.runtime.rendererReady(s.renderer);
    s.runtime.setContext({ ...s.context, epoch: 2 });
    expect(s.start).toHaveBeenCalledTimes(2);
    s.calls[0]!.complete(false);
    s.runtime.cancel(1);
    expect(s.calls[1]!.active()).toBe(true);
    expect(s.stops[1]).not.toHaveBeenCalled();
  });
  it('waits for preference and the current renderer, then issues exactly once', () => {
    const s = setup();
    s.runtime.setContext({ ...s.context, admission: 'pending' });
    s.runtime.attachRenderer(s.renderer, s.start);
    s.runtime.rendererReady(s.renderer);
    expect(s.start).not.toHaveBeenCalled();
    s.runtime.setContext(s.context);
    expect(s.start).toHaveBeenCalledTimes(1);
    expect(s.calls[0]!.active()).toBe(true);
    s.calls[0]!.complete(true);
    s.runtime.rendererReady(s.renderer);
    s.runtime.setContext(s.context);
    expect(s.start).toHaveBeenCalledTimes(1);
    expect(s.calls[0]!.active()).toBe(false);
    expect(s.stops[0]).toHaveBeenCalledTimes(1);
  });

  it('waits across a pre-intent replacement but never replays an issued intent', () => {
    const s = setup();
    s.runtime.setContext(s.context);
    const detach = s.runtime.attachRenderer(s.renderer, s.start);
    detach();
    const replacement = {};
    const detachReplacement = s.runtime.attachRenderer(replacement, s.start);
    s.runtime.rendererReady(s.renderer);
    expect(s.start).not.toHaveBeenCalled();
    s.runtime.rendererReady(replacement);
    expect(s.start).toHaveBeenCalledTimes(1);
    detachReplacement();
    s.runtime.attachRenderer({}, s.start);
    s.runtime.rendererReady(s.renderer);
    expect(s.calls[0]!.active()).toBe(false);
    expect(s.stops[0]).toHaveBeenCalledTimes(1);
    expect(s.start).toHaveBeenCalledTimes(1);
  });

  it.each(['blocked', 'covered', 'principal', 'gesture', 'stale-port'] as const)(
    'retires a pending attempt on %s without reopening it in the same entry',
    (reason) => {
      const s = setup();
      s.runtime.setContext(s.context);
      s.runtime.attachRenderer(s.renderer, s.start);
      s.runtime.rendererReady(s.renderer);
      if (reason === 'gesture') s.runtime.cancel();
      else
        s.runtime.setContext({
          ...s.context,
          admission: reason === 'blocked' ? 'blocked' : 'enabled',
          active: reason !== 'covered',
          principalEpoch: reason === 'principal' ? 8 : 7,
          isCurrent: () => reason !== 'stale-port',
        });
      expect(s.calls[0]!.active()).toBe(false);
      s.runtime.setContext(s.context);
      s.runtime.rendererReady(s.renderer);
      expect(s.start).toHaveBeenCalledTimes(1);
      expect(s.calls[0]!.active()).toBe(false);
      expect(s.stops[0]).toHaveBeenCalledTimes(1);
    },
  );

  it('does not start after blocked preference is later enabled or an overlay returns', () => {
    const s = setup();
    s.runtime.attachRenderer(s.renderer, s.start);
    s.runtime.setContext({ ...s.context, admission: 'blocked' });
    s.runtime.rendererReady(s.renderer);
    s.runtime.setContext(s.context);
    expect(s.start).not.toHaveBeenCalled();
    s.runtime.setContext({ ...s.context, epoch: 2, active: false });
    s.runtime.setContext({ ...s.context, epoch: 2 });
    expect(s.start).not.toHaveBeenCalled();
    s.runtime.setContext({ ...s.context, epoch: 3 });
    expect(s.start).toHaveBeenCalledTimes(1);
  });

  it('keeps an explicit destination chosen before the parent commits the new entry', () => {
    const s = setup();
    s.runtime.attachRenderer(s.renderer, s.start);
    s.runtime.cancel(1);
    s.runtime.setContext(s.context);
    s.runtime.rendererReady(s.renderer);
    expect(s.start).not.toHaveBeenCalled();
    s.runtime.cancel(2);
    s.runtime.setContext({ ...s.context, epoch: 2 });
    expect(s.start).not.toHaveBeenCalled();
  });

  it('binds the initially restored principal before starting, but cancels later changes', () => {
    const s = setup();
    s.runtime.setContext({ ...s.context, principalEpoch: undefined, isCurrent: () => false });
    s.runtime.attachRenderer(s.renderer, s.start);
    s.runtime.rendererReady(s.renderer);
    expect(s.start).not.toHaveBeenCalled();
    s.runtime.setContext(s.context);
    expect(s.start).toHaveBeenCalledTimes(1);
    s.runtime.setContext({ ...s.context, principalEpoch: 8 });
    expect(s.calls[0]!.active()).toBe(false);
  });

  it('does not leak a disposer when a cached fix finishes synchronously', () => {
    const s = setup(),
      stop = vi.fn();
    s.runtime.setContext(s.context);
    s.runtime.attachRenderer(s.renderer, (_id, _active, finish) => {
      finish(true);
      return stop;
    });
    s.runtime.rendererReady(s.renderer);
    expect(stop).toHaveBeenCalledTimes(1);
    s.runtime.cancel();
    expect(stop).toHaveBeenCalledTimes(1);
  });

  it('keeps the same-entry fence across screen reconstruction and synchronous root invalidation', () => {
    let invalidate: (() => void) | undefined;
    const owner = {
      subscribeInvalidation: (callback: () => void) => {
        invalidate = callback;
        return () => undefined;
      },
    };
    const runtime = getNativeMapEntryLocationFocus(owner),
      s = setup();
    runtime.setContext(s.context);
    runtime.attachRenderer(s.renderer, s.start);
    invalidate!();
    runtime.rendererReady(s.renderer);
    expect(s.start).not.toHaveBeenCalled();
    expect(getNativeMapEntryLocationFocus(owner)).toBe(runtime);
    runtime.setContext({ ...s.context, epoch: 2 });
    expect(s.start).toHaveBeenCalledTimes(1);
    invalidate!();
    expect(s.calls[0]!.active()).toBe(false);
  });
});
