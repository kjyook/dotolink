import type {
  MentorDemoRuntimeStyleThemeOperation,
  MentorDemoUrbanRailwayRuntimeStyleThemeResult,
  MentorDemoUserApprovedThemeNumberStops,
  MentorDemoUserApprovedThemeZoomValue,
} from '@pinpop/shared';

import { createProviderPlaceLabelLayers } from './provider-place-labels';

export interface ProviderThemeLayer {
  readonly id: string;
  readonly type: 'background' | 'fill' | 'line' | 'symbol';
  readonly source?: string;
  readonly 'source-layer'?: string;
  readonly minzoom?: number;
  readonly maxzoom?: number;
  readonly filter?: unknown;
  readonly layout?: Readonly<Record<string, unknown>>;
  readonly paint?: Readonly<Record<string, unknown>>;
}

export interface ProviderThemeLayerApplication {
  readonly layer: ProviderThemeLayer;
  readonly beforeId?: string;
}

export interface ProviderThemeLayerApplicationGroup {
  readonly kind: 'supplement-theme' | 'subway-theme' | 'remaining-theme' | 'place-labels';
  readonly applications: readonly ProviderThemeLayerApplication[];
}

export interface ProviderThemeLayerPlan {
  /** Final MapLibre z-order after all application groups have completed. */
  readonly layers: readonly ProviderThemeLayer[];
  /** R13 mutation order; beforeId placements preserve the final z-order above. */
  readonly applicationGroups: readonly ProviderThemeLayerApplicationGroup[];
  readonly diagnostics: {
    readonly candidateId: string;
    readonly manifestDigest: string;
    readonly roadPatterns: string;
    readonly subwayTrackPattern: string;
  };
}

interface ProviderThemePlanOptions {
  readonly roadPatternsReady: boolean;
  readonly subwayTrackPatternReady: boolean;
  readonly labelSourceLayers?: readonly string[];
}

type MappedTheme = Extract<
  MentorDemoUrbanRailwayRuntimeStyleThemeResult,
  { readonly kind: 'mapped' }
>;
type ThemeRecipe = Extract<MentorDemoRuntimeStyleThemeOperation, { readonly kind: 'theme-recipe' }>;

function linear(stops: MentorDemoUserApprovedThemeNumberStops): unknown[] {
  return ['interpolate', ['linear'], ['zoom'], ...stops.flatMap(([zoom, value]) => [zoom, value])];
}

function exponential(stops: MentorDemoUserApprovedThemeNumberStops, base: number): unknown[] {
  return [
    'interpolate',
    ['exponential', base],
    ['zoom'],
    ...stops.flatMap(([zoom, value]) => [zoom, value]),
  ];
}

function multipliedOpacity(
  value: MentorDemoUserApprovedThemeZoomValue,
  multiplier: number,
): number | unknown[] {
  if (typeof value === 'number') {
    return value * multiplier;
  }
  if (multiplier === 1) {
    return linear(value);
  }
  return linear(value.map(([zoom, stopValue]) => [zoom, stopValue * multiplier]));
}

function featureScaledLinear(
  stops: MentorDemoUserApprovedThemeNumberStops,
  factor: unknown[],
): unknown[] {
  return [
    'interpolate',
    ['linear'],
    ['zoom'],
    ...stops.flatMap(([zoom, value]) => [zoom, ['*', factor, value]]),
  ];
}

function geometryFilter(geometry: 'polygon' | 'line' | 'point'): unknown[] {
  return [
    '==',
    ['geometry-type'],
    geometry === 'polygon' ? 'Polygon' : geometry === 'line' ? 'LineString' : 'Point',
  ];
}

function sourceLayer(recipe: ThemeRecipe, preferred: string): string | null {
  return recipe.matchedSourceLayers.includes(preferred) ? preferred : null;
}

function recipeByRole(result: MappedTheme, semanticRole: ThemeRecipe['semanticRole']): ThemeRecipe {
  const recipe = result.operations.find(
    (operation): operation is ThemeRecipe =>
      operation.kind === 'theme-recipe' && operation.semanticRole === semanticRole,
  );

  if (recipe === undefined) {
    throw new Error(`Missing approved theme recipe: ${semanticRole}`);
  }

  return recipe;
}

function lineLayout(
  layout: { readonly cap: 'round'; readonly join: 'round' },
  withSortKey = false,
): Readonly<Record<string, unknown>> {
  return {
    'line-cap': layout.cap,
    'line-join': layout.join,
    ...(withSortKey ? { 'line-sort-key': ['coalesce', ['to-number', ['get', 'layer']], 0] } : {}),
  };
}

