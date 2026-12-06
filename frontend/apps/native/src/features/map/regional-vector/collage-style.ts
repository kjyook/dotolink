import type { NativeUserApprovedThemeLayer as Layer } from '../native-user-approved-theme-style';

/** User-selected road-first collage; shared by artwork-on and artwork-off. */
const PALETTE = {
  ground: '#F2F2EB',
  green: '#D3DFCA',
  forest: '#C2D1B8',
  water: '#BED8DC',
  road: '#FFFFFA',
  roadEdge: '#C3C7B9',
  building: '#CACCC0',
} as const;

/** Restyle existing geometry only. Sources, filters, LOD and layer order stay intact. */
export function applyRoadCollageStyle(layers: readonly Layer[]): readonly Layer[] {
  return layers.map((layer) => {
    const { id } = layer;
    const paint = { ...layer.paint };
    let layout = layer.layout;
    let hidden = false;

    if (id === 'pinpop-theme-background-base') paint['background-color'] = PALETTE.ground;
    if (id === 'pinpop-theme-water-base') {
      paint['fill-color'] = PALETTE.water;
      paint['fill-opacity'] = 1;
    }
    if (id === 'pinpop-theme-water-outline') hidden = true;
    if (id === 'pinpop-theme-waterway') paint['line-color'] = PALETTE.water;
    if (id === 'pinpop-theme-background-pattern' || id === 'pinpop-theme-water-pattern') {
      delete paint['background-pattern'];
      delete paint['fill-pattern'];
      hidden = true;
    }

    if (id.startsWith('dotolink-regional-') && layer.type === 'fill') {
      paint['fill-color'] = ['forest', 'wood'].includes(layer['source-layer'] ?? '')
        ? PALETTE.forest
        : PALETTE.green;
      paint['fill-opacity'] = 1;
    }
    if (id === 'pinpop-theme-building-roof') {
      paint['fill-color'] = PALETTE.building;
      paint['fill-opacity'] = 1;
    }
    if (id === 'pinpop-theme-building-shadow' || id === 'pinpop-theme-building-outline') {
      hidden = true;
    }

    // Include pathway: park paths and alleys must stay legible alongside roads.
    if (id.startsWith('pinpop-theme-road-') || id.startsWith('pinpop-theme-pathway-')) {
      if (id.endsWith('-surface')) paint['line-color'] = PALETTE.road;
      if (id.endsWith('-casing')) paint['line-color'] = PALETTE.roadEdge;
      if (id.endsWith('-pattern') || id.endsWith('-highlight')) {
        delete paint['line-pattern'];
        hidden = true;
      }
    }

    // Keep route colours, but remove the illustrated sleepers from both
    // provider subway geometry and the bundled railway supplement.
    if (id === 'pinpop-theme-railway-track' || id === 'pinpop-theme-subway-track') {
      delete paint['line-pattern'];
      hidden = true;
    }
    if (id === 'pinpop-theme-subway-station') {
      // This symbol also owns the station name and the artwork insertion
      // anchor. Keep it as text only, without the building's collision box.
      layout = Object.fromEntries(
        Object.entries(layer.layout ?? {}).filter(([key]) => !key.startsWith('icon-')),
      );
      layout = { ...layout, 'text-anchor': 'center', 'text-offset': [0, 0] };
      delete paint['icon-opacity'];
    }

    return {
      ...layer,
      paint,
      ...(layout ? { layout } : {}),
      ...(hidden ? { layout: { ...layout, visibility: 'none' } } : {}),
    };
  });
}
