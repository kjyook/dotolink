import {
  MENTOR_DEMO_MAP_OVERLAY_PLACEMENT,
  mapMentorDemoUrbanRailwayRuntimeStyleTheme,
  type MapOverlayPlacement,
  type MapThemeCompatibilityReason,
  type MentorDemoUrbanRailwayRuntimeStyleThemeResult,
  type MentorDemoUserApprovedThemeCandidate,
} from '@pinpop/shared';
import type { Map as MapLibreMap } from 'maplibre-gl';

import {
  createWebMapLibreRuntimeStyleInput,
  type WebMapLibreRuntimeStyleMap,
} from './maplibre-runtime-style-capabilities';
import type { WebProviderRendererFailure } from './provider-map-model';
import {
  createProviderThemeLayerPlan,
  type ProviderThemeLayer,
  type ProviderThemeLayerApplication,
  type ProviderThemeLayerPlan,
} from './provider-theme-plan';
import { SAVED_PLACE_MARKER_ASSET, SAVED_PLACE_MARKER_ASSETS } from './saved-place-marker-asset';
import {
  selectWebV3CartographyAssets,
  type WebV3CartographyAssetRegistryEntry,
} from './web-v3-cartography-assets';

type ProviderRendererImage = Awaited<ReturnType<MapLibreMap['loadImage']>>['data'];

export interface ProviderRendererMap extends WebMapLibreRuntimeStyleMap {
  on(type: 'load' | 'error', listener: () => void): unknown;
  hasImage(id: string): boolean;
  loadImage(url: string): Promise<{ readonly data: ProviderRendererImage }>;
  addImage(
    id: string,
    image: ProviderRendererImage,
    options?: { readonly pixelRatio?: number },
  ): unknown;
  removeImage(id: string): void;
  setLayoutProperty(layerId: string, property: string, value: unknown): unknown;
  addSource(id: string, source: Parameters<MapLibreMap['addSource']>[1]): unknown;
  removeSource(id: string): void;
  addLayer(layer: Parameters<MapLibreMap['addLayer']>[0], beforeId?: string): unknown;
  removeLayer(layerId: string): void;
  getLayer(layerId: string): unknown;
  remove(): void;
}

export interface ProviderRendererActivation {
  readonly favorite: MentorDemoUserApprovedThemeCandidate['favorite'];
  readonly favoritePlacement: MapOverlayPlacement['favorite'];
  readonly favoriteAsset: WebV3CartographyAssetRegistryEntry;
  readonly theme: ProviderThemeLayerPlan['diagnostics'];
}

export type ProviderOverlayMutationRunner = (operation: () => void) => boolean;

export interface ProviderRendererHandlers {
  /**
   * Registers the PinPop-owned GeoJSON overlay after the approved base plan.
   * Every MapLibre operation must use the supplied runner and stop when it returns false.
   */
  readonly onStyleLoaded: (
    activation: ProviderRendererActivation,
    runOverlayMutation: ProviderOverlayMutationRunner,
  ) => void;
  /** Reveals cartography only after base plan and overlay both succeed. */
  readonly onProviderReveal: () => void;
  readonly onProviderReady: () => void;
  readonly onProviderFailure: (
    reason: WebProviderRendererFailure,
    compatibilityReason?: MapThemeCompatibilityReason,
  ) => void;
}

export interface ProviderRendererHandle {
  /** Runs one post-ready overlay operation inside the current terminal boundary. */
  readonly runOverlayMutation: ProviderOverlayMutationRunner;
  readonly dispose: () => void;
}

class ImageRegistryCollision extends Error {}

class ProviderCompatibilityFailure extends Error {
  constructor(readonly reason: MapThemeCompatibilityReason) {
    super('Provider compatibility operation failed.');
  }
}

type MappedUrbanRailwayTheme = Extract<
  MentorDemoUrbanRailwayRuntimeStyleThemeResult,
  { readonly kind: 'mapped' }
>;