function roadStructureFilter(
  selector:
    | {
        readonly kind: 'equals';
        readonly property: 'brunnel';
        readonly value: 'tunnel' | 'bridge';
      }
    | {
        readonly kind: 'not-in';
        readonly property: 'brunnel';
        readonly values: readonly ['bridge', 'tunnel'];
      },
): unknown[] {
  if (selector.kind === 'equals') {
    return ['==', ['coalesce', ['get', selector.property], ''], selector.value];
  }
  return ['!', ['in', ['coalesce', ['get', selector.property], ''], ['literal', selector.values]]];
}

function appendRoadStructureLayers(
  layers: ProviderThemeLayer[],
  recipe: ThemeRecipe,
  structureId: 'tunnel' | 'ground' | 'bridge',
  roadPatternsReady: boolean,
): void {
  if (recipe.style.kind !== 'road-network') {
    throw new Error('Approved road recipe has the wrong style kind.');
  }
  const roadSourceLayer = sourceLayer(recipe, 'road');
  const structure = recipe.style.structures.find((candidate) => candidate.id === structureId);

  if (roadSourceLayer === null || structure === undefined) {
    throw new Error(`Approved road structure is missing: ${structureId}`);
  }

  for (const tier of recipe.style.tiers) {
    const baseId = `pinpop-theme-road-${structure.id}-${tier.id}`;
    const filter = [
      'all',
      geometryFilter('line'),
      ['in', ['get', 'class'], ['literal', tier.classes]],
      roadStructureFilter(structure.selector),
    ];
    const layout = lineLayout(recipe.style.lineLayout, true);

    layers.push(
      {
        id: `${baseId}-casing`,
        type: 'line',
        source: recipe.sourceId,
        'source-layer': roadSourceLayer,
        minzoom: tier.minZoom,
        filter,
        layout,
        paint: {
          'line-color': tier.casingColor,
          'line-opacity': multipliedOpacity(tier.casingOpacity, structure.opacity),
          'line-width': exponential(tier.casingWidthStops, recipe.style.widthInterpolationBase),
        },
      },
      {
        id: `${baseId}-surface`,
        type: 'line',
        source: recipe.sourceId,
        'source-layer': roadSourceLayer,
        minzoom: tier.minZoom,
        filter,
        layout,
        paint: {
          'line-color': tier.surfaceColor,
          'line-opacity': multipliedOpacity(tier.surfaceOpacity, structure.opacity),
          'line-width': exponential(tier.surfaceWidthStops, recipe.style.widthInterpolationBase),
        },
      },
    );

    if (structure.patterns && roadPatternsReady) {
      layers.push({
        id: `${baseId}-pattern`,
        type: 'line',
        source: recipe.sourceId,
        'source-layer': roadSourceLayer,
        minzoom: tier.patternMinZoom,
        filter,
        layout,
        paint: {
          'line-pattern': tier.patternAssetId,
          'line-opacity': multipliedOpacity(tier.patternOpacity, structure.opacity),
          'line-width': exponential(tier.surfaceWidthStops, recipe.style.widthInterpolationBase),
        },
      });
    }

    if (structure.highlights && tier.highlight !== null) {
      layers.push({
        id: `${baseId}-highlight`,
        type: 'line',
        source: recipe.sourceId,
        'source-layer': roadSourceLayer,
        minzoom: tier.minZoom,
        filter,
        layout,
        paint: {
          'line-color': tier.highlight.color,
          'line-opacity': linear(tier.highlight.opacityStops),
          'line-width': exponential(tier.highlight.widthStops, recipe.style.widthInterpolationBase),
          'line-blur': tier.highlight.blur,
        },
      });
    }
  }

  if (structureId !== 'ground' || !recipe.matchedSourceLayers.includes('pathway')) {
    return;
  }

  const pathway = recipe.style.pathway;
  const pathwayFilter = [
    'all',
    geometryFilter('line'),
    ['in', ['get', 'class'], ['literal', pathway.classes]],
    ['any', ['!', ['has', 'access']], ['!=', ['get', 'access'], pathway.filter.excludeAccess]],
    ['!', ['has', 'construction']],
    ['!', ['has', 'indoor']],
  ];
  const pathwayLayout = lineLayout(pathway.lineLayout, true);

  layers.push(
    {
      id: 'pinpop-theme-pathway-casing',
      type: 'line',
      source: recipe.sourceId,
      'source-layer': pathway.sourceLayer,
      minzoom: pathway.minZoom,
      filter: pathwayFilter,
      layout: pathwayLayout,
      paint: {
        'line-color': pathway.casingColor,
        'line-opacity': linear(pathway.casingOpacityStops),
        'line-width': exponential(pathway.casingWidthStops, recipe.style.widthInterpolationBase),
      },
    },
    {
      id: 'pinpop-theme-pathway-surface',
      type: 'line',
      source: recipe.sourceId,
      'source-layer': pathway.sourceLayer,
      minzoom: pathway.minZoom,
      filter: pathwayFilter,
      layout: pathwayLayout,
      paint: {
        'line-color': pathway.surfaceColor,
        'line-opacity': linear(pathway.surfaceOpacityStops),
        'line-width': exponential(pathway.surfaceWidthStops, recipe.style.widthInterpolationBase),
      },
    },
  );

  if (roadPatternsReady) {
    layers.push({
      id: 'pinpop-theme-pathway-pattern',
      type: 'line',
      source: recipe.sourceId,
      'source-layer': pathway.sourceLayer,
      minzoom: pathway.patternMinZoom,
      filter: pathwayFilter,
      layout: pathwayLayout,
      paint: {
        'line-pattern': pathway.patternAssetId,
        'line-opacity': linear(pathway.patternOpacityStops),
        'line-width': exponential(pathway.surfaceWidthStops, recipe.style.widthInterpolationBase),
      },
    });
  }
}

