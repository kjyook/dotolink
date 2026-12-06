/* eslint-disable @next/next/no-img-element -- Local, exact Figma vector exports. */

export type PlaceSheetIconName =
  | 'chevron-up'
  | 'chevron-down'
  | 'close'
  | 'heart'
  | 'pin'
  | 'clock'
  | 'copy'
  | 'menu'
  | 'wallet'
  | 'car'
  | 'external'
  | 'navigation';

/** Figma public-design, Map/PlaceSheet (2280:9600 / 2280:9635). */
export function PlaceSheetIcon({
  name,
  size = 20,
}: {
  readonly name: PlaceSheetIconName;
  readonly size?: number;
}) {
  return (
    <img
      alt=""
      aria-hidden="true"
      draggable={false}
      src={`/map-place-sheet/${name}.svg`}
      width={size}
      height={size}
      style={{ width: size, height: size, flexShrink: 0 }}
    />
  );
}
