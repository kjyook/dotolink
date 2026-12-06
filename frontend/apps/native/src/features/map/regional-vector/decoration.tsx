import { useEffect, useMemo, useRef, useState, type ComponentProps } from 'react';
import { Image } from 'react-native';
import { GeoJSONSource, Images, Layer, type ViewState } from '@maplibre/maplibre-react-native';
import type { MapVisualStyleDocument } from '@pinpop/shared';
import type { NativeUserApprovedThemeLayer } from '../native-user-approved-theme-style';
import { retainCoveredDetails } from './coverage';
import { createRegionalImages } from './assets';
import { regionalBinding } from './binding';
import { createRegionalRecipe } from './recipe';
import { createRegionalRegistration, type RegionalFailure, type RegionalStatus } from './lifecycle';
import { createDetailSelector, loadRegionalDetailPack } from './detail-pack';
import { DETAIL_SOURCE_ID, EMPTY_DETAILS, REGIONAL_IMAGES, type DetailCollection } from './model';
import { createForestImages } from './forest-assets';
import {
  createForestSelector,
  loadForestPack,
  EMPTY_FOREST,
  FOREST_SOURCE,
  FOREST_IMAGES,
  focusV1Details,
  budgetForestWithV1,
  isForestRoof,
  type ForestCollection,
} from './forest-pack';
import { coverForest, type RegionalCoverage } from './forest-coverage';
import { forestLayers } from './forest-recipe';

