const SHEET_TOP_GAP = 12;
const KEYBOARD_SHEET_TOP = 84;
const SHEET_HEIGHT = 708;

export function resolveManualSearchSheetMetrics({
  height,
  topInset,
  bottomInset,
  keyboardTop,
  results,
  selected = false,
}: {
  readonly height: number;
  readonly topInset: number;
  readonly bottomInset: number;
  readonly keyboardTop: number | null;
  readonly results: boolean;
  readonly selected?: boolean;
}) {
  // The modal may already be resized to the keyboard. Compare its measured
  // height with the keyboard's screen position so the inset is applied once.
  const keyboardVisible = keyboardTop !== null;
  const keyboardInset = keyboardTop === null ? 0 : Math.max(0, height - keyboardTop);
  const visibleBottom = height - keyboardInset;
  const minimumTop = Math.max(topInset + SHEET_TOP_GAP, SHEET_TOP_GAP);
  const sheetTop = keyboardVisible
    ? Math.min(KEYBOARD_SHEET_TOP, Math.max(minimumTop, visibleBottom - 360))
    : Math.max(minimumTop, height - SHEET_HEIGHT);

  return {
    keyboardInset,
    keyboardVisible,
    mapVisible: results && selected && !keyboardVisible,
    sheetTop,
    sheetHeight: Math.max(0, visibleBottom - sheetTop),
    footerBottom: keyboardVisible ? 8 : Math.max(bottomInset, 24),
  } as const;
}
