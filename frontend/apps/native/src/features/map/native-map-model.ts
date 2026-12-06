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
  type MapVisualStyleDocument,
  type PoiBuildingGeometry,
  type PoiBuildingRenderInput,
  type PoiCategory,
} from '@pinpop/shared';
import type {
  InitialViewState,
  MapProps,
  StyleSpecification,
} from '@maplibre/maplibre-react-native';

export const NATIVE_MAP_SOURCE_ID = 'pinpop-local-poi-buildings';
export const NATIVE_MAP_FILL_LAYER_ID = 'pinpop-local-poi-fill';
export const NATIVE_MAP_OUTLINE_LAYER_ID = 'pinpop-local-poi-outline';

const NATIVE_MAP_CAPABILITIES = {
  supportsBuildingFootprints: true,
} as const;

export interface NativeMapFootprintFeature {
  readonly type: 'Feature';
  readonly id: string;
  readonly properties: {
    readonly id: string;
    readonly name: string;
    readonly category: PoiCategory;
  };
  readonly geometry: PoiBuildingGeometry;
}

export interface NativeMapFeatureCollection {
  readonly type: 'FeatureCollection';
  readonly features: readonly NativeMapFootprintFeature[];
}

export interface NativeMapMarker {
  readonly id: string;
  readonly name: string;
  readonly category: PoiCategory;
  readonly anchor: GeoJsonPosition;
  readonly message: typeof MISSING_BUILDING_GEOMETRY_MESSAGE;
}

export interface NativeMapMarkerThemeRoles {
  readonly markerSurface: string;
  readonly markerContent: string;
  readonly markerOutline: string;
}

export type NativeMapPresentationStatus = 'ready' | 'loading' | 'empty' | 'error' | 'fallback';

export interface NativeMapPresentation {
  readonly scenario: Exclude<MapRenderScenario, 'retry'>;
  readonly status: NativeMapPresentationStatus;
  readonly title: string;
  readonly message: string;
  readonly footprints: NativeMapFeatureCollection;
  readonly markers: readonly NativeMapMarker[];
}

export interface NativeMapScenarioState {
  readonly scenario: Exclude<MapRenderScenario, 'retry'>;
  readonly rendererRevision: number;
}

export interface NativeMapScenarioOption {
  readonly id: MapRenderScenario;
  readonly label: string;
  readonly description: string;
}

const NATIVE_MAP_RENDERER_ERROR_DETAIL_LIMIT = 240;

const SCENARIO_COPY: Record<MapRenderScenario, Omit<NativeMapScenarioOption, 'id'>> = {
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

export const NATIVE_MAP_SCENARIO_OPTIONS: readonly NativeMapScenarioOption[] =
  MAP_RENDER_SCENARIOS.map((id) => ({
    id,
    ...SCENARIO_COPY[id],
  }));

export const INITIAL_NATIVE_MAP_SCENARIO_STATE: NativeMapScenarioState = {
  scenario: 'ready',
  rendererRevision: 0,
};

function emptyFeatureCollection(): NativeMapFeatureCollection {
  return {
    type: 'FeatureCollection',
    features: [],
  };
}

function buildRenderableData(inputs: readonly PoiBuildingRenderInput[]): {
  readonly footprints: NativeMapFeatureCollection;
  readonly markers: readonly NativeMapMarker[];
  readonly missingAnchorCount: number;
} {
  const features: NativeMapFootprintFeature[] = [];
  const markers: NativeMapMarker[] = [];
  let missingAnchorCount = 0;

  for (const input of inputs) {
    const result = resolvePoiBuildingFallback(input, NATIVE_MAP_CAPABILITIES);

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

export function createNativeMapPresentation(
  scenario: Exclude<MapRenderScenario, 'retry'>,
): NativeMapPresentation {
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

export function createNativeMapRendererErrorPresentation(
  rendererError: string,
): NativeMapPresentation {
  const presentation = createNativeMapPresentation('error');
  const normalizedError = rendererError.replace(/\s+/g, ' ').trim();

  if (normalizedError.length === 0) {
    return presentation;
  }

  const boundedError =
    normalizedError.length > NATIVE_MAP_RENDERER_ERROR_DETAIL_LIMIT
      ? `${normalizedError.slice(0, NATIVE_MAP_RENDERER_ERROR_DETAIL_LIMIT - 1)}…`
      : normalizedError;

  return {
    ...presentation,
    message: `${presentation.message} 오류 세부 정보: ${boundedError}`,
  };
}

export function isNativeMapScenarioDisabled(
  rendererError: string | null,
  scenario: MapRenderScenario,
): boolean {
  return rendererError != null && scenario !== 'retry';
}

export function transitionNativeMapScenario(
  state: NativeMapScenarioState,
  nextScenario: MapRenderScenario,
): NativeMapScenarioState {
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

export type NativeMapViewBaseProps = Pick<
  MapProps,
  | 'androidView'
  | 'mapStyle'
  | 'dragPan'
  | 'touchZoom'
  | 'touchRotate'
  | 'touchPitch'
  | 'attribution'
  | 'logo'
  | 'compass'
>;

/**
 * `remoteStyle` is non-null only after the app-owned request, Shared patch and
 * direct-resource guard all pass. The cast changes only the TypeScript view:
 * the exact guard-approved object reference is handed to the renderer.
 */
export function createNativeMapViewProps(
  remoteStyle: MapVisualStyleDocument | null = null,
): NativeMapViewBaseProps {
  return {
    // Compose the Android map with animated sheets and full-screen detail views.
    // A separate SurfaceView can paint over those React Native siblings.
    androidView: 'texture',
    mapStyle:
      remoteStyle == null
        ? (LOCAL_MAP_STYLE as StyleSpecification)
        : (remoteStyle as unknown as StyleSpecification),
    dragPan: true,
    touchZoom: true,
    touchRotate: false,
    touchPitch: false,
    attribution: false,
    logo: false,
    compass: false,
  };
}

export function createNativeMapInitialViewState(): InitialViewState {
  return {
    center: SEOUL_MAP_VIEWPORT.center,
    zoom: SEOUL_MAP_VIEWPORT.zoom,
    bearing: SEOUL_MAP_VIEWPORT.bearing,
    pitch: SEOUL_MAP_VIEWPORT.pitch,
  };
}

export const NATIVE_MAP_LAYER_PAINT = {
  fill: {
    'fill-color': MAP_SEMANTIC_STYLE.selectedFootprintFill,
    'fill-opacity': 1,
  },
  outline: {
    'line-color': MAP_SEMANTIC_STYLE.selectedFootprintOutline,
    'line-width': 3,
  },
} as const;

/**
 * Property-level marker role seam. Tests can pass distinct sentinel roles so
 * equal production literals for content/outline cannot hide a crossed binding.
 */
export function createNativeMapMarkerStyles(roles: NativeMapMarkerThemeRoles) {
  return {
    badge: {
      backgroundColor: roles.markerSurface,
      borderColor: roles.markerOutline,
    },
    content: {
      color: roles.markerContent,
    },
    pointer: {
      backgroundColor: roles.markerSurface,
    },
  } as const;
}

export const NATIVE_MAP_MARKER_STYLES = createNativeMapMarkerStyles(
  PINPOP_PROVISIONAL_MAP_THEME.overlay,
);
