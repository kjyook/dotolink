import { readFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { Children, cloneElement, type ReactElement } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  buildSavedPlaceMapPreviewCollection,
  SAVED_PLACE_MAP_PREVIEW_LIBRARY_CATEGORIES,
} from '@pinpop/shared/saved-place-map-preview';
import { hooks, elements } from './native-sheet-test-support';
vi.mock('react', async (original) => {
  const actual = await original<typeof import('react')>();
  const { hooks } = await import('./native-sheet-test-support');
  return {
    ...actual,
    useState: hooks.useState.bind(hooks),
    useRef: hooks.useRef.bind(hooks),
    useMemo: hooks.useMemo.bind(hooks),
    useEffect: hooks.useEffect.bind(hooks),
  };
});
vi.mock('react-native', () => ({ Image: { resolveAssetSource: () => ({ uri: 'local-acorn' }) } }));
vi.mock('@maplibre/maplibre-react-native', () => ({
  GeoJSONSource: 'source',
  Images: 'images',
  Layer: 'layer',
}));
import { SavedPlaceMapLayers, savedPlaceLabelExpression } from './saved-place-map-layers';
import { SAVED_PLACE_MARKER_ASSET } from './saved-place-marker-asset';
import { createProviderPlaceLabelLayers } from './provider-place-labels';
import { NATIVE_MAPTILER_PLANET_V4_SOURCE_LAYERS } from './native-maptiler-runtime-style-capabilities';

const collection = buildSavedPlaceMapPreviewCollection(
  [...SAVED_PLACE_MAP_PREVIEW_LIBRARY_CATEGORIES, 'OTHER' as const].map((category, index) => ({
    cardId: `10000000-0000-4000-8000-${String(index + 1).padStart(12, '0')}`,
    displayName: `비공개 ${category} ${index}`,
    libraryCategory: category,
    displayCategoryLabel: '카테고리',
    displayKeywords: ['비공개 키워드'],
    longitude: '126.978000000000000',
    latitude: index === 5 ? '86.000000000000000' : '37.566500000000000',
  })),
);
function setup() {
  const camera = { current: { easeTo: vi.fn() } };
  const zoom = { current: 17 };
  const select = vi.fn();
  const failure = vi.fn();
  let generation = 0;
  const render = () =>
    hooks.render(() =>
      SavedPlaceMapLayers({
        collection,
        camera: camera as never,
        zoom,
        generation,
        showText: true,
        onSelect: select,
        onFailure: failure,
      }),
    );
  return {
    camera,
    zoom,
    select,
    failure,
    render,
    replace: () => {
      generation++;
      return render();
    },
  };
}
const source = (tree: unknown) => elements(tree, (node) => node.type === 'source')[0]!;
const layer = (tree: unknown, id: string) =>
  elements(
    tree,
    (node) => node.type === 'layer' && node.props.id === `pinpop-saved-place-${id}`,
  )[0];
