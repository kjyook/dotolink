import { describe, expect, it, vi } from 'vitest';
import { acceptNotificationEducationLogin } from './post-login-notification-education';
import {
  INITIAL_POST_LOGIN_TUTORIAL_ROUTING_STATE as initial,
  closeAuthPresentation,
  openAuthPresentation,
  routeNativeAuthReturn,
} from './post-login-tutorial-routing';

describe('accepted login handoff to installation education', () => {
  it('accepts only the router decision for the current generation, never stale, closed or replayed callbacks', () => {
    const education = { acceptLogin: vi.fn() };
    const opened = openAuthPresentation(initial, 'MY_PAGE');
    const stale = routeNativeAuthReturn(opened.state, {
      target: 'me',
      presentationGeneration: opened.generation + 1,
    });
    expect(acceptNotificationEducationLogin(stale, false, education)).toBe(false);
    const accepted = routeNativeAuthReturn(opened.state, {
      target: 'me',
      presentationGeneration: opened.generation,
    });
    expect(acceptNotificationEducationLogin(accepted, false, education)).toBe(true);
    const replay = routeNativeAuthReturn(accepted.state, {
      target: 'me',
      presentationGeneration: opened.generation,
    });
    expect(acceptNotificationEducationLogin(replay, false, education)).toBe(false);
    const closed = routeNativeAuthReturn(closeAuthPresentation(opened.state), {
      target: 'me',
      presentationGeneration: opened.generation,
    });
    expect(acceptNotificationEducationLogin(closed, false, education)).toBe(false);
    expect(education.acceptLogin).toHaveBeenCalledTimes(1);
  });
  it('honors recovered NONE suppression while retaining valid archive/place destinations', () => {
    const education = { acceptLogin: vi.fn() };
    const recovered = routeNativeAuthReturn(initial, {
      target: 'map',
      presentationGeneration: null,
    });
    expect(acceptNotificationEducationLogin(recovered, true, education)).toBe(false);
    expect(acceptNotificationEducationLogin(recovered, false, education)).toBe(true);
    for (const origin of ['ARCHIVE', 'PLACE_RESOLUTION'] as const) {
      const opened = openAuthPresentation(initial, origin);
      const decision = routeNativeAuthReturn(opened.state, {
        target: 'archive',
        presentationGeneration: opened.generation,
      });
      expect(acceptNotificationEducationLogin(decision, false, education)).toBe(true);
      expect(decision).toMatchObject({ kind: 'return-from-auth', origin, target: 'archive' });
    }
    expect(education.acceptLogin).toHaveBeenCalledTimes(3);
  });
});
