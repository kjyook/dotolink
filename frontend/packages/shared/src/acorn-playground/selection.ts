import type { AcornTenRect } from "./generator";
import { ACORN_TEN_COLUMNS, ACORN_TEN_ROWS, ACORN_TEN_SELECTION_COVERAGE } from "./rules";

export type AcornTenLayout = Readonly<{ originX: number; originY: number; cellWidth: number; cellHeight: number }>;
/** Finger rectangle in layout coordinates; corners may arrive in any order. */
export type SelectionRect = Readonly<{ x0: number; y0: number; x1: number; y1: number }>;

const overlap = (a0: number, a1: number, b0: number, b1: number) => Math.max(0, Math.min(a1, b1) - Math.max(a0, b0));
/** Offset in cells; a value within float noise of a grid line snaps onto it (fractional cell sizes). */
const gridUnits = (offset: number, cell: number): number => {
  const units = offset / cell;
  const line = Math.round(units);
  return Math.abs(units - line) < 1e-9 ? line : units;
};

/**
 * A cell is selected when the finger rectangle covers at least half of its area, and the cells under
 * the start point (x0, y0) and the end point (x1, y1) are always selected, so a drag that starts or
 * ends on an acorn includes it. The move is the bounding box of the selected cells; null when no cell
 * qualifies.
 */
export const cellsCoveredBySelection = (selection: SelectionRect, layout: AcornTenLayout): AcornTenRect | null => {
  const values = [selection.x0, selection.y0, selection.x1, selection.y1, layout.originX, layout.originY, layout.cellWidth, layout.cellHeight];
  if (!values.every(Number.isFinite) || layout.cellWidth <= 0 || layout.cellHeight <= 0) return null;
  const left = Math.min(selection.x0, selection.x1);
  const right = Math.max(selection.x0, selection.x1);
  const top = Math.min(selection.y0, selection.y1);
  const bottom = Math.max(selection.y0, selection.y1);
  const cellArea = layout.cellWidth * layout.cellHeight;
  let c0 = Number.POSITIVE_INFINITY;
  let r0 = Number.POSITIVE_INFINITY;
  let c1 = -1;
  let r1 = -1;
  for (let r = 0; r < ACORN_TEN_ROWS; r += 1) {
    const cellTop = layout.originY + r * layout.cellHeight;
    const height = overlap(top, bottom, cellTop, cellTop + layout.cellHeight);
    if (height === 0) continue;
    for (let c = 0; c < ACORN_TEN_COLUMNS; c += 1) {
      const cellLeft = layout.originX + c * layout.cellWidth;
      const width = overlap(left, right, cellLeft, cellLeft + layout.cellWidth);
      if (width * height < cellArea * ACORN_TEN_SELECTION_COVERAGE) continue;
      c0 = Math.min(c0, c); r0 = Math.min(r0, r); c1 = Math.max(c1, c); r1 = Math.max(r1, r);
    }
  }
  for (const [x, y] of [[selection.x0, selection.y0], [selection.x1, selection.y1]] as const) {
    // A point on a grid line belongs to the cell on the rectangle's inner side.
    const cx = gridUnits(x - layout.originX, layout.cellWidth);
    const cy = gridUnits(y - layout.originY, layout.cellHeight);
    const c = x === right && right > left ? Math.ceil(cx) - 1 : Math.floor(cx);
    const r = y === bottom && bottom > top ? Math.ceil(cy) - 1 : Math.floor(cy);
    if (c < 0 || c >= ACORN_TEN_COLUMNS || r < 0 || r >= ACORN_TEN_ROWS) continue;
    c0 = Math.min(c0, c); r0 = Math.min(r0, r); c1 = Math.max(c1, c); r1 = Math.max(r1, r);
  }
  return c1 < 0 ? null : Object.freeze({ c0, r0, c1, r1 });
};
