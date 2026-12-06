/** Ignore abandoned play promises when React replays an effect or the tab hides. */
export function startTutorialVideo(
  video: Pick<HTMLVideoElement, 'play' | 'pause'>,
  visibility: Pick<Document, 'visibilityState' | 'addEventListener' | 'removeEventListener'>,
  onUnavailable: () => void,
): () => void {
  let active = true;
  let generation = 0;
  const synchronize = () => {
    const attempt = ++generation;
    if (visibility.visibilityState === 'hidden') {
      video.pause();
      return;
    }
    void video.play().catch((error: unknown) => {
      if (!active || attempt !== generation) return;
      // pause(), tab suspension and effect cleanup can all interrupt play().
      if (error instanceof Error && error.name === 'AbortError') return;
      onUnavailable();
    });
  };
  visibility.addEventListener('visibilitychange', synchronize);
  synchronize();
  return () => {
    active = false;
    generation += 1;
    visibility.removeEventListener('visibilitychange', synchronize);
    video.pause();
  };
}