function assetsWithRoles(
  entries: readonly WebV3CartographyAssetRegistryEntry[],
  roles: readonly WebV3CartographyAssetRegistryEntry['role'][],
): WebV3CartographyAssetRegistryEntry[] {
  return roles.map((role) => {
    const entry = entries.find((candidate) => candidate.role === role);
    if (entry === undefined) {
      throw new Error(`Missing approved Web asset role: ${role}`);
    }
    return entry;
  });
}

/**
 * Owns provider activation from the validated Shared mapping through reveal.
 * The map remains hidden while provider visuals are suppressed, same-origin
 * assets are registered, the exact layer plan is installed and the PinPop
 * overlay is attached. Any core failure cleans the attempt before local fallback.
 */
export function attachProviderRenderer(
  map: ProviderRendererMap,
  handlers: ProviderRendererHandlers,
  getMapLibreVersion: unknown,
): ProviderRendererHandle {
  let styleLoaded = false;
  let activationStarted = false;
  let activationGeneration = 0;
  let readyGeneration: number | null = null;
  let terminal = false;
  let disposed = false;
  let removed = false;
  let compatibilityEvaluationActive = false;
  let compatibilityRendererFailurePending = false;
  let activeSynchronousFailureReason: MapThemeCompatibilityReason | undefined;
  let optionalImageRegistrationErrorCapture: (() => void) | null = null;
  const registeredAssetIds = new Set<string>();
  const registeredLayerIds: string[] = [];
  let registeredSourceId: string | null = null;

  function removeRegisteredLayers(): void {
    for (const layerId of [...registeredLayerIds].reverse()) {
      try {
        map.removeLayer(layerId);
      } catch {
        // Map removal follows immediately; raw renderer causes stay internal.
      }
    }
    registeredLayerIds.length = 0;
  }

  function removeRegisteredAssets(): void {
    for (const assetId of [...registeredAssetIds].reverse()) {
      try {
        map.removeImage(assetId);
      } catch {
        // Map removal follows immediately; raw renderer causes stay internal.
      }
    }
    registeredAssetIds.clear();
  }

  function removeRegisteredSource(): void {
    if (registeredSourceId === null) return;
    const sourceId = registeredSourceId;
    registeredSourceId = null;
    try {
      map.removeSource(sourceId);
    } catch {
      // Map removal follows immediately; raw renderer causes stay internal.
    }
  }

  function removeMap(): void {
    if (removed) return;
    removed = true;
    removeRegisteredLayers();
    removeRegisteredSource();
    removeRegisteredAssets();
    map.remove();
  }

  function isCurrentActivation(generation: number): boolean {
    return !disposed && !terminal && generation === activationGeneration;
  }

  function reportFailure(
    reason: WebProviderRendererFailure,
    compatibilityReason?: MapThemeCompatibilityReason,
  ): void {
    if (disposed || terminal) return;
    terminal = true;
    readyGeneration = null;
    activationGeneration += 1;
    try {
      removeMap();
    } catch {
      // The generic fallback still has to advance if MapLibre cleanup throws.
    }
    handlers.onProviderFailure(reason, compatibilityReason);
  }

  function runSynchronousCompatibilityOperation<T>(
    reason: MapThemeCompatibilityReason,
    operation: () => T,
  ): T {
    const previousReason = activeSynchronousFailureReason;
    activeSynchronousFailureReason = reason;
    try {
      return operation();
    } catch {
      throw new ProviderCompatibilityFailure(reason);
    } finally {
      activeSynchronousFailureReason = previousReason;
    }
  }

  function addOptionalImage(
    entry: WebV3CartographyAssetRegistryEntry,
    image: ProviderRendererImage,
  ): boolean {
    let errorEventEmitted = false;
    const previousCapture = optionalImageRegistrationErrorCapture;
    optionalImageRegistrationErrorCapture = () => {
      errorEventEmitted = true;
    };
    try {
      runSynchronousCompatibilityOperation('THEME_APPLICATION_FAILED', () =>
        map.addImage(entry.logicalId, image, { pixelRatio: entry.pixelRatio }),
      );
    } finally {
      optionalImageRegistrationErrorCapture = previousCapture;
    }

    if (!errorEventEmitted) return true;

    // MapLibre 5.24 can report an invalid image synchronously through `error`
    // without throwing. A missing image is the optional-group failure; an image
    // that appeared despite the event is an unsafe registry state.
    if (
      runSynchronousCompatibilityOperation('IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE', () =>
        map.hasImage(entry.logicalId),
      )
    ) {
      throw new ImageRegistryCollision();
    }
    return false;
  }

  function runCurrentOverlayMutation(generation: number, operation: () => void): boolean {
    if (!isCurrentActivation(generation)) return false;

    try {
      runSynchronousCompatibilityOperation('THEME_APPLICATION_FAILED', operation);
    } catch {
      reportFailure('RENDERER_FAILURE', 'THEME_APPLICATION_FAILED');
      return false;
    }

    return isCurrentActivation(generation);
  }

  function assertImagesAbsent(imageIds: readonly string[]): void {
    let collision = false;

    for (const imageId of imageIds) {
      try {
        if (
          runSynchronousCompatibilityOperation('IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE', () =>
            map.hasImage(imageId),
          )
        ) {
          collision = true;
        }
      } catch {
        throw new ImageRegistryCollision();
      }
    }

    if (collision) throw new ImageRegistryCollision();
  }

  function preflightActiveImageRegistry(
    activeImageIds: readonly string[],
    entries: readonly WebV3CartographyAssetRegistryEntry[],
  ): void {
    const entryIds = entries.map((entry) => entry.logicalId);

    if (
      new Set(activeImageIds).size !== activeImageIds.length ||
      new Set(entryIds).size !== entryIds.length ||
      activeImageIds.length !== entryIds.length ||
      activeImageIds.some((imageId) => !entryIds.includes(imageId))
    ) {
      throw new ImageRegistryCollision();
    }

    assertImagesAbsent(activeImageIds);
  }

  async function registerRequiredAssets(
    entries: readonly WebV3CartographyAssetRegistryEntry[],
    generation: number,
  ): Promise<boolean> {
    assertImagesAbsent(entries.map((entry) => entry.logicalId));
    if (!isCurrentActivation(generation)) return false;

    const loaded = await Promise.all(
      entries.map(async (entry) => ({ entry, image: (await map.loadImage(entry.url)).data })),
    );

    if (!isCurrentActivation(generation)) return false;

    for (const { entry, image } of loaded) {
      if (!isCurrentActivation(generation)) return false;
      assertImagesAbsent([entry.logicalId]);
      if (!isCurrentActivation(generation)) return false;
      let attempted = false;
      try {
        attempted = true;
        runSynchronousCompatibilityOperation('THEME_APPLICATION_FAILED', () =>
          map.addImage(entry.logicalId, image, { pixelRatio: entry.pixelRatio }),
        );
        if (!isCurrentActivation(generation)) return false;
        registeredAssetIds.add(entry.logicalId);
      } catch (error) {
        try {
          if (
            attempted &&
            runSynchronousCompatibilityOperation('IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE', () =>
              map.hasImage(entry.logicalId),
            )
          ) {
            runSynchronousCompatibilityOperation('IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE', () =>
              map.removeImage(entry.logicalId),
            );
          }
        } catch {
          throw new ImageRegistryCollision();
        }
        throw error;
      }
    }
    return true;
  }

  async function registerOptionalGroup(
    entries: readonly WebV3CartographyAssetRegistryEntry[],
    generation: number,
  ): Promise<boolean> {
    assertImagesAbsent(entries.map((entry) => entry.logicalId));
    if (!isCurrentActivation(generation)) return false;

    const groupRegistered: string[] = [];
    const attemptedAdds = new Set<string>();
    try {
      const loaded = await Promise.all(
        entries.map(async (entry) => ({ entry, image: (await map.loadImage(entry.url)).data })),
      );

      if (!isCurrentActivation(generation)) return false;
      assertImagesAbsent(entries.map((entry) => entry.logicalId));
      if (!isCurrentActivation(generation)) return false;

      for (const { entry, image } of loaded) {
        if (!isCurrentActivation(generation)) return false;
        assertImagesAbsent([entry.logicalId]);
        if (!isCurrentActivation(generation)) return false;
        attemptedAdds.add(entry.logicalId);
        if (!addOptionalImage(entry, image)) {
          throw new ProviderCompatibilityFailure('THEME_APPLICATION_FAILED');
        }
        if (!isCurrentActivation(generation)) return false;
        registeredAssetIds.add(entry.logicalId);
        groupRegistered.push(entry.logicalId);
      }
      return true;
    } catch (error) {
      let registryUnsafe = error instanceof ImageRegistryCollision;

      for (const entry of [...entries].reverse()) {
        if (!attemptedAdds.has(entry.logicalId)) continue;
        try {
          if (
            runSynchronousCompatibilityOperation('IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE', () =>
              map.hasImage(entry.logicalId),
            )
          ) {
            runSynchronousCompatibilityOperation('IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE', () =>
              map.removeImage(entry.logicalId),
            );
          }
        } catch {
          registryUnsafe = true;
        }
        registeredAssetIds.delete(entry.logicalId);
      }
      for (const assetId of groupRegistered) registeredAssetIds.delete(assetId);
      if (registryUnsafe) throw new ImageRegistryCollision();
      return false;
    }
  }

  function suppressProviderVisuals(
    suppressions: Extract<
      MentorDemoUrbanRailwayRuntimeStyleThemeResult,
      { readonly kind: 'mapped' }
    >['providerLayerSuppressions'],
    generation: number,
  ): boolean {
    for (const suppression of suppressions) {
      if (!isCurrentActivation(generation)) return false;
      runSynchronousCompatibilityOperation('THEME_APPLICATION_FAILED', () =>
        map.setLayoutProperty(suppression.layerId, 'visibility', suppression.visibility),
      );
      if (!isCurrentActivation(generation)) return false;
    }
    return true;
  }

  function preflightThemeMutationTargets(
    sourceId: string,
    layers: readonly ProviderThemeLayer[],
  ): void {
    if (
      runSynchronousCompatibilityOperation('THEME_APPLICATION_FAILED', () =>
        map.getSource(sourceId),
      ) !== undefined
    ) {
      throw new ProviderCompatibilityFailure('THEME_APPLICATION_FAILED');
    }

    const layerIds = layers.map((layer) => layer.id);
    if (new Set(layerIds).size !== layerIds.length) {
      throw new ProviderCompatibilityFailure('THEME_PLAN_FAILED');
    }

    for (const layerId of layerIds) {
      if (
        runSynchronousCompatibilityOperation('THEME_APPLICATION_FAILED', () =>
          map.getLayer(layerId),
        ) !== undefined
      ) {
        throw new ProviderCompatibilityFailure('THEME_APPLICATION_FAILED');
      }
    }
  }

  function addUrbanRailwaySource(
    source: MappedUrbanRailwayTheme['urbanRailwayPresentation']['source'],
    generation: number,
  ): boolean {
    if (!isCurrentActivation(generation)) return false;
    const { id, ...sourceOptions } = source;

    try {
      runSynchronousCompatibilityOperation('THEME_APPLICATION_FAILED', () =>
        map.addSource(id, sourceOptions as Parameters<MapLibreMap['addSource']>[1]),
      );
      registeredSourceId = id;
    } catch (error) {
      try {
        if (map.getSource(id) !== undefined) {
          registeredSourceId = id;
          removeRegisteredSource();
        }
      } catch {
        // Map removal is the terminal fallback when partial-source probing fails.
      }
      throw error;
    }

    if (isCurrentActivation(generation)) return true;
    removeRegisteredSource();
    return false;
  }

  function addThemeLayers(
    applications: readonly ProviderThemeLayerApplication[],
    generation: number,
  ): boolean {
    for (const { layer, beforeId } of applications) {
      if (!isCurrentActivation(generation)) return false;
      if (
        runSynchronousCompatibilityOperation('THEME_APPLICATION_FAILED', () =>
          map.getLayer(layer.id),
        ) !== undefined
      ) {
        throw new ProviderCompatibilityFailure('THEME_APPLICATION_FAILED');
      }
      if (!isCurrentActivation(generation)) return false;
      let attempted = false;
      try {
        attempted = true;
        runSynchronousCompatibilityOperation('THEME_APPLICATION_FAILED', () =>
          map.addLayer(layer as Parameters<MapLibreMap['addLayer']>[0], beforeId),
        );
        if (!isCurrentActivation(generation)) return false;
        registeredLayerIds.push(layer.id);
      } catch (error) {
        if (
          attempted &&
          runSynchronousCompatibilityOperation('THEME_APPLICATION_FAILED', () =>
            map.getLayer(layer.id),
          ) !== undefined
        ) {
          runSynchronousCompatibilityOperation('THEME_APPLICATION_FAILED', () =>
            map.removeLayer(layer.id),
          );
        }
        throw error;
      }
    }
    return true;
  }

  function evaluateCompatibility():
    | Readonly<{
        kind: 'mapped';
        theme: MappedUrbanRailwayTheme;
        labelSourceLayers: readonly string[];
      }>
    | Readonly<{ kind: 'rejected'; reason: MapThemeCompatibilityReason }> {
    compatibilityEvaluationActive = true;
    try {
      const runtimeInput = createWebMapLibreRuntimeStyleInput(map, getMapLibreVersion);

      if (runtimeInput.kind === 'rejected') {
        return { kind: 'rejected', reason: runtimeInput.reason };
      }

      const theme = mapMentorDemoUrbanRailwayRuntimeStyleTheme(runtimeInput.input);
      if (theme.kind === 'rejected') return { kind: 'rejected', reason: theme.reason };

      const basemapCapability = runtimeInput.input.vectorSourceCapabilities.find(
        (capability) =>
          capability.status === 'COMPLETE' &&
          capability.sourceId === theme.semanticSourceRecipes.subway.sourceId,
      );
      return {
        kind: 'mapped',
        theme,
        labelSourceLayers: basemapCapability?.sourceLayers ?? [],
      };
    } finally {
      compatibilityEvaluationActive = false;
    }
  }

  map.on('error', () => {
    if (!styleLoaded) {
      reportFailure('STYLE_LOAD_FAILED');
      return;
    }

    // Some public MapLibre capability methods synchronously emit `error`
    // before returning their fail-closed value. Let the adapter's closed reason
    // win instead of allowing that re-entrant generic event to erase it.
    if (compatibilityEvaluationActive) {
      compatibilityRendererFailurePending = true;
      return;
    }

    if (optionalImageRegistrationErrorCapture !== null) {
      optionalImageRegistrationErrorCapture();
      return;
    }

    reportFailure('RENDERER_FAILURE', activeSynchronousFailureReason);
  });

  map.on('load', () => {
    if (disposed || terminal || activationStarted) return;
    activationStarted = true;
    styleLoaded = true;
    const generation = activationGeneration + 1;
    activationGeneration = generation;

    void (async () => {
      try {
        const compatibility = evaluateCompatibility();

        if (compatibility.kind === 'rejected') {
          reportFailure('RENDERER_FAILURE', compatibility.reason);
          return;
        }
        if (compatibilityRendererFailurePending) {
          reportFailure('RENDERER_FAILURE');
          return;
        }

        const themeResult = compatibility.theme;

        const selection = selectWebV3CartographyAssets([
          ...themeResult.activeCartographyAssets,
          themeResult.favoriteAsset,
        ]);
        if (selection.kind === 'rejected') {
          reportFailure('RENDERER_FAILURE', 'IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE');
          return;
        }

        const activeEntries = selection.entries.flatMap((entry) =>
          entry.role === 'favorite-marker' ? SAVED_PLACE_MARKER_ASSETS : [entry],
        );
        const activeImageIds = themeResult.imageRegistryPreflight.activeImageIds.flatMap((id) =>
          id === themeResult.favoriteAsset.logicalId
            ? SAVED_PLACE_MARKER_ASSETS.map((asset) => asset.logicalId)
            : [id],
        );
        const requiredAssets = [
          ...assetsWithRoles(activeEntries, ['surface-background', 'water-area', 'subway-station']),
          ...SAVED_PLACE_MARKER_ASSETS,
        ];
        const roadAssets = assetsWithRoles(activeEntries, ['road-walkway', 'road-carriageway']);
        const subwayTrackAssets = assetsWithRoles(activeEntries, ['subway-track']);
        const favoriteAsset = SAVED_PLACE_MARKER_ASSET;
        const completeThemePlan = runSynchronousCompatibilityOperation('THEME_PLAN_FAILED', () =>
          createProviderThemeLayerPlan(themeResult, {
            roadPatternsReady: true,
            subwayTrackPatternReady: true,
            labelSourceLayers: compatibility.labelSourceLayers,
          }),
        );

        // Suppression happens while the provider canvas is still hidden.
        if (!isCurrentActivation(generation)) return;
        if (!suppressProviderVisuals(themeResult.providerLayerSuppressions, generation)) return;
        preflightActiveImageRegistry(activeImageIds, activeEntries);
        preflightThemeMutationTargets(
          themeResult.urbanRailwayPresentation.source.id,
          completeThemePlan.layers,
        );
        if (!isCurrentActivation(generation)) return;
        if (!(await registerRequiredAssets(requiredAssets, generation))) return;
        if (!isCurrentActivation(generation)) return;

        const roadPatternsReady = await registerOptionalGroup(roadAssets, generation);
        if (!isCurrentActivation(generation)) return;
        const subwayTrackPatternReady = await registerOptionalGroup(subwayTrackAssets, generation);
        if (!isCurrentActivation(generation)) return;

        const themePlan = runSynchronousCompatibilityOperation('THEME_PLAN_FAILED', () =>
          createProviderThemeLayerPlan(themeResult, {
            roadPatternsReady,
            subwayTrackPatternReady,
            labelSourceLayers: compatibility.labelSourceLayers,
          }),
        );
        if (!addUrbanRailwaySource(themeResult.urbanRailwayPresentation.source, generation)) return;
        for (const group of themePlan.applicationGroups) {
          if (!addThemeLayers(group.applications, generation)) return;
        }

        if (!isCurrentActivation(generation)) return;
        runSynchronousCompatibilityOperation('THEME_APPLICATION_FAILED', () =>
          handlers.onStyleLoaded(
            {
              favorite: themeResult.favorite,
              favoritePlacement: MENTOR_DEMO_MAP_OVERLAY_PLACEMENT.favorite,
              favoriteAsset,
              theme: themePlan.diagnostics,
            },
            (operation) => runCurrentOverlayMutation(generation, operation),
          ),
        );
        if (!isCurrentActivation(generation)) return;

        handlers.onProviderReveal();
        if (!isCurrentActivation(generation)) return;
        readyGeneration = generation;
        handlers.onProviderReady();
        if (!isCurrentActivation(generation)) return;
      } catch (error) {
        reportFailure(
          'RENDERER_FAILURE',
          error instanceof ImageRegistryCollision
            ? 'IMAGE_NAMESPACE_OR_REGISTRY_UNSAFE'
            : error instanceof ProviderCompatibilityFailure
              ? error.reason
              : undefined,
        );
      }
    })();
  });

  return {
    runOverlayMutation: (operation) => {
      const generation = readyGeneration;
      return generation !== null && runCurrentOverlayMutation(generation, operation);
    },
    dispose: () => {
      if (disposed) return;
      disposed = true;
      readyGeneration = null;
      activationGeneration += 1;
      try {
        removeMap();
      } catch {
        // React teardown must not surface raw MapLibre cleanup context.
      }
    },
  };
}

/** Exposed so the canvas can report a failure raised before the map exists. */
export function reportProviderBootstrapFailure(
  handlers: Pick<ProviderRendererHandlers, 'onProviderFailure'>,
): void {
  handlers.onProviderFailure('STYLE_LOAD_FAILED');
}
