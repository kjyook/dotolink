import { describe, expect, it } from 'vitest';
import { resolveManualSearchSheetMetrics } from './manual-search-sheet-layout';

describe('Native manual-search sheet layout', () => {
  it('fits the entire sheet above an iPhone keyboard and collapses the map', () => {
    const metrics = resolveManualSearchSheetMetrics({
      height: 844,
      topInset: 47,
      bottomInset: 34,
      keyboardTop: 498,
      results: true,
      selected: true,
    });

    expect(metrics).toEqual({
      keyboardInset: 346,
      keyboardVisible: true,
      mapVisible: false,
      sheetTop: 84,
      sheetHeight: 414,
      footerBottom: 8,
    });
    expect(metrics.sheetHeight + metrics.keyboardInset + metrics.sheetTop).toBe(844);
  });

  it('restores the map and safe-area footer after the keyboard closes', () => {
    const metrics = resolveManualSearchSheetMetrics({
      height: 844,
      topInset: 47,
      bottomInset: 34,
      keyboardTop: null,
      results: true,
      selected: true,
    });

    expect(metrics.keyboardInset).toBe(0);
    expect(metrics.keyboardVisible).toBe(false);
    expect(metrics.mapVisible).toBe(true);
    expect(metrics.sheetTop).toBe(136);
    expect(metrics.sheetHeight).toBe(708);
    expect(metrics.footerBottom).toBe(34);
  });

  it('keeps the unselected result sheet at the Figma 708pt height', () => {
    const metrics = resolveManualSearchSheetMetrics({
      height: 844,
      topInset: 47,
      bottomInset: 34,
      keyboardTop: null,
      results: true,
    });
    expect(metrics.sheetTop).toBe(136);
    expect(metrics.sheetHeight).toBe(708);
    expect(metrics.mapVisible).toBe(false);
  });

  it('keeps the compact search state bounded on a shorter screen', () => {
    const metrics = resolveManualSearchSheetMetrics({
      height: 667,
      topInset: 20,
      bottomInset: 0,
      keyboardTop: 376,
      results: false,
    });

    expect(metrics.sheetHeight).toBe(344);
    expect(metrics.mapVisible).toBe(false);
  });

  it('does not subtract the keyboard twice when the native window already resized', () => {
    const fullWindow = resolveManualSearchSheetMetrics({
      height: 844,
      topInset: 47,
      bottomInset: 34,
      keyboardTop: 498,
      results: true,
      selected: true,
    });
    const resizedWindow = resolveManualSearchSheetMetrics({
      height: 498,
      topInset: 47,
      bottomInset: 34,
      keyboardTop: 498,
      results: true,
      selected: true,
    });

    expect(resizedWindow.keyboardInset).toBe(0);
    expect(resizedWindow.sheetHeight).toBe(fullWindow.sheetHeight);
  });
});
