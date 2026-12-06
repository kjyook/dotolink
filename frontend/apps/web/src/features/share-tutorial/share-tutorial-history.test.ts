import { describe, expect, it, vi } from 'vitest';

import {
  SHARE_TUTORIAL_HISTORY_MARKER,
  ShareTutorialHistoryAuthority,
  type ShareTutorialHistoryEnvironment,
} from './share-tutorial-history';

class FakeHistoryEnvironment implements ShareTutorialHistoryEnvironment {
  readonly entries: Array<{ state: Record<string, unknown>; url: string }> = [
    { state: { origin: true }, url: 'https://pinpop.example/' },
  ];
  readonly listeners = new Map<() => void, boolean>();
  readonly deferred: Array<() => void> = [];
  overflow = 'scroll';

  currentState = () => this.entries.at(-1)?.state ?? null;
  currentUrl = () => this.entries.at(-1)?.url ?? 'https://pinpop.example/';
  pushState = (state: Record<string, unknown>, url: string) => {
    this.entries.push({ state, url });
  };
  back = () => {
    if (this.entries.length > 1) this.entries.pop();
    for (const [listener, once] of [...this.listeners]) {
      listener();
      if (once) this.listeners.delete(listener);
    }
  };
  addPopStateListener = (listener: () => void, once: boolean) => {
    this.listeners.set(listener, once);
  };
  removePopStateListener = (listener: () => void) => {
    this.listeners.delete(listener);
  };
  bodyOverflow = () => this.overflow;
  setBodyOverflow = (value: string) => {
    this.overflow = value;
  };
  defer = (work: () => void) => {
    this.deferred.push(work);
  };

  flushDeferred(): void {
    for (const work of this.deferred.splice(0)) work();
  }

  markerCount(): number {
    return this.entries.filter((entry) => entry.state[SHARE_TUTORIAL_HISTORY_MARKER] !== undefined)
      .length;
  }
}

describe('Web share tutorial history authority', () => {
  it.each(['POST_LOGIN', 'MANUAL_MY_PAGE', 'MANUAL_ARCHIVE'] as const)(
    'keeps one owned entry through StrictMode replay and exits %s exactly once',
    (origin) => {
      const environment = new FakeHistoryEnvironment();
      const authority = new ShareTutorialHistoryAuthority(environment);
      const exits: string[] = [];
      const onExit = () => exits.push(origin);

      const firstCleanup = authority.activate(onExit);
      expect(environment.entries).toHaveLength(2);
      expect(environment.markerCount()).toBe(1);
      firstCleanup();
      const replayCleanup = authority.activate(onExit);
      environment.flushDeferred();

      expect(environment.entries).toHaveLength(2);
      expect(environment.markerCount()).toBe(1);
      expect(environment.listeners.size).toBe(1);
      expect(environment.overflow).toBe('hidden');

      authority.requestExit(onExit);
      replayCleanup();
      environment.flushDeferred();

      expect(exits).toEqual([origin]);
      expect(environment.entries).toHaveLength(1);
      expect(environment.markerCount()).toBe(0);
      expect(environment.listeners.size).toBe(0);
      expect(environment.overflow).toBe('scroll');
    },
  );

  it('pops its owned entry without firing onExit when the screen unmounts externally', () => {
    const environment = new FakeHistoryEnvironment();
    const authority = new ShareTutorialHistoryAuthority(environment);
    const onExit = vi.fn();

    const cleanup = authority.activate(onExit);
    cleanup();
    environment.flushDeferred();

    expect(onExit).not.toHaveBeenCalled();
    expect(environment.entries).toHaveLength(1);
    expect(environment.markerCount()).toBe(0);
    expect(environment.listeners.size).toBe(0);
    expect(environment.overflow).toBe('scroll');
  });

  it('handles browser Back once and does not pop the origin again during cleanup', () => {
    const environment = new FakeHistoryEnvironment();
    const authority = new ShareTutorialHistoryAuthority(environment);
    const onExit = vi.fn();

    const cleanup = authority.activate(onExit);
    environment.back();
    cleanup();
    environment.flushDeferred();

    expect(onExit).toHaveBeenCalledOnce();
    expect(environment.entries).toHaveLength(1);
    expect(environment.listeners.size).toBe(0);
  });

  it('pushes a newly owned entry over a marker left by a reloaded tutorial', () => {
    const environment = new FakeHistoryEnvironment();
    environment.entries.push({
      state: { [SHARE_TUTORIAL_HISTORY_MARKER]: 'stale-page-generation' },
      url: 'https://pinpop.example/me',
    });
    const authority = new ShareTutorialHistoryAuthority(environment, 'current-page-generation');
    const onExit = vi.fn();

    const cleanup = authority.activate(onExit);

    expect(environment.entries).toHaveLength(3);
    expect(environment.currentState()?.[SHARE_TUTORIAL_HISTORY_MARKER]).toBe(
      'current-page-generation',
    );

    authority.requestExit(onExit);
    cleanup();
    environment.flushDeferred();

    expect(onExit).toHaveBeenCalledOnce();
    expect(environment.entries).toHaveLength(2);
    expect(environment.currentUrl()).toBe('https://pinpop.example/me');
    expect(environment.currentState()?.[SHARE_TUTORIAL_HISTORY_MARKER]).toBe(
      'stale-page-generation',
    );
  });
});
