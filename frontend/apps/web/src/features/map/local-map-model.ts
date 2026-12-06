import {
  LOCAL_MAP_STYLE,
  MAP_RENDER_SCENARIOS,
  MAP_SEMANTIC_STYLE,
  MISSING_BUILDING_GEOMETRY_MESSAGE,
  MOCK_POI_BUILDING_RENDER_INPUTS,
  PINPOP_PROVISIONAL_MAP_THEME,
  SEOUL_MAP_VIEWPORT,
  resolvePoiBuildingFallback,
  type GeoJsonPosition,
  type MapRenderScenario,
  type PoiBuildingGeometry,
  type PoiBuildingRenderInput,
  type PoiCategory,
} from '@pinpop/shared';
import type {
  GeoJSONSource,
  Map as MapLibreMap,
  MapOptions,
  StyleSpecification,
} from 'maplibre-gl';

export const WEB_MAP_SOURCE_ID = 'pinpop-local-poi-buildings';
export const WEB_MAP_FILL_LAYER_ID = 'pinpop-local-poi-fill';
export const WEB_MAP_OUTLINE_LAYER_ID = 'pinpop-local-poi-outline';

const WEB_MAP_CAPABILITIES = {
  supportsBuildingFootprints: true,
} as const;

export interface WebMapFootprintFeature {
  readonly type: 'Feature';
  readonly id: string;
  readonly properties: {
    readonly id: string;
    readonly name: string;
    readonly category: PoiCategory;
  };
  readonly geometry: PoiBuildingGeometry;
}

export interface WebMapFeatureCollection {
  readonly type: 'FeatureCollection';
  readonly features: readonly WebMapFootprintFeature[];
}

export interface WebMapMarker {
  readonly id: string;
  readonly name: string;
  readonly category: PoiCategory;
  readonly anchor: GeoJsonPosition;
  readonly message: typeof MISSING_BUILDING_GEOMETRY_MESSAGE;
}

export interface WebMapMarkerThemeRoles {
  readonly markerSurface: string;
  readonly markerContent: string;
  readonly markerOutline: string;
}

export interface WebMapMarkerVisualStyle {
  readonly background: string;
  readonly pointerBackground: string;
  readonly content: string;
  readonly outline: string;
}

export function createWebMapMarkerVisualStyle(
  roles: WebMapMarkerThemeRoles,
): WebMapMarkerVisualStyle {
  return {
    background: roles.markerSurface,
    pointerBackground: roles.markerSurface,
    content: roles.markerContent,
    outline: roles.markerOutline,
  };
}

export const WEB_MAP_MARKER_VISUAL_STYLE = createWebMapMarkerVisualStyle(
  PINPOP_PROVISIONAL_MAP_THEME.overlay,
);

export type WebMapPresentationStatus = 'ready' | 'loading' | 'empty' | 'error' | 'fallback';

export interface WebMapPresentation {
  readonly scenario: Exclude<MapRenderScenario, 'retry'>;
  readonly status: WebMapPresentationStatus;
  readonly title: string;
  readonly message: string;
  readonly footprints: WebMapFeatureCollection;
  readonly markers: readonly WebMapMarker[];
}

export interface WebMapScenarioState {
  readonly scenario: Exclude<MapRenderScenario, 'retry'>;
  readonly rendererRevision: number;
}

export interface WebMapScenarioOption {
  readonly id: MapRenderScenario;
  readonly label: string;
  readonly description: string;
}

const WEB_MAP_RENDERER_ERROR_DETAIL_LIMIT = 240;