beforeEach(() => hooks.reset());
afterEach(() => hooks.reset());
describe('Native identity-only clustered saved map layers', () => {
  it('keeps the original Figma round-badge bytes and uses one acorn registration for all five categories', () => {
    const bytes = readFileSync(
      new URL(
        '../../../assets/map-theme/pinpop-saved-place-acorn-round-badge.png',
        import.meta.url,
      ),
    );
    expect(bytes.length).toBe(SAVED_PLACE_MARKER_ASSET.encodedBytes);
    expect(createHash('sha256').update(bytes).digest('hex')).toBe(SAVED_PLACE_MARKER_ASSET.sha256);
    const png = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    expect([png.getUint32(16), png.getUint32(20)]).toEqual([1254, 1254]);
    const tree = setup().render();
    const images = elements(tree, (node) => node.type === 'images');
    expect(Object.keys(images[0]!.props.images)).toEqual([SAVED_PLACE_MARKER_ASSET.logicalId]);
    expect(Object.keys(images[1]!.props.images)).toHaveLength(5);
  });
  it('publishes exactly one identity-only source, leaving list-only latitudes and private labels out of source data', () => {
    const tree = setup().render();
    expect(elements(tree, (node) => node.type === 'source')).toHaveLength(1);
    expect(source(tree).props).toMatchObject({
      cluster: true,
      clusterRadius: 56,
      clusterMaxZoom: 14,
      data: collection.geoJson,
    });
    expect(source(tree).props.data.features).toHaveLength(5);
    for (const feature of source(tree).props.data.features)
      expect(Object.keys(feature.properties)).toEqual(['cardId']);
    expect(JSON.stringify(source(tree).props.data)).not.toContain('비공개');
    expect(collection.accessibleListOnlyCardIds).toHaveLength(1);
    const expression = JSON.stringify(savedPlaceLabelExpression(collection));
    expect(expression).toContain('비공개 FOOD');
    expect(expression).not.toContain(collection.accessibleListOnlyCardIds[0]!);
  });
  it('re-registers current images after style replacement without losing the collection or accepting stale readiness', () => {
    const subject = setup();
    let tree = subject.render();
    const old = elements(tree, (node) => node.type === 'images')[0]!;
    old.props.onImageRegistration({
      nativeEvent: {
        registrationId: old.props.registrationId,
        status: 'ready',
        requestedImageCount: 1,
      },
    });
    tree = subject.render();
    expect(layer(tree, 'symbol')?.props.minzoom).toBe(15);
    tree = subject.replace();
    expect(layer(tree, 'symbol')).toBeUndefined();
    old.props.onImageRegistration({
      nativeEvent: {
        registrationId: old.props.registrationId,
        status: 'ready',
        requestedImageCount: 1,
      },
    });
    tree = subject.render();
    expect(layer(tree, 'symbol')).toBeUndefined();
    const images = elements(tree, (node) => node.type === 'images');
    images.forEach((node, index) =>
      node.props.onImageRegistration({
        nativeEvent: {
          registrationId: node.props.registrationId,
          status: 'ready',
          requestedImageCount: index ? 5 : 1,
        },
      }),
    );
    tree = subject.render();
    expect(layer(tree, 'symbol')?.props.layout['icon-image']).toBe(
      SAVED_PLACE_MARKER_ASSET.logicalId,
    );
    expect(layer(tree, 'label')?.props.minzoom).toBe(17);
    expect(source(tree).props.data).toBe(collection.geoJson);
    expect(subject.failure).not.toHaveBeenCalled();
  });
  it('retains native layer identity when category images register before the marker image', () => {
    const subject = setup();
    const bridgeChildren = (tree: unknown) =>
      Children.map(
        source(tree).props.children.filter(Boolean),
        (child: ReactElement<{ id: string }>) => cloneElement(child, {}),
      )!;
    let tree = subject.render();
    const [marker, categories] = elements(tree, (node) => node.type === 'images');
    categories!.props.onImageRegistration({
      nativeEvent: {
        registrationId: categories!.props.registrationId,
        status: 'ready',
        requestedImageCount: 5,
      },
    });
    tree = subject.render();
    const before = new Map(bridgeChildren(tree).map((child) => [child.key, child.props.id]));
    marker!.props.onImageRegistration({
      nativeEvent: {
        registrationId: marker!.props.registrationId,
        status: 'ready',
        requestedImageCount: 1,
      },
    });
    for (const child of bridgeChildren(subject.render())) {
      if (before.has(child.key)) expect(child.props.id).toBe(before.get(child.key));
    }
  });
  it('handles clusters with camera-only expansion and selects only known pins at zoom 15+', async () => {
    const subject = setup();
    let tree = subject.render();
    const src = source(tree);
    src.props.ref.current = { getClusterExpansionZoom: vi.fn(async () => 15) };
    const event = (properties: unknown) => ({
      stopPropagation: vi.fn(),
      nativeEvent: {
        features: [{ geometry: { type: 'Point', coordinates: [126.978, 37.5665] }, properties }],
      },
    });
    await src.props.onPress(event({ cluster_id: 3 }));
    expect(subject.camera.current.easeTo).toHaveBeenLastCalledWith({
      center: [126.978, 37.5665],
      zoom: 15,
      duration: 0,
    });
    expect(subject.select).not.toHaveBeenCalled();
    subject.zoom.current = 14;
    await src.props.onPress(event({ cardId: collection.mapPinCardIds[0] }));
    expect(subject.select).not.toHaveBeenCalled();
    subject.zoom.current = 15;
    await src.props.onPress(event({ cardId: collection.mapPinCardIds[0] }));
    expect(subject.select).toHaveBeenCalledWith(collection.mapPinCardIds[0]);
    await src.props.onPress(event({ cardId: 'not-current' }));
    expect(subject.select).toHaveBeenCalledOnce();
    let finish!: (zoom: number) => void;
    src.props.ref.current = {
      getClusterExpansionZoom: () =>
        new Promise((resolve) => {
          finish = resolve;
        }),
    };
    const pending = src.props.onPress(event({ cluster_id: 4 }));
    subject.replace();
    subject.camera.current.easeTo.mockClear();
    finish(16);
    await pending;
    expect(subject.camera.current.easeTo).not.toHaveBeenCalled();
  });
  it('uses only validated label capabilities and preserves point/line/water filters and Korean name order', () => {
    expect(createProviderPlaceLabelLayers('source', ['unknown'])).toEqual([]);
    const layers = createProviderPlaceLabelLayers(
      'source',
      NATIVE_MAPTILER_PLANET_V4_SOURCE_LAYERS,
    );
    expect(layers).toHaveLength(15);
    expect(
      layers
        .filter((item) => item['source-layer']?.startsWith('poi_'))
        .map((item) => item['source-layer']),
    ).toEqual(['poi_public', 'poi_education', 'poi_healthcare', 'poi_shopping', 'poi_food']);
    const waterLine = layers.find((item) => item['source-layer'] === 'water_label')!;
    const waterPoint = layers.find((item) => item['source-layer'] === 'water_centroid')!;
    expect(JSON.stringify(waterLine.filter)).toContain('LineString');
    expect(JSON.stringify(waterPoint.filter)).toContain('Point');
    expect(JSON.stringify(waterPoint.filter)).toContain('unrecognized');
    expect(JSON.stringify(waterPoint.filter)).toContain('drain');
    const field = JSON.stringify(layers[0]!.layout?.['text-field']);
    expect(field.indexOf('name:ko')).toBeLessThan(field.indexOf('name_ko'));
    expect(field.indexOf('name_ko')).toBeLessThan(field.indexOf('name:en'));
  });
});
