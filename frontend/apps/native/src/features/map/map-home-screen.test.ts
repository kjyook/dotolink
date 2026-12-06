import { describe, expect, it } from 'vitest';

import rootSource from '../../../App.tsx?raw';
import sessionSource from '../../app/mentor-demo-map-session.ts?raw';
import mapScreenSource from './map-validation-screen.tsx?raw';

function productBranch(): string {
  const start = mapScreenSource.indexOf("if (surface === 'product') {");
  const validationComment = mapScreenSource.indexOf('// PP-108 R24.', start);

  return mapScreenSource.slice(start, validationComment);
}

describe('Native product map home contract (AC22)', () => {
  it('places notifications beside search over the full-height map canvas', () => {
    const source = productBranch();
    expect(source).not.toMatch(/FeatureHeader|DotoLinkLogo/);
    expect(source).toContain('toolbarTrailing={headerTrailing}');
    expect(source).toContain('!searchSession && !covered');
    expect(source.indexOf('{statusContent}')).toBeGreaterThan(source.indexOf('<LocalMapCanvas'));
    expect(source).toContain('style={[styles.productStatusOverlay,');
    expect(mapScreenSource).toMatch(/productStatusOverlay:\s*\{[^}]*position: 'absolute'/);
  });
  it('composes Map, Auth and embedded detail at App, leaving mentor pins in the fixture only', () => {
    expect(rootSource).toContain('savedPlacePort={{');
    expect(rootSource).toContain('request: auth.requestSavedPlaceMapPreview');
    expect(rootSource).toMatch(
      /renderDetail=\{\(sheet\) => \(\s*<View\b[^>]*\bpaddingTop:\s*primaryTopInset\b[^>]*>\s*<SavedPlaceCardDetailFeature/,
    );
    expect(rootSource).not.toContain('<MentorDemoPlaceCandidateScreen');
    expect(rootSource).not.toContain('nativeMentorDemoMapSession');
    expect(mapScreenSource).toContain('<NativeSavedPlaceMapHost');
    expect(mapScreenSource).not.toContain('favoritePins={NATIVE_MENTOR_DEMO_PINS}');
    expect(mapScreenSource).not.toMatch(
      /from ['"]\.\.\/(?:auth|saved-place-card-detail|place-candidate-selection)/,
    );
    expect(mapScreenSource).toContain('<MapContent surface="validation" />');
    expect(sessionSource).toContain('createNativeMentorDemoMapSession');
  });

  it('keeps map entry independent of the open place sheet and changes only navigation visibility', () => {
    expect(rootSource).toContain(
      "const primaryContentMounted = surface === 'PRIMARY' || authPrimaryRetained;",
    );
    expect(rootSource).toContain("const primaryContentVisible = surface === 'PRIMARY';");
    expect(rootSource).toContain('!keyboardVisible && !mapPlaceSheetOpen');
    const active = rootSource.slice(
      rootSource.indexOf('const productMapActive ='),
      rootSource.indexOf('const mapEntryEpoch ='),
    );
    expect(active).not.toContain('mapPlaceSheetOpen');
    expect(rootSource).toContain('onMapSheetOpenChange={setMapPlaceSheetOpen}');
  });

  it('separates the root map-entry epoch from provider retries and foreground location lifecycle', () => {
    expect(rootSource).toContain('mapEntryEpochCoordinator.preview(mapEntryRetained).epoch');
    expect(rootSource).toContain('mapEntryEpochCoordinator.commit(mapEntryRetained)');
    expect(rootSource).toContain("mapHistoryResult.current && surface === 'PLACE_RESOLUTION' && primaryRoute === 'map'");
    expect(rootSource).not.toMatch(/\.current\s*=\s*advanceMapEntryEpoch/);
    expect(rootSource).toContain('mapActive={productMapActive}');
    expect(rootSource).toContain('mapEntryEpoch={mapEntryEpoch}');
    expect(mapScreenSource).toContain('active = true');
    expect(mapScreenSource).toContain('mapEntryEpoch = 1');
    expect(mapScreenSource).toContain('new NativeUserLocationSession(');
    expect(mapScreenSource).toContain('createNativeUserLocationRuntimePort()');
    expect(mapScreenSource).toContain('AppState.addEventListener');
    expect(mapScreenSource).toContain('mounted: active && (!locationCovered || mapSheetInteractive)');
    expect(mapScreenSource).toContain(
      'userLocationSession.setContext({ ...current, mounted: false })',
    );
    expect(mapScreenSource).not.toMatch(
      /\[foreground, mapEntryEpoch, userLocationSession\][\s\S]{0,200}mounted: false/,
    );
    expect(mapScreenSource).not.toMatch(
      /providerRevision[^\n]*mapEntryEpoch|mapEntryEpoch[^\n]*providerRevision/,
    );
  });

  it('keeps the MapViewer primary with safe states and retry without attribution', () => {
    const source = productBranch();

    expect(source).toContain('testID="map-home-screen"');
    expect(source).toContain('<LocalMapCanvas');
    expect(source).not.toContain('<MapProviderAttribution');
    expect(source).toContain('productRecovery.label');
    expect(source).toContain('productRecovery.run');
    expect(source).toContain('productPresentation.title');
    expect(source).toContain('productPresentation.message');
    expect(mapScreenSource).toContain("title: '지도 준비 중'");
    expect(mapScreenSource).toContain("message: '잠시만 기다려 주세요.'");
    expect(mapScreenSource).toMatch(
      /surface === 'product'\s*\? createNativeMapPresentation\('error'\)/,
    );
  });

  it('does not render validation diagnostic chrome in the product branch', () => {
    const source = productBranch();

    expect(source).not.toMatch(
      /PinPop Map Lab|scenarioGrid|rendererPill|providerPanel|statusSummary|Footprint|Fallback marker/,
    );
  });
});