const SCENARIO_COPY: Record<MapRenderScenario, Omit<WebMapScenarioOption, 'id'>> = {
  ready: {
    label: '준비 완료',
    description: '세 개의 건물 영역을 표시합니다.',
  },
  loading: {
    label: '로딩',
    description: '로컬 렌더러 준비 상태를 재현합니다.',
  },
  empty: {
    label: '빈 상태',
    description: '표시할 POI가 없는 상태입니다.',
  },
  error: {
    label: '오류',
    description: '로컬 렌더러 오류와 재시도를 확인합니다.',
  },
  retry: {
    label: '재시도',
    description: '렌더러를 초기화하고 준비 상태로 복귀합니다.',
  },
  'geometry-missing': {
    label: '건물 영역 없음',
    description: '좌표 마커와 fallback 안내를 표시합니다.',
  },
  'anchor-missing': {
    label: '좌표 없음',
    description: '표시 가능한 좌표가 없는 상태입니다.',
  },
};

export const WEB_MAP_SCENARIO_OPTIONS: readonly WebMapScenarioOption[] = MAP_RENDER_SCENARIOS.map(
  (id) => ({
    id,
    ...SCENARIO_COPY[id],
  }),
);

export const INITIAL_WEB_MAP_SCENARIO_STATE: WebMapScenarioState = {
  scenario: 'ready',
  rendererRevision: 0,
};

function emptyFeatureCollection(): WebMapFeatureCollection {
  return {
    type: 'FeatureCollection',
    features: [],
  };
}

function buildRenderableData(inputs: readonly PoiBuildingRenderInput[]): {
  readonly footprints: WebMapFeatureCollection;
  readonly markers: readonly WebMapMarker[];
  readonly missingAnchorCount: number;
} {
  const features: WebMapFootprintFeature[] = [];
  const markers: WebMapMarker[] = [];
  let missingAnchorCount = 0;

  for (const input of inputs) {
    const result = resolvePoiBuildingFallback(input, WEB_MAP_CAPABILITIES);

    if (result.kind === 'footprint') {
      features.push({
        type: 'Feature',
        id: input.id,
        properties: {
          id: input.id,
          name: input.name,
          category: input.category,
        },
        geometry: result.geometry,
      });
      continue;
    }

    if (result.kind === 'marker') {
      markers.push({
        id: input.id,
        name: input.name,
        category: input.category,
        anchor: result.anchor,
        message: result.message,
      });
      continue;
    }

    missingAnchorCount += 1;
  }

  return {
    footprints: {
      type: 'FeatureCollection',
      features,
    },
    markers,
    missingAnchorCount,
  };
}

function fixtureAt(index: number): PoiBuildingRenderInput {
  const fixture = MOCK_POI_BUILDING_RENDER_INPUTS[index];

  if (fixture == null) {
    throw new Error(`Missing canonical map fixture at index ${index}`);
  }

  return fixture;
}

export function createWebMapPresentation(
  scenario: Exclude<MapRenderScenario, 'retry'>,
): WebMapPresentation {
  if (scenario === 'ready') {
    const data = buildRenderableData(MOCK_POI_BUILDING_RENDER_INPUTS);

    return {
      scenario,
      status: 'ready',
      title: '로컬 지도 준비 완료',
      message: 'Synthetic POI 건물 3개를 inline GeoJSON으로 표시 중입니다.',
      footprints: data.footprints,
      markers: data.markers,
    };
  }

  if (scenario === 'geometry-missing') {
    const fixture = fixtureAt(0);
    const data = buildRenderableData([{ ...fixture, geometry: null }]);

    return {
      scenario,
      status: 'fallback',
      title: '건물 영역 fallback',
      message: MISSING_BUILDING_GEOMETRY_MESSAGE,
      footprints: data.footprints,
      markers: data.markers,
    };
  }

  if (scenario === 'anchor-missing') {
    const fixture = fixtureAt(0);
    const data = buildRenderableData([{ ...fixture, anchor: null }]);

    return {
      scenario,
      status: 'empty',
      title: '표시 가능한 좌표 없음',
      message:
        data.missingAnchorCount === 1
          ? 'POI anchor가 없어 지도에 표시하지 않았습니다.'
          : '표시할 수 있는 POI가 없습니다.',
      footprints: data.footprints,
      markers: data.markers,
    };
  }

  if (scenario === 'loading') {
    return {
      scenario,
      status: 'loading',
      title: '로컬 지도 준비 중',
      message: 'Repository-owned style과 fixture를 불러오고 있습니다.',
      footprints: emptyFeatureCollection(),
      markers: [],
    };
  }

  if (scenario === 'error') {
    return {
      scenario,
      status: 'error',
      title: '로컬 렌더러 오류',
      message: '렌더러를 초기화한 뒤 다시 시도할 수 있습니다.',
      footprints: emptyFeatureCollection(),
      markers: [],
    };
  }

  return {
    scenario,
    status: 'empty',
    title: '표시할 POI 없음',
    message: '현재 local validation scenario에는 표시할 POI가 없습니다.',
    footprints: emptyFeatureCollection(),
    markers: [],
  };
}