function appendBuildingLayers(layers: ProviderThemeLayer[], recipe: ThemeRecipe): void {
  if (recipe.style.kind !== 'building-footprint') {
    throw new Error('Approved building recipe has the wrong style kind.');
  }
  const buildingSourceLayer = sourceLayer(recipe, 'building');

  if (buildingSourceLayer === null) {
    throw new Error('Approved building source layer is missing.');
  }

  const filter = [
    'all',
    geometryFilter('polygon'),
    ['!=', ['get', 'underground'], true],
    ['>=', ['to-number', ['get', 'layer'], 0], recipe.style.filter.minimumLayer],
  ];

  layers.push(
    {
      id: 'pinpop-theme-building-shadow',
      type: 'fill',
      source: recipe.sourceId,
      'source-layer': buildingSourceLayer,
      minzoom: recipe.style.shadow.minZoom,
      filter,
      paint: {
        'fill-antialias': recipe.style.shadow.antialias,
        'fill-color': recipe.style.shadow.color,
        'fill-opacity': linear(recipe.style.shadow.opacityStops),
        'fill-translate': recipe.style.shadow.translate,
        'fill-translate-anchor': recipe.style.shadow.translateAnchor,
      },
    },
    {
      id: 'pinpop-theme-building-roof',
      type: 'fill',
      source: recipe.sourceId,
      'source-layer': buildingSourceLayer,
      minzoom: recipe.style.roof.minZoom,
      filter,
      paint: {
        'fill-antialias': recipe.style.roof.antialias,
        'fill-color': [
          'interpolate',
          ['linear'],
          ['zoom'],
          ...recipe.style.roof.colorStops.flatMap(([zoom, color]) => [zoom, color]),
        ],
        'fill-opacity': recipe.style.roof.opacity,
      },
    },
    {
      id: 'pinpop-theme-building-outline',
      type: 'line',
      source: recipe.sourceId,
      'source-layer': buildingSourceLayer,
      minzoom: recipe.style.outline.minZoom,
      filter,
      layout: lineLayout(recipe.style.outline.lineLayout),
      paint: {
        'line-color': recipe.style.outline.color,
        'line-opacity': linear(recipe.style.outline.opacityStops),
        'line-width': linear(recipe.style.outline.widthStops),
        'line-blur': recipe.style.outline.blur,
      },
    },
  );
}

interface TransitRouteLayerOptions {
  readonly idPrefix: 'railway' | 'subway';
  readonly sourceId: string;
  readonly sourceLayer?: 'subway';
  readonly filter: unknown[];
  readonly trackReady: boolean;
  readonly lineSortKey?: unknown[];
  readonly routeColor?: unknown[];
}

