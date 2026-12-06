import { describe, expect, it, vi } from 'vitest';

import {
  INITIAL_POST_LOGIN_TUTORIAL_ROUTING_STATE,
  closeAuthPresentation,
  createManualShareTutorialEntry,
  discardShareTutorial,
  exitShareTutorial,
  openAuthPresentation,
  openManualShareTutorial,
  routeNativeAuthReturn,
} from './post-login-tutorial-routing';

describe('post-login tutorial routing', () => {
  it('increments each AUTH presentation and ignores a completion from a dismissed generation', () => {
    const first = openAuthPresentation(INITIAL_POST_LOGIN_TUTORIAL_ROUTING_STATE, 'MY_PAGE');
    const closed = closeAuthPresentation(first.state);
    const second = openAuthPresentation(closed, 'MY_PAGE');

    expect(first.generation).toBe(1);
    expect(second.generation).toBe(2);
    expect(
      routeNativeAuthReturn(second.state, {
        target: 'me',
        presentationGeneration: first.generation,
      }),
    ).toEqual({ kind: 'ignored', state: second.state });
  });

  it('consumes only a matching non-null MY_PAGE success and rejects null, mismatch and replay', () => {
    const opened = openAuthPresentation(INITIAL_POST_LOGIN_TUTORIAL_ROUTING_STATE, 'MY_PAGE');

    expect(
      routeNativeAuthReturn(opened.state, { target: 'me', presentationGeneration: null }).kind,
    ).toBe('ignored');
    expect(
      routeNativeAuthReturn(opened.state, {
        target: 'me',
        presentationGeneration: opened.generation + 1,
      }).kind,
    ).toBe('ignored');
    expect(
      routeNativeAuthReturn(opened.state, {
        target: 'archive',
        presentationGeneration: opened.generation,
      }).kind,
    ).toBe('ignored');

    const completion = routeNativeAuthReturn(opened.state, {
      target: 'me',
      presentationGeneration: opened.generation,
    });
    expect(completion.kind).toBe('open-post-login-tutorial');
    expect(completion.state.authPresentation).toEqual({
      generation: opened.generation,
      origin: 'MY_PAGE',
      status: 'consumed',
    });
    expect(completion.state.tutorialOrigin).toBe('POST_LOGIN');
    expect(
      routeNativeAuthReturn(completion.state, {
        target: 'me',
        presentationGeneration: opened.generation,
      }).kind,
    ).toBe('ignored');
  });

  it('preserves matching or uncorrelated Archive and Place returns while fencing stale events', () => {
    const archive = openAuthPresentation(INITIAL_POST_LOGIN_TUTORIAL_ROUTING_STATE, 'ARCHIVE');
    const archiveReturn = routeNativeAuthReturn(archive.state, {
      target: 'archive',
      presentationGeneration: archive.generation,
    });
    expect(archiveReturn.kind).toBe('return-from-auth');
    if (archiveReturn.kind === 'return-from-auth') {
      expect(archiveReturn.origin).toBe('ARCHIVE');
      expect(archiveReturn.state.authPresentation?.status).toBe('consumed');
    }

    const place = openAuthPresentation(archiveReturn.state, 'PLACE_RESOLUTION');
    expect(
      routeNativeAuthReturn(place.state, {
        target: 'map',
        presentationGeneration: archive.generation,
      }).kind,
    ).toBe('ignored');
    const placeReturn = routeNativeAuthReturn(place.state, {
      target: 'map',
      presentationGeneration: null,
    });
    expect(placeReturn.kind).toBe('return-from-auth');
    if (placeReturn.kind === 'return-from-auth') {
      expect(placeReturn.origin).toBe('PLACE_RESOLUTION');
    }
  });

  it('keeps a process-recovered null return and rejects an unowned non-null return', () => {
    expect(
      routeNativeAuthReturn(INITIAL_POST_LOGIN_TUTORIAL_ROUTING_STATE, {
        target: 'archive',
        presentationGeneration: null,
      }),
    ).toEqual({
      kind: 'return-from-auth',
      origin: 'NONE',
      state: INITIAL_POST_LOGIN_TUTORIAL_ROUTING_STATE,
      target: 'archive',
    });
    expect(
      routeNativeAuthReturn(INITIAL_POST_LOGIN_TUTORIAL_ROUTING_STATE, {
        target: 'archive',
        presentationGeneration: 1,
      }).kind,
    ).toBe('ignored');
  });

  it('routes post-login exits to Home and manual exits to My Page with focus restoration', () => {
    const opened = openAuthPresentation(INITIAL_POST_LOGIN_TUTORIAL_ROUTING_STATE, 'MY_PAGE');
    const postLogin = routeNativeAuthReturn(opened.state, {
      target: 'me',
      presentationGeneration: opened.generation,
    });
    const postLoginExit = exitShareTutorial(postLogin.state);
    expect(postLoginExit).toEqual({
      kind: 'exit',
      restoreManualEntryFocus: false,
      route: 'map',
      state: { ...postLogin.state, tutorialOrigin: null },
    });

    const manual = openManualShareTutorial(INITIAL_POST_LOGIN_TUTORIAL_ROUTING_STATE);
    const manualExit = exitShareTutorial(manual);
    expect(manualExit.kind).toBe('exit');
    if (manualExit.kind === 'ignored') throw new Error('manual tutorial must exit');
    expect(manualExit.route).toBe('me');
    expect(manualExit.restoreManualEntryFocus).toBe(true);
    expect(manualExit.state.tutorialOrigin).toBeNull();
  });

  it('pins the My Page tutorial entry origin instead of forwarding a press event', () => {
    const open = vi.fn();
    const entry = createManualShareTutorialEntry(open, 'MANUAL_MY_PAGE');

    (entry as (event: unknown) => void)({ type: 'press' });

    expect(open).toHaveBeenCalledOnce();
    expect(open).toHaveBeenCalledWith('MANUAL_MY_PAGE');
  });

  it('discards the tutorial origin when an incoming share takes over', () => {
    const state = openManualShareTutorial(INITIAL_POST_LOGIN_TUTORIAL_ROUTING_STATE);
    const discarded = discardShareTutorial(state);
    expect(discarded.tutorialOrigin).toBeNull();
    expect(exitShareTutorial(discarded)).toEqual({ kind: 'ignored', state: discarded });
  });
});
