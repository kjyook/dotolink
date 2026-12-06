/** A released gesture moves at most one snap point; cancellation never navigates. */
export function shouldChangePlaceSheetSnap(distance: number, elapsedMs: number): boolean {
  return distance >= 48 || (distance >= 16 && distance / Math.max(elapsedMs, 1) >= 0.5);
}