function appendTransitRouteLayers(
  layers: ProviderThemeLayer[],
  recipe: ThemeRecipe,
  options: TransitRouteLayerOptions,
): void {
  if (recipe.style.kind !== 'subway-route-pattern') {
    throw new Error('Approved subway recipe has the wrong style kind.');
  }
  const layout = {
    ...lineLayout(recipe.style.lineLayout),
    ...(options.lineSortKey === undefined ? {} : { 'line-sort-key': options.lineSortKey }),
  };
  const offsetIndex = [
    'coalesce',
    ['to-number', ['get', recipe.style.offset.property]],
    recipe.style.offset.fallback,
  ];
  const offset = featureScaledLinear(recipe.style.offset.stops, offsetIndex);
  const common = {
    type: 'line' as const,
    source: options.sourceId,
    ...(options.sourceLayer === undefined ? {} : { 'source-layer': options.sourceLayer }),
    minzoom: recipe.minZoom,
    filter: options.filter,
    layout,
  };

  layers.push(
    {
      id: `pinpop-theme-${options.idPrefix}-shadow`,
      ...common,
      paint: {
        'line-color': recipe.style.shadow.color,
        'line-opacity': linear(recipe.style.shadow.opacityStops),
        'line-width': linear(recipe.style.shadow.widthStops),
        'line-blur': recipe.style.shadow.blur,
        'line-translate': recipe.style.shadow.translate,
        'line-translate-anchor': recipe.style.shadow.translateAnchor,
        'line-offset': offset,
      },
    },
    {
      id: `pinpop-theme-${options.idPrefix}-casing`,
      ...common,
      paint: {
        'line-color': recipe.style.casing.color,
        'line-opacity': linear(recipe.style.casing.opacityStops),
        'line-width': linear(recipe.style.casing.widthStops),
        'line-offset': offset,
      },
    },
    {
      id: `pinpop-theme-${options.idPrefix}-route-color`,
      ...common,
      paint: {
        'line-color': options.routeColor ?? [
          'coalesce',
          ['get', recipe.style.routeColor.property],
          recipe.style.routeColor.fallback,
        ],
        'line-opacity': linear(recipe.style.routeColor.opacityStops),
        'line-width': linear(recipe.style.routeColor.widthStops),
        'line-offset': offset,
      },
    },
  );

  if (options.trackReady) {
    layers.push({
      id: `pinpop-theme-${options.idPrefix}-track`,
      ...common,
      minzoom: recipe.style.track.minZoom,
      paint: {
        'line-pattern': recipe.style.track.assetId,
        'line-opacity': linear(recipe.style.track.opacityStops),
        'line-width': linear(recipe.style.track.widthStops),
        'line-offset': offset,
      },
    });
  }
}

function appendUrbanRailwayLayers(
  layers: ProviderThemeLayer[],
  recipe: ThemeRecipe,
  presentation: MappedTheme['urbanRailwayPresentation'],
  trackReady: boolean,
): void {
  if (
    presentation.visualRecipeRole !== recipe.semanticRole ||
    presentation.order !== 'before-subway' ||
    presentation.revision !== 'kr-capital-urban-railway-route-relation-v2' ||
    presentation.source.id !== 'pinpop-urban-railway-routes-v2' ||
    presentation.source.type !== 'geojson'
  ) {
    throw new Error('Approved urban railway presentation is inconsistent.');
  }

  appendTransitRouteLayers(layers, recipe, {
    idPrefix: 'railway',
    sourceId: presentation.source.id,
    filter: [
      'all',
      geometryFilter(presentation.geometry),
      ['in', ['get', 'routeKey'], ['literal', presentation.routes.map((route) => route.routeKey)]],
    ],
    trackReady,
    lineSortKey: ['get', 'priority'],
    routeColor: ['get', 'colour'],
  });
}

function appendSubwayLayers(
  layers: ProviderThemeLayer[],
  recipe: ThemeRecipe,
  trackReady: boolean,
): void {
  if (recipe.style.kind !== 'subway-route-pattern') {
    throw new Error('Approved subway recipe has the wrong style kind.');
  }
  const subwaySourceLayer = sourceLayer(recipe, 'subway');

  if (subwaySourceLayer !== 'subway') {
    throw new Error('Approved subway source layer is missing.');
  }

  appendTransitRouteLayers(layers, recipe, {
    idPrefix: 'subway',
    sourceId: recipe.sourceId,
    sourceLayer: subwaySourceLayer,
    filter: [
      'all',
      geometryFilter('line'),
      ['any', ['==', ['get', 'main'], true], ['!', ['has', 'main']]],
      ['any', ['!', ['has', 'construction']], ['==', ['get', 'construction'], false]],
      [
        '!',
        [
          'in',
          ['coalesce', ['get', 'service'], ''],
          ['literal', recipe.style.filter.excludedServices],
        ],
      ],
    ],
    trackReady,
  });
}

