import type {
  MapVisualStyleDocument,
  MentorDemoRuntimeStyleThemeOperation,
  MentorDemoUrbanRailwayRuntimeStyleThemeResult,
  MentorDemoUserApprovedThemeNumberStops,
  MentorDemoUserApprovedThemeZoomValue,
} from '@pinpop/shared';

export interface NativeUserApprovedThemeLayer {
  readonly id: string;
  readonly type: 'background' | 'fill' | 'line' | 'symbol';
  readonly source?: string;
  readonly 'source-layer'?: string;
  readonly minzoom?: number;
  readonly filter?: unknown;
  readonly layout?: Readonly<Record<string, unknown>>;
  readonly paint?: Readonly<Record<string, unknown>>;
}

export interface NativeUserApprovedThemeLayerPlan {
  readonly layers: readonly NativeUserApprovedThemeLayer[];
  readonly diagnostics: {
    readonly candidateId: string;
    readonly manifestDigest: string;
    readonly roadPatterns: string;
    readonly subwayTrackPattern: string;
  };
}

export type NativeUserApprovedThemeStyleApplication =
  | {
      readonly kind: 'applied';
      readonly style: MapVisualStyleDocument;
      readonly plan: NativeUserApprovedThemeLayerPlan;
    }
  | {
      readonly kind: 'rejected';
      readonly reason: 'THEME_PLAN_FAILED' | 'THEME_APPLICATION_FAILED';
    };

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
  if (typeof value === 'number') return value * multiplier;
  if (multiplier === 1) return linear(value);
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

  if (recipe === undefined) throw new Error(`Missing approved theme recipe: ${semanticRole}`);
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
    | { readonly kind: 'equals'; readonly property: 'brunnel'; readonly value: 'tunnel' | 'bridge' }
    | {
        readonly kind: 'not-in';
        readonly property: 'brunnel';
        readonly values: readonly ['bridge', 'tunnel'];
      },
): unknown[] {
  return selector.kind === 'equals'
    ? ['==', ['coalesce', ['get', selector.property], ''], selector.value]
    : ['!', ['in', ['coalesce', ['get', selector.property], ''], ['literal', selector.values]]];
}

function appendRoadStructureLayers(
  layers: NativeUserApprovedThemeLayer[],
  recipe: ThemeRecipe,
  structureId: 'tunnel' | 'ground' | 'bridge',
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

    if (structure.patterns) {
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

  if (structureId !== 'ground' || !recipe.matchedSourceLayers.includes('pathway')) return;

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
    {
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
    },
  );
}

function appendBuildingLayers(layers: NativeUserApprovedThemeLayer[], recipe: ThemeRecipe): void {
  if (recipe.style.kind !== 'building-footprint') {
    throw new Error('Approved building recipe has the wrong style kind.');
  }

  const buildingSourceLayer = sourceLayer(recipe, 'building');
  if (buildingSourceLayer === null) throw new Error('Approved building source layer is missing.');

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
  readonly lineSortKey?: unknown[];
  readonly routeColor?: unknown[];
}

function appendTransitRouteLayers(
  layers: NativeUserApprovedThemeLayer[],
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
    {
      id: `pinpop-theme-${options.idPrefix}-track`,
      ...common,
      minzoom: recipe.style.track.minZoom,
      paint: {
        'line-pattern': recipe.style.track.assetId,
        'line-opacity': linear(recipe.style.track.opacityStops),
        'line-width': linear(recipe.style.track.widthStops),
        'line-offset': offset,
      },
    },
  );
}

function appendUrbanRailwayLayers(
  layers: NativeUserApprovedThemeLayer[],
  recipe: ThemeRecipe,
  presentation: MappedTheme['urbanRailwayPresentation'],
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
    lineSortKey: ['get', 'priority'],
    routeColor: ['get', 'colour'],
  });
}

function appendSubwayLayers(layers: NativeUserApprovedThemeLayer[], recipe: ThemeRecipe): void {
  if (recipe.style.kind !== 'subway-route-pattern') {
    throw new Error('Approved subway recipe has the wrong style kind.');
  }

  const subwaySourceLayer = sourceLayer(recipe, 'subway');
  if (subwaySourceLayer !== 'subway') throw new Error('Approved subway source layer is missing.');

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
  });
}

