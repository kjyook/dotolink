/** The hero artwork and its touch target share the same contained avatar rectangle. */
export const IMMERSIVE_SQUIRREL_STYLE = {
  position: 'absolute',
  left: '29.49%',
  top: '55.05%',
  width: '40.51%',
  height: '21.01%',
} as const;

export function squirrelTouchFrame(width: number, height: number) {
  const w = (width * parseFloat(IMMERSIVE_SQUIRREL_STYLE.width)) / 100;
  const h = (height * parseFloat(IMMERSIVE_SQUIRREL_STYLE.height)) / 100;
  const edge = Math.min(w, h);
  return {
    position: 'absolute' as const,
    left: (width * parseFloat(IMMERSIVE_SQUIRREL_STYLE.left)) / 100 + (w - edge) / 2,
    top: (height * parseFloat(IMMERSIVE_SQUIRREL_STYLE.top)) / 100 + (h - edge) / 2,
    width: edge,
    height: edge,
  };
}
