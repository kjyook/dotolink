import { useEffect, useMemo, useRef, useState } from 'react';
import { PixelRatio } from 'react-native';
import { RasterSource, Layer, OfflineManager } from '@maplibre/maplibre-react-native';
import type { MapVisualStyleDocument } from '@pinpop/shared';
import type { RegionalIdleBridge } from './decoration';
import {
  artLogicalTileSize,
  artDisplayMinimumZoom,
  ART_FOCUS_ZOOM,
  artRegion,
  intersects,
  artAnchor,
  createArtHistory,
  type ArtHistory,
  type ArtStatus,
  type RasterPack,
} from './raster-pack';
import { createRasterLoader } from './raster-loading';
import { currentArtPreview } from './preview-runtime';
import type { ArtRegionId } from './regions';

/** TileJSON is consumed once by JS; Native receives only validated tile props. */
export function RegionalArtDecoration({
  original,
  epoch,
  idle,
  history,
  onStatus,
  blockedRegion,
}: {
  readonly original: MapVisualStyleDocument;
  readonly epoch: number;
  readonly idle: RegionalIdleBridge;
  readonly history?: ArtHistory;
  readonly blockedRegion?: ArtRegionId;
  readonly onStatus?: (status: ArtStatus, region?: ArtRegionId) => void;
}) {
  // Freeze density for this lifetime; idle/zoom never replaces sources.
  const [logicalTileSize] = useState(() => artLogicalTileSize(PixelRatio.get()));
  const minimumZoom = artDisplayMinimumZoom(logicalTileSize);
  const [pack, setPack] = useState<RasterPack | null>(null);
  const [focusVisible, setFocusVisible] = useState(false);
  const local = useRef(createArtHistory());
  const notify = useRef(onStatus);
  notify.current = onStatus;
  const beforeId = useMemo(() => artAnchor(original), [original]);
  useEffect(() => {
    setPack(null);
    if (!beforeId) {
      notify.current?.('fallback');
      return;
    }
    let mounted: RasterPack | null = null;
    let currentView = idle.last;
    const updateFocus = () => {
      const region = mounted && artRegion(mounted.region);
      setFocusVisible(!!currentView && !!region?.focusBounds && currentView.zoom >= ART_FOCUS_ZOOM &&
        intersects(currentView.bounds, region.focusBounds));
    };
    const loader = createRasterLoader({
      minimumZoom,
      history: history ?? local.current,
      io: {
        fetch: (...args) => fetch(...args),
        preview: currentArtPreview(),
        digest: async (text) => {
          const crypto = await import('expo-crypto');
          return crypto.digestStringAsync(crypto.CryptoDigestAlgorithm.SHA256, text);
        },
        cache: (bytes) => OfflineManager.setMaximumAmbientCacheSize(bytes),
      },
      pack: (next) => { mounted = next; setPack(next); updateFocus(); },
      status: (s, region) => notify.current?.(s, region?.id),
    });
    const update = (view: typeof idle.last) => {
      currentView = view;
      updateFocus();
      loader.update(view);
    };
    idle.current = update;
    update(idle.last);
    return () => {
      loader.dispose();
      idle.current = null;
    };
  }, [epoch, idle, history, beforeId, blockedRegion, minimumZoom]);
  if (!pack || !beforeId) return null;
  const region = artRegion(pack.region);
  return (
    <>
      {(['base', 'focus'] as const).map((role) => {
        const config = pack[role];
        if (!config || (role === 'focus' && !focusVisible)) return null;
        const id = `dotolink-art-${region.id}-${role}-${pack.revision}-${epoch}`;
        return (
          <RasterSource key={id} id={id} {...config} tileSize={logicalTileSize}>
            <Layer
              id={`${id}-raster`}
              type="raster"
              beforeId={beforeId}
              minzoom={role === 'focus' ? ART_FOCUS_ZOOM : minimumZoom}
              paint={{
                'raster-opacity': 1,
                'raster-fade-duration': 0,
                'raster-resampling': 'linear',
              }}
            />
          </RasterSource>
        );
      })}
    </>
  );
}
