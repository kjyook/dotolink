import { describe, expect, it, vi } from 'vitest';
import { startTutorialVideo } from './share-tutorial-video';

function visibility() {
  const target = new EventTarget();
  return Object.assign(target, { visibilityState: 'visible' as DocumentVisibilityState });
}

describe('tutorial video playback lifecycle', () => {
  it('ignores a play rejection from the effect React already disposed', async () => {
    const first = Promise.withResolvers<void>();
    const video = {
      play: vi.fn().mockReturnValueOnce(first.promise).mockResolvedValue(undefined),
      pause: vi.fn(),
    };
    const document = visibility();
    const fallback = vi.fn();
    const stop = startTutorialVideo(video, document, fallback);
    stop();
    const stopSecond = startTutorialVideo(video, document, fallback);
    first.reject(new DOMException('interrupted by pause', 'AbortError'));
    await Promise.resolve();
    expect(fallback).not.toHaveBeenCalled();
    expect(video.play).toHaveBeenCalledTimes(2);
    stopSecond();
  });
  it('pauses in the background and resumes without accepting the abandoned failure', async () => {
    const pending = Promise.withResolvers<void>();
    const video = {
      play: vi.fn().mockReturnValueOnce(pending.promise).mockResolvedValue(undefined),
      pause: vi.fn(),
    };
    const document = visibility();
    const fallback = vi.fn();
    const stop = startTutorialVideo(video, document, fallback);
    document.visibilityState = 'hidden';
    document.dispatchEvent(new Event('visibilitychange'));
    pending.reject(new DOMException('interrupted', 'AbortError'));
    await Promise.resolve();
    document.visibilityState = 'visible';
    document.dispatchEvent(new Event('visibilitychange'));
    expect(fallback).not.toHaveBeenCalled();
    expect(video.play).toHaveBeenCalledTimes(2);
    stop();
  });
  it('uses the poster for an actual unsupported or blocked playback', async () => {
    const fallback = vi.fn();
    const stop = startTutorialVideo(
      {
        play: vi.fn().mockRejectedValue(new DOMException('unsupported', 'NotSupportedError')),
        pause: vi.fn(),
      },
      visibility(),
      fallback,
    );
    await Promise.resolve();
    expect(fallback).toHaveBeenCalledOnce();
    stop();
  });
});