export interface RegionalIdleBridge {
  current: ((view: ViewState) => void) | null;
  last?: ViewState;
}
/** Rendered only after the existing required six-image provider gate is ready. */
export function RegionalDecoration({
  original,
  epoch,
  idle,
  onFailure,
  onStatus,
  queryBuildings,
  queryCoverage,
}: {
  readonly queryBuildings: () => Promise<GeoJSON.Feature[]>;
  readonly queryCoverage?: () => Promise<RegionalCoverage>;
  readonly original: MapVisualStyleDocument;
  readonly epoch: number;
  readonly idle: RegionalIdleBridge;
  readonly onFailure: (reason: RegionalFailure) => void;
  readonly onStatus?: (status: RegionalStatus) => void;
}) {
  const [ready, setReady] = useState(false);
  const [data, setData] = useState<DetailCollection>(EMPTY_DETAILS);
  const [forest, setForest] = useState<ForestCollection>(EMPTY_FOREST);
  const [forestReady, setForestReady] = useState(false);
  const [forestFailed, setForestFailed] = useState(false);
  const live = useRef(true);
  const registration = useRef<ReturnType<typeof createRegionalRegistration> | null>(null);
  const forestRegistration = useRef<ReturnType<typeof createRegionalRegistration> | null>(null);
  const id = `dotolink-regional-registration-${epoch}`;
  const images = useMemo(() => createRegionalImages(Image.resolveAssetSource, []), []);
  const forestImages = useMemo(() => {
    const collision =
      Object.hasOwn(original.sources ?? {}, FOREST_SOURCE) ||
      original.layers.some((layer) => JSON.stringify(layer).includes('dotolink-forest-'));
    return collision
      ? null
      : createForestImages(Image.resolveAssetSource, Object.values(REGIONAL_IMAGES));
  }, [original]);
  const binding = regionalBinding(original);
  const fail = useRef(onFailure);
  fail.current = onFailure;
  const notify = useRef(onStatus);
  notify.current = onStatus;
  useEffect(() => {
    live.current = true;
    notify.current?.({ phase: 'PREPARING', reason: null });
    if (!images) {
      fail.current('ASSET_INVALID');
      return;
    }
    registration.current = createRegionalRegistration({
      id,
      count: Object.keys(images).length,
      ready: () => {
        if (live.current) {
          setReady(true);
          notify.current?.({ phase: 'ACTIVE', reason: null });
        }
      },
      fail: (reason) => {
        if (live.current) fail.current(reason);
      },
    });
    return () => {
      live.current = false;
      registration.current?.dispose();
      registration.current = null;
    };
  }, [id, images]);
  // Sequential batches: v1 remains active if only the optional v2 batch fails.
  useEffect(() => {
    if (!ready || !queryCoverage || !forestImages || forestFailed) return;
    forestRegistration.current = createRegionalRegistration({
      id: id + '-forest',
      count: Object.keys(forestImages).length,
      ready: () => {
        if (live.current) setForestReady(true);
      },
      fail: () => {
        if (live.current) {
          setForestReady(false);
          setForestFailed(true);
          setForest(EMPTY_FOREST);
        }
      },
    });
    return () => {
      forestRegistration.current?.dispose();
      forestRegistration.current = null;
    };
  }, [ready, queryCoverage, forestImages, forestFailed, id]);
  useEffect(() => {
    if (!ready) return;
    try {
      const pack = loadRegionalDetailPack();
      if (!pack) {
        fail.current('DETAIL_INVALID');
        return;
      }
      const selector = createDetailSelector(pack);
      const forestPack = forestReady ? loadForestPack() : null;
      const forestSelector = forestPack ? createForestSelector(forestPack) : null;
      let lastKey = '';
      let generation = 0;
      idle.current = (view) => {
        if (!live.current) return;
        const selection = selector.select(view.bounds, view.zoom);
        const forestSelection = forestSelector?.select(view.bounds, view.zoom);
        const key = selection.key + ';' + (forestSelection?.key ?? '');
        if (key === lastKey) return;
        lastKey = key;
        const current = ++generation;
        if (!selection.data.features.length && !forestSelection?.data.features.length) {
          setData(EMPTY_DETAILS);
          setForest(EMPTY_FOREST);
          notify.current?.({
            phase: 'ACTIVE',
            reason: null,
            details: { plants: 0, landscape: 0, roofs: 0 },
          });
          return;
        }
        void Promise.resolve()
          .then(() =>
            queryCoverage && forestSelection?.data.features.length
              ? queryCoverage().catch(() =>
                  queryBuildings().then((buildings) => ({ buildings, green: [], water: [] })),
                )
              : queryBuildings().then((buildings) => ({ buildings, green: [], water: [] })),
          )
          .then(
            (coverage) => {
              if (live.current && current === generation) {
                try {
                  const v1 = retainCoveredDetails(selection.data, coverage.buildings);
                  let nextForest = EMPTY_FOREST;
                  try {
                    if (forestSelection)
                      nextForest = budgetForestWithV1(
                        v1,
                        coverForest(forestSelection.data, coverage),
                      );
                  } catch {
                    /* optional v2 omission */
                  }
                  const nextV1 = focusV1Details(v1, nextForest);
                  setData(nextV1);
                  setForest(nextForest);
                  notify.current?.({
                    phase: 'ACTIVE',
                    reason: null,
                    details: {
                      plants:
                        nextForest.features.filter((f) => f.properties.kind === 'plant').length +
                        nextV1.features.filter((f) => f.properties.kind === 'tree').length,
                      landscape: nextForest.features.filter(
                        (f) => f.properties.kind !== 'plant' && !isForestRoof(f),
                      ).length,
                      roofs: nextV1.features.filter((f) => f.properties.kind === 'roof').length,
                    },
                  });
                } catch {
                  fail.current('DETAIL_INVALID');
                }
              }
            },
            () => {
              if (live.current && current === generation) {
                setData(retainCoveredDetails(selection.data, []));
                setForest(EMPTY_FOREST);
                notify.current?.({ phase: 'ACTIVE', reason: null });
              }
            },
          );
      };
      if (idle.last) idle.current(idle.last);
      return () => {
        generation++;
        idle.current = null;
        selector.clear();
        forestSelector?.clear();
      };
    } catch {
      fail.current('DETAIL_INVALID');
    }
  }, [idle, ready, forestReady, queryBuildings, queryCoverage]);
  const additions = useMemo(() => {
    if (!ready || !binding) return [];
    const originalLayers = original.layers as unknown as NativeUserApprovedThemeLayer[];
    const plan = createRegionalRecipe(originalLayers, binding, 'enhanced', true, true);
    // The solid green layers already exist in the mounted style document.
    // Include them as insertion anchors: otherwise the late bitmap background
    // lands above those fills and paints the park back to paper beige.
    const installed = new Set(
      createRegionalRecipe(originalLayers, binding, 'enhanced', false, false).map(
        (layer) => layer.id,
      ),
    );
    return plan.flatMap((layer, index) => {
      if (installed.has(layer.id)) return [];
      const beforeId = plan.slice(index + 1).find((next) => installed.has(next.id))?.id;
      return [{ layer, beforeId }];
    });
  }, [binding, original, ready]);
  return (
    <>
      {images ? (
        <Images
          images={images}
          registrationId={id}
          onImageRegistration={(event: { readonly nativeEvent: unknown }) =>
            registration.current?.receive(event.nativeEvent)
          }
          onImageMissing={(event) => {
            if (
              live.current &&
              Object.values(REGIONAL_IMAGES).includes(event.nativeEvent.image as never)
            )
              fail.current('IMAGE_REGISTRATION');
          }}
        />
      ) : null}
      {ready && queryCoverage && forestImages && !forestFailed ? (
        <Images
          images={forestImages}
          registrationId={id + '-forest'}
          onImageRegistration={(event: { readonly nativeEvent: unknown }) =>
            forestRegistration.current?.receive(event.nativeEvent)
          }
          onImageMissing={(event) => {
            if (
              live.current &&
              Object.values(FOREST_IMAGES).includes(event.nativeEvent.image as never)
            ) {
              setForestReady(false);
              setForestFailed(true);
              setForest(EMPTY_FOREST);
            }
          }}
        />
      ) : null}
      {ready && data.features.length > 0 ? (
        <GeoJSONSource id={DETAIL_SOURCE_ID} data={data as unknown as GeoJSON.FeatureCollection} />
      ) : null}
      {ready && forestReady && forest.features.length > 0 ? (
        <GeoJSONSource id={FOREST_SOURCE} data={forest as unknown as GeoJSON.FeatureCollection} />
      ) : null}
      {ready
        ? additions
            .filter(({ layer }) => layer.source !== DETAIL_SOURCE_ID || data.features.length > 0)
            .map(({ layer, beforeId }) => (
              <Layer
                key={layer.id}
                {...(layer as ComponentProps<typeof Layer>)}
                beforeId={beforeId}
              />
            ))
        : null}
      {ready && forestReady && forest.features.length > 0
        ? forestLayers()
            .filter(({ layer }) => layer.source !== DETAIL_SOURCE_ID || data.features.length > 0)
            .map(({ layer, beforeId }) => (
              <Layer
                key={layer.id}
                {...(layer as ComponentProps<typeof Layer>)}
                beforeId={beforeId}
              />
            ))
        : null}
    </>
  );
}
