import type { PetPosition } from './pet-preferences';

export type PetSafeRect = Readonly<{ left: number; top: number; right: number; bottom: number }>;
export type PetPoint = Readonly<{ x: number; y: number }>;

export const PET_DEFAULT_POSITION: PetPosition = Object.freeze({ x: 1, y: 0.62 });

/**
 * Area the pet's top-left corner may occupy (R2): Safe Area minus the top header band and the
 * bottom band (bottom navigation, map FAB group or sheet handle — whichever App reports as larger).
 */
export function petSafeRect(input: Readonly<{
  width: number;
  height: number;
  topBand: number;
  bottomBand: number;
  size: number;
  margin: number;
}>): PetSafeRect | null {
  const left = input.margin;
  const right = input.width - input.size - input.margin;
  const top = input.topBand + input.margin;
  const bottom = input.height - input.bottomBand - input.size - input.margin;
  if (right < left || bottom < top) return null;
  return { left, top, right, bottom };
}

export function clampPetPoint(point: PetPoint, rect: PetSafeRect): PetPoint {
  return {
    x: Math.min(rect.right, Math.max(rect.left, point.x)),
    y: Math.min(rect.bottom, Math.max(rect.top, point.y)),
  };
}

export function pointFromRatio(position: PetPosition | null, rect: PetSafeRect): PetPoint {
  const ratio = position ?? PET_DEFAULT_POSITION;
  return {
    x: rect.left + (rect.right - rect.left) * ratio.x,
    y: rect.top + (rect.bottom - rect.top) * ratio.y,
  };
}

export function ratioFromPoint(point: PetPoint, rect: PetSafeRect): PetPosition {
  const span = (from: number, to: number, value: number) => (to === from ? 0 : (value - from) / (to - from));
  const clamp = (value: number) => Math.min(1, Math.max(0, value));
  return { x: clamp(span(rect.left, rect.right, point.x)), y: clamp(span(rect.top, rect.bottom, point.y)) };
}

/**
 * Cards sit above the pet; when the stack does not fit there they flip below. When it fits on
 * neither side (short viewport) the side with more usable room wins, and the caller trims the stack.
 */
export function cardPlacement(petTop: number, petSize: number, stackHeight: number, topLimit: number, bottomLimit = Number.POSITIVE_INFINITY): 'above' | 'below' {
  const above = petTop - 8 - topLimit;
  const below = bottomLimit - (petTop + petSize + 8);
  if (above >= stackHeight) return 'above';
  if (below >= stackHeight) return 'below';
  return above >= below ? 'above' : 'below';
}

export const PET_LONG_PRESS_MS = 320;
export const PET_TAP_SLOP = 8;