function appendStationLayer(layers: ProviderThemeLayer[], recipe: ThemeRecipe): void {
  if (recipe.style.kind !== 'symbol-icon') {
    throw new Error('Approved station recipe has the wrong style kind.');
  }
  const stationSourceLayer = sourceLayer(recipe, 'poi_station');

  if (stationSourceLayer === null) {
    throw new Error('Approved station source layer is missing.');
  }

  const propertyFilters = Object.entries(recipe.style.propertyEquals).map(([property, value]) => [
    '==',
    ['get', property],
    value,
  ]);
  const textField = [
    'coalesce',
    ...recipe.style.label.field.properties.map((property) => ['get', property]),
    recipe.style.label.field.fallback,
  ];

  layers.push({
    id: 'pinpop-theme-subway-station',
    type: 'symbol',
    source: recipe.sourceId,
    'source-layer': stationSourceLayer,
    minzoom: recipe.minZoom,
    filter: ['all', geometryFilter('point'), ...propertyFilters],
    layout: {
      'symbol-placement': recipe.style.symbolPlacement,
      'symbol-sort-key': [
        'coalesce',
        ['to-number', ['get', recipe.style.sortKeyProperty]],
        recipe.style.sortKeyFallback,
      ],
      'icon-image': recipe.style.assetId,
      'icon-size': linear(recipe.style.sizeStops),
      'icon-anchor': recipe.style.anchor,
      'icon-padding': recipe.style.padding,
      'icon-allow-overlap': recipe.style.allowOverlap,
      'icon-ignore-placement': recipe.style.ignorePlacement,
      'icon-optional': recipe.style.iconOptional,
      'text-field': textField,
      'text-font': recipe.style.label.font,
      'text-size': linear(recipe.style.label.sizeStops),
      'text-anchor': recipe.style.label.anchor,
      'text-offset': recipe.style.label.offset,
      'text-max-width': recipe.style.label.maxWidth,
      'text-letter-spacing': recipe.style.label.letterSpacing,
      'text-padding': recipe.style.label.padding,
      'text-allow-overlap': recipe.style.label.allowOverlap,
      'text-ignore-placement': recipe.style.label.ignorePlacement,
      'text-optional': recipe.style.textOptional,
    },
    paint: {
      'icon-opacity': linear(recipe.style.opacityStops),
      'text-opacity': linear(recipe.style.label.opacityStops),
      'text-color': recipe.style.label.color,
      'text-halo-color': recipe.style.label.haloColor,
      'text-halo-width': recipe.style.label.haloWidth,
      'text-halo-blur': recipe.style.label.haloBlur,
    },
  });
}

