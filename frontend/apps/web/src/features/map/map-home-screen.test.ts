import { existsSync, readFileSync } from 'node:fs';

import { describe, expect, it } from 'vitest';

const homePageSource = readFileSync(new URL('../../app/page.tsx', import.meta.url), 'utf8');
const savedHomeSource = readFileSync(
  new URL('../../app/saved-place-map-home.tsx', import.meta.url),
  'utf8',
);
const mapScreenSource = readFileSync(
  new URL('./map-validation-screen.tsx', import.meta.url),
  'utf8',
);
const mapCanvasSource = readFileSync(new URL('./local-map-canvas.tsx', import.meta.url), 'utf8');
const previewPanelSource = readFileSync(
  new URL('./saved-place-map-preview-panel.tsx', import.meta.url),
  'utf8',
);

function productBranch(): string {
  const start = mapScreenSource.indexOf("if (surface === 'product') {");
  const nextReturn = mapScreenSource.indexOf('\n  return (', start + 30);
  return mapScreenSource.slice(start, nextReturn);
}

describe('Web saved-place product map home contract (PP-156 AC4)', () => {
  it('mounts the saved-place composition at / and keeps Map Lab separate', () => {
    expect(homePageSource).toContain("import { SavedPlaceMapHome } from './saved-place-map-home'");
    expect(homePageSource).toContain('<SavedPlaceMapHome />');
    expect(savedHomeSource).toContain('createSavedPlaceMapPreviewRuntime({');
    expect(savedHomeSource).toContain('currentAuthenticatedPrincipalEpoch');
    expect(savedHomeSource).toContain('<MapHomeScreen');
    expect(mapScreenSource).toContain('<MapScreen {...props} surface="product" />');
    expect(mapScreenSource).toContain('<MapScreen seam={seam} surface="validation" />');
    expect(existsSync(new URL('../../app/mentor-demo-map-home.tsx', import.meta.url))).toBe(false);
  });

  it('removes synthetic product pins, footprints and candidate navigation', () => {
    const source = productBranch();

    expect(source).toContain('overlayMode="saved"');
    expect(source).toContain('savedPlaceCollection=');
    expect(savedHomeSource).not.toMatch(
      /WEB_MENTOR_DEMO_PINS|place-candidate-selection|router\.|push\(|replace\(/,
    );
    expect(source).not.toMatch(/favoritePins|WEB_MAP_SOURCE_ID|Synthetic|candidate/);
    expect(mapCanvasSource).toContain("if (overlayMode === 'validation') {");
    expect(mapCanvasSource).toContain('SAVED_PLACE_MAP_SOURCE_ID');
    expect(mapCanvasSource).not.toContain('createFavoriteMarkerElement');
  });

  it('keeps the basemap primary while rendering distinct saved data states and retry', () => {
    const source = productBranch();

    expect(source).toContain('data-testid="map-home-screen"');
    expect(source).toContain('<LocalMapCanvas');
    expect(source).toContain('<StatusOverlay');
    expect(source).toContain('<SavedPlaceMapPreviewPanel');
    expect(previewPanelSource).toContain("snapshot.phase === 'NO_SESSION'");
    expect(previewPanelSource).toContain("snapshot.phase === 'LOADING'");
    expect(previewPanelSource).toContain("snapshot.phase === 'EMPTY'");
    expect(previewPanelSource).toContain("snapshot.phase === 'ERROR'");
    expect(previewPanelSource).toContain('처음부터 다시 불러오기');
    expect(previewPanelSource).toContain('aria-live="polite"');
  });

  it('keeps pin previews local and composes explicit detail through the app boundary', () => {
    expect(previewPanelSource).toContain('previewByCardId.get(pinnedCardId)');
    expect(previewPanelSource).not.toMatch(/temporaryCardId|onPointerEnter|onFocus/);
    expect(previewPanelSource).toContain('data-saved-place-panel="list"');
    expect(previewPanelSource).toContain('<MapPlaceSheet');
    expect(previewPanelSource).not.toMatch(/next\/link|href=|router\.|history\.|fetch\(/);
    expect(savedHomeSource).toContain('SavedPlaceCardDetailSheetFeature');
    expect(mapScreenSource).not.toMatch(/saved-place-card-detail|router\.|prefetch|history\./);
  });
});