export function createWebMapRendererErrorPresentation(rendererError: string): WebMapPresentation {
  const presentation = createWebMapPresentation('error');
  const normalizedError = rendererError.replace(/\s+/g, ' ').trim();

  if (normalizedError.length === 0) {
    return presentation;
  }

  const boundedError =
    normalizedError.length > WEB_MAP_RENDERER_ERROR_DETAIL_LIMIT
      ? `${normalizedError.slice(0, WEB_MAP_RENDERER_ERROR_DETAIL_LIMIT - 1)}…`
      : normalizedError;

  return {
    ...presentation,
    message: `${presentation.message} 오류 세부 정보: ${boundedError}`,
  };
}

export function isWebMapScenarioDisabled(
  rendererError: string | null,
  scenario: MapRenderScenario,
): boolean {
  return rendererError != null && scenario !== 'retry';
}

export function transitionWebMapScenario(
  state: WebMapScenarioState,
  nextScenario: MapRenderScenario,
): WebMapScenarioState {
  if (nextScenario === 'retry') {
    return {
      scenario: 'ready',
      rendererRevision: state.rendererRevision + 1,
    };
  }

  return {
    ...state,
    scenario: nextScenario,
  };
}

/**
 * `remoteStyleUrl` is supplied only after a valid MapTiler provider
 * resolution; every other path keeps the repository-owned local style, so no
 * configuration can reach the renderer with a provider URL by accident.
 */
export function createWebMapOptions(
  container: HTMLElement,
  remoteStyleUrl?: string | null,
): MapOptions {
  return {
    container,
    style: remoteStyleUrl ?? (LOCAL_MAP_STYLE as StyleSpecification),
    center: SEOUL_MAP_VIEWPORT.center,
    zoom: SEOUL_MAP_VIEWPORT.zoom,
    bearing: SEOUL_MAP_VIEWPORT.bearing,
    pitch: SEOUL_MAP_VIEWPORT.pitch,
    attributionControl: false,
    dragRotate: false,
    pitchWithRotate: false,
    touchPitch: false,
    renderWorldCopies: false,
  };
}

export const WEB_MAP_LAYER_PAINT = {
  fill: {
    'fill-color': MAP_SEMANTIC_STYLE.selectedFootprintFill,
    'fill-opacity': 1,
  },
  outline: {
    'line-color': MAP_SEMANTIC_STYLE.selectedFootprintOutline,
    'line-width': 3,
  },
} as const;

type WebMapSourceHost = Pick<MapLibreMap, 'getSource'>;
type WebMapMutationRunner = (operation: () => void) => boolean;

const runImmediateWebMapMutation: WebMapMutationRunner = (operation) => {
  operation();
  return true;
};

export function syncWebMapFootprints(
  map: WebMapSourceHost,
  presentation: WebMapPresentation,
  runMutation: WebMapMutationRunner = runImmediateWebMapMutation,
): boolean {
  let source: GeoJSONSource | undefined;

  if (
    !runMutation(() => {
      source = map.getSource(WEB_MAP_SOURCE_ID) as GeoJSONSource | undefined;
    })
  ) {
    return false;
  }

  if (source == null) {
    return false;
  }

  const currentSource = source;
  return runMutation(() => currentSource.setData(presentation.footprints));
}