/** Builds the base theme and optional labels from the validated runtime capability. */
export function createProviderThemeLayerPlan(
  result: MappedTheme,
  options: ProviderThemePlanOptions,
): ProviderThemeLayerPlan {
  const background = result.operations.find((operation) => operation.kind === 'background');

  if (background?.kind !== 'background') {
    throw new Error('Approved background operation is missing.');
  }

  const water = recipeByRole(result, 'water-area');
  const waterway = recipeByRole(result, 'waterway-line');
  const road = recipeByRole(result, 'road-network');
  const building = recipeByRole(result, 'building-area');
  const subway = recipeByRole(result, 'subway-route');
  const station = recipeByRole(result, 'subway-station');

  if (water.style.kind !== 'fill-pattern' || waterway.style.kind !== 'line') {
    throw new Error('Approved water recipes have the wrong style kind.');
  }

  const waterSourceLayer = sourceLayer(water, 'water');
  const waterwaySourceLayer = sourceLayer(waterway, 'waterway');

  if (waterSourceLayer === null || waterwaySourceLayer === null) {
    throw new Error('Approved water source layers are missing.');
  }

  const waterFilter = geometryFilter('polygon');
  const remainingThemeLayers: ProviderThemeLayer[] = [
    {
      id: 'pinpop-theme-background-base',
      type: 'background',
      paint: { 'background-color': background.color },
    },
    {
      id: 'pinpop-theme-background-pattern',
      type: 'background',
      minzoom: background.patternMinZoom,
      paint: {
        'background-pattern': background.patternAssetId,
        'background-opacity': linear(background.patternOpacityStops),
      },
    },
    {
      id: 'pinpop-theme-water-base',
      type: 'fill',
      source: water.sourceId,
      'source-layer': waterSourceLayer,
      minzoom: water.minZoom,
      filter: waterFilter,
      paint: { 'fill-color': water.style.color, 'fill-opacity': water.style.opacity },
    },
    {
      id: 'pinpop-theme-water-pattern',
      type: 'fill',
      source: water.sourceId,
      'source-layer': waterSourceLayer,
      minzoom: water.style.patternMinZoom,
      filter: waterFilter,
      paint: { 'fill-pattern': water.style.patternAssetId, 'fill-opacity': water.style.opacity },
    },
    {
      id: 'pinpop-theme-water-outline',
      type: 'line',
      source: water.sourceId,
      'source-layer': waterSourceLayer,
      minzoom: water.style.outline.minZoom,
      filter: waterFilter,
      layout: lineLayout(water.style.outline.lineLayout),
      paint: {
        'line-color': water.style.outline.color,
        'line-opacity': linear(water.style.outline.opacityStops),
        'line-width': linear(water.style.outline.widthStops),
        'line-blur': linear(water.style.outline.blurStops),
        'line-offset': linear(water.style.outline.offsetStops),
      },
    },
    {
      id: 'pinpop-theme-waterway',
      type: 'line',
      source: waterway.sourceId,
      'source-layer': waterwaySourceLayer,
      minzoom: waterway.minZoom,
      filter: geometryFilter('line'),
      layout: lineLayout(waterway.style.lineLayout),
      paint: {
        'line-color': waterway.style.color,
        'line-opacity': waterway.style.opacity,
        'line-width': linear(waterway.style.widthStops),
      },
    },
  ];

  appendRoadStructureLayers(remainingThemeLayers, road, 'tunnel', options.roadPatternsReady);
  appendBuildingLayers(remainingThemeLayers, building);
  appendRoadStructureLayers(remainingThemeLayers, road, 'ground', options.roadPatternsReady);
  appendRoadStructureLayers(remainingThemeLayers, road, 'bridge', options.roadPatternsReady);

  const supplementLayers: ProviderThemeLayer[] = [];
  appendUrbanRailwayLayers(
    supplementLayers,
    subway,
    result.urbanRailwayPresentation,
    options.subwayTrackPatternReady,
  );

  const subwayLayers: ProviderThemeLayer[] = [];
  appendSubwayLayers(subwayLayers, subway, options.subwayTrackPatternReady);
  appendStationLayer(subwayLayers, station);

  const supplementAnchorId = supplementLayers[0]?.id;
  if (supplementAnchorId === undefined) {
    throw new Error('Approved urban railway supplement anchor is missing.');
  }

  const layers = [...remainingThemeLayers, ...supplementLayers, ...subwayLayers];
  const placeLabels = createProviderPlaceLabelLayers(
    station.sourceId,
    options.labelSourceLayers ?? [],
  );
  // Keep the station above contextual labels; saved-place pins are added later.
  layers.splice(layers.length - 1, 0, ...placeLabels);

  return {
    layers,
    applicationGroups: [
      {
        kind: 'supplement-theme',
        applications: supplementLayers.map((layer) => ({ layer })),
      },
      {
        kind: 'subway-theme',
        applications: subwayLayers.map((layer) => ({ layer })),
      },
      {
        kind: 'remaining-theme',
        applications: remainingThemeLayers.map((layer) => ({
          layer,
          beforeId: supplementAnchorId,
        })),
      },
      ...(placeLabels.length === 0
        ? []
        : [
            {
              kind: 'place-labels' as const,
              applications: placeLabels.map((layer) => ({
                layer,
                beforeId: 'pinpop-theme-subway-station',
              })),
            },
          ]),
    ],
    diagnostics: {
      candidateId: result.candidateIdentity.candidateId,
      manifestDigest: result.candidateIdentity.manifestDigest,
      roadPatterns: options.roadPatternsReady
        ? result.roadPatterns.diagnostics.readyText
        : result.roadPatterns.diagnostics.fallbackText,
      subwayTrackPattern: options.subwayTrackPatternReady
        ? result.subwayTrackPattern.diagnostics.readyText
        : result.subwayTrackPattern.diagnostics.fallbackText,
    },
  };
}
