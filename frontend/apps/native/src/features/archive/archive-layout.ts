import { BOUNDED_SHELL_MAX_WIDTH } from '../../components/layout/primary-navigation-items';

export function createNativeArchiveFilterLayout(fontScale: number, viewportWidth: number, count: number) {
  const paddingHorizontal = 14;
  const preferredGap = 18;
  const minimumGap = 12;
  const width = Math.min(BOUNDED_SHELL_MAX_WIDTH, viewportWidth);
  // The two-character labels need room to scale without wrapping.
  const tabWidth = Math.max(52, Math.ceil(28 * fontScale) + 8);
  const fullWidth = 2 * paddingHorizontal + count * tabWidth + (count - 1) * preferredGap;
  if (width >= fullWidth) return { paddingHorizontal, tabWidth, gap: preferredGap };

  // Leave the viewport edge at the center of the first partially visible tab.
  const distanceToEdge = width - paddingHorizontal - tabWidth / 2;
  const fullTabs = Math.min(count - 1, Math.floor(distanceToEdge / (tabWidth + minimumGap)));
  const gap = fullTabs > 0 ? distanceToEdge / fullTabs - tabWidth : minimumGap;
  return { paddingHorizontal, tabWidth, gap };
}

export interface NativeArchiveResponsiveMetrics {
  readonly columns: 1 | 2;
  readonly cardWidth: number;
  readonly photoHeight: number;
  readonly addressRowHeight: number;
  readonly titleRowHeight: number;
  readonly cardCopyHeight: number;
  readonly cardHeight: number;
  readonly categoryRowHeight: number;
  readonly filterHeight: number;
  readonly largeText: boolean;
  readonly searchHeight: number;
  readonly summaryHeight: number;
  readonly textLines: 1 | 2;
}

/** Figma's 390pt gallery, with room for larger accessibility text. */
export function createNativeArchiveResponsiveMetrics(
  fontScale: number,
  viewportWidth = 390,
): NativeArchiveResponsiveMetrics {
  const scale = Number.isFinite(fontScale) ? Math.max(1, fontScale) : 1;
  const width = Number.isFinite(viewportWidth)
    ? Math.min(BOUNDED_SHELL_MAX_WIDTH, Math.max(240, viewportWidth))
    : 390;
  const largeText = scale >= 1.3;
  const columns = largeText || width < 340 ? 1 : 2;
  const cardWidth = (width - 32 - (columns - 1) * 12) / columns;
  const textLines = largeText ? 2 : 1;
  const titleRowHeight = Math.ceil(24 * scale * textLines);
  const addressRowHeight = Math.ceil(16 * scale * textLines);
  const categoryRowHeight = Math.ceil(14 * scale * textLines + 8);
  const cardCopyHeight = Math.ceil(32 * scale + 16);
  const photoHeight = Math.max(
    Math.round(Math.min(320, cardWidth * 184 / 173)),
    Math.max(44, categoryRowHeight) + titleRowHeight + addressRowHeight + 32,
  );
  const filterHeight = Math.max(44, Math.ceil(20 * scale + 20));
  return {
    columns,
    cardWidth,
    photoHeight,
    addressRowHeight,
    titleRowHeight,
    cardCopyHeight,
    cardHeight: photoHeight + cardCopyHeight,
    categoryRowHeight,
    filterHeight,
    largeText,
    searchHeight: Math.max(44, Math.ceil(20 * scale + 16)),
    summaryHeight: Math.max(32, Math.ceil(18 * scale + 14)),
    textLines,
  };
}
