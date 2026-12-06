/** Window coordinates; the retained app footer is already outside the map viewport. */
export function mapSheetGeometry(input: {
  height: number;
  mapHeight: number;
  footerHeight: number;
  headerHeight: number;
  topInset: number;
  width?: number;
  bottomInset?: number;
  summaryContentHeight?: number;
}) {
  const height = Math.max(1, input.height);
  const maximum = Math.max(2, height - input.topInset - 16);
  const listMin = Math.min(
    maximum - 1,
    input.footerHeight + Math.max(height * 0.1, input.headerHeight + 24),
  );
  const listMax = Math.min(maximum, Math.max(listMin + 1, input.footerHeight + height * 0.78));
  // Search keeps the map visible above the keyboard instead of adding keyboard
  // height to the normal list detent. The library resizes its scrollable below it.
  const searchMax = Math.min(maximum, Math.max(listMin + 1, height * 0.76));
  // Reserve room for a 3:2 photo, ordinary header, pager, visit status and fixed safe-area actions.
  // Long text / larger fonts keep a scroll fallback within the available window.
  const summaryContent = input.width
    ? Math.max(0, input.width - 40) / (3 / 2) + 308 + (input.bottomInset ?? 0)
    : 288;
  const summaryCap = Math.min(maximum, Math.max(height * 0.65, summaryContent));
  // Native content already includes the measured action footer and its 16dp gap.
  // Shrink unused room only; the existing cap/scroll fallback still bounds long content.
  const measured = input.summaryContentHeight;
  const summaryMax =
    measured !== undefined && Number.isFinite(measured) && measured > 0
      ? Math.min(summaryCap, Math.max(288, measured + 24))
      : summaryCap;
  const summaryMin = Math.min(summaryMax - 1, Math.max(height * 0.2, 144));
  return {
    list: [listMin, listMax],
    search: [Math.min(listMin, searchMax - 1), searchMax],
    summary: [summaryMin, summaryMax],
    occlusion: (sheetHeight: number) => Math.max(0, sheetHeight - (height - input.mapHeight)),
  };
}

/** Android's summary lives in the map frame, above the retained app footer. */
export function androidMapSummaryGeometry(input: {
  height: number;
  width: number;
  bottomInset: number;
  minimumContentHeight?: number;
  contentHeight?: number;
}) {
  const maximum = Math.max(2, input.height - 16);
  const compact = Math.min(
    maximum - 1,
    Math.max(input.height * 0.2, (input.minimumContentHeight ?? 196) + 44),
  );
  const natural = Math.max(0, input.width - 40) / 1.5 + 308 + input.bottomInset;
  const cap = Math.min(maximum, Math.max(compact + 1, input.height * 0.65, natural));
  const expanded = Math.max(
    compact + 1,
    Math.min(cap, input.contentHeight ? input.contentHeight + 44 : cap),
  );
  return [compact, expanded];
}