function appendStationLayer(layers: NativeUserApprovedThemeLayer[], recipe: ThemeRecipe): void {
  if (recipe.style.kind !== 'symbol-icon') {
    throw new Error('Approved station recipe has the wrong style kind.');
  }

  const stationSourceLayer = sourceLayer(recipe, 'poi_station');
  if (stationSourceLayer === null) throw new Error('Approved station source layer is missing.');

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

/** Builds Native MapLibre layers only from the validated Shared mapped result. */
export function createNativeUserApprovedThemeLayerPlan(
  result: MappedTheme,
): NativeUserApprovedThemeLayerPlan {
  const background = result.operations.find((operation) => operation.kind === 'background');
  if (background?.kind !== 'background') throw new Error('Approved background is missing.');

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
  const layers: NativeUserApprovedThemeLayer[] = [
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

  appendRoadStructureLayers(layers, road, 'tunnel');
  appendBuildingLayers(layers, building);
  appendRoadStructureLayers(layers, road, 'ground');
  appendRoadStructureLayers(layers, road, 'bridge');
  appendUrbanRailwayLayers(layers, subway, result.urbanRailwayPresentation);
  appendSubwayLayers(layers, subway);
  appendStationLayer(layers, station);

  return {
    layers: Object.freeze(layers),
    diagnostics: {
      candidateId: result.candidateIdentity.candidateId,
      manifestDigest: result.candidateIdentity.manifestDigest,
      roadPatterns: result.roadPatterns.diagnostics.readyText,
      subwayTrackPattern: result.subwayTrackPattern.diagnostics.readyText,
    },
  };
}

function isPlainRecord(value: unknown): value is Record<string, unknown> {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) return false;
  const prototype = Object.getPrototypeOf(value);
  return prototype === Object.prototype || prototype === null;
}

function clonePlainRecord(value: unknown): Record<string, unknown> | null {
  if (!isPlainRecord(value)) return null;
  const clone: Record<string, unknown> = {};

  for (const key of Object.keys(value)) {
    const descriptor = Object.getOwnPropertyDescriptor(value, key);
    if (descriptor === undefined || !descriptor.enumerable || !('value' in descriptor)) return null;
    Object.defineProperty(clone, key, {
      value: descriptor.value,
      enumerable: true,
      configurable: true,
      writable: true,
    });
  }

  return clone;
}

/**
 * Suppresses every mapper-accepted provider visual before appending the exact
 * approved layer plan. The input from JSON.parse remains untouched.
 */
export function applyNativeUserApprovedTheme(
  style: MapVisualStyleDocument,
  result: MappedTheme,
): NativeUserApprovedThemeStyleApplication {
  let plan: NativeUserApprovedThemeLayerPlan;

  try {
    plan = createNativeUserApprovedThemeLayerPlan(result);
  } catch {
    return { kind: 'rejected', reason: 'THEME_PLAN_FAILED' };
  }

  const providerSources = clonePlainRecord(style.sources);
  const supplement = result.urbanRailwayPresentation.source;

  if (
    providerSources === null ||
    Object.prototype.hasOwnProperty.call(providerSources, supplement.id)
  ) {
    return { kind: 'rejected', reason: 'THEME_APPLICATION_FAILED' };
  }

  providerSources[supplement.id] = {
    type: supplement.type,
    data: supplement.data,
    attribution: supplement.attribution,
    maxzoom: supplement.maxzoom,
    buffer: supplement.buffer,
    tolerance: supplement.tolerance,
    lineMetrics: supplement.lineMetrics,
    generateId: supplement.generateId,
  };

  const suppressionOperations = result.providerLayerSuppressions;
  const suppressionsByLayerId = new Map(
    suppressionOperations.map((operation) => [operation.layerId, operation]),
  );
  const providerLayerIds = new Set(style.layers.map((layer) => layer.id));
  const planLayerIds = new Set<string>();

  if (
    suppressionOperations.length !== style.layers.length ||
    suppressionsByLayerId.size !== style.layers.length ||
    suppressionOperations.some(
      (operation) =>
        operation.phase !== 'suppress-before-registry' ||
        operation.visibility !== 'none' ||
        !providerLayerIds.has(operation.layerId),
    )
  ) {
    return { kind: 'rejected', reason: 'THEME_APPLICATION_FAILED' };
  }

  for (const layer of plan.layers) {
    if (providerLayerIds.has(layer.id) || planLayerIds.has(layer.id)) {
      return { kind: 'rejected', reason: 'THEME_APPLICATION_FAILED' };
    }
    planLayerIds.add(layer.id);
  }

  const suppressedLayers: Record<string, unknown>[] = [];

  for (const layer of style.layers) {
    const clonedLayer = clonePlainRecord(layer);
    if (clonedLayer === null) {
      return { kind: 'rejected', reason: 'THEME_APPLICATION_FAILED' };
    }

    const layout = clonedLayer.layout === undefined ? {} : clonePlainRecord(clonedLayer.layout);
    if (layout === null) {
      return { kind: 'rejected', reason: 'THEME_APPLICATION_FAILED' };
    }

    layout.visibility = 'none';
    clonedLayer.layout = layout;
    suppressedLayers.push(clonedLayer);
  }

  const clonedStyle = clonePlainRecord(style);
  if (clonedStyle === null) {
    return { kind: 'rejected', reason: 'THEME_APPLICATION_FAILED' };
  }

  clonedStyle.sources = providerSources;
  clonedStyle.layers = [...suppressedLayers, ...plan.layers];

  return {
    kind: 'applied',
    style: clonedStyle as MapVisualStyleDocument,
    plan,
  };
}
