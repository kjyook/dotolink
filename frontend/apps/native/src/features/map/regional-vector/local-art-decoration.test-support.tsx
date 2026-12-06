import { useEffect, useMemo, useRef, useState } from 'react';
import { Image } from 'react-native';
import { ImageSource, Layer } from '@maplibre/maplibre-react-native';
import type { MapVisualStyleDocument } from '@pinpop/shared';
import type { RegionalIdleBridge } from './decoration';
import {
  ART_MANIFEST,
  ART_MIN_ZOOM,
  artAnchor,
  artSelectionKey,
  createArtHistory,
  validateArtManifest,
  type ArtCorners,
  type ArtHistory,
  type ArtPage,
  type ArtStatus,
} from './art-pack';
import { createArtLoader } from './art-loading';

/** Mounted after the core six-image reveal. Native camera/style never changes for LOD. */
export function RegionalArtDecoration({
  original,
  epoch,
  idle,
  history,
  onStatus,
}: {
  readonly original: MapVisualStyleDocument;
  readonly epoch: number;
  readonly idle: RegionalIdleBridge;
  readonly history?: ArtHistory;
  readonly onStatus?: (status: ArtStatus) => void;
}) {
  const [pages, setPages] = useState<readonly ArtPage[]>([]);
  const localHistory = useRef(createArtHistory());
  const loader = useRef<ReturnType<typeof createArtLoader> | null>(null);
  const notify = useRef(onStatus);
  const layerSequence = useRef(0);
  const selection = artSelectionKey(pages);
  const layerRevision = useMemo(() => ++layerSequence.current, [selection]);
  notify.current = onStatus;
  const beforeId = useMemo(() => artAnchor(original), [original]);
  useEffect(() => {
    setPages([]);
    if (!beforeId || !validateArtManifest(ART_MANIFEST)) {
      notify.current?.('fallback');
      return;
    }
    const current = createArtLoader({
      history: history ?? localHistory.current,
      resolve: Image.resolveAssetSource,
      measure: (uri, success, fail) => {
        void Promise.resolve(Image.getSize(uri, success, fail)).catch(fail);
      },
      pages: setPages,
      status: (status) => notify.current?.(status),
    });
    loader.current = current;
    idle.current = (view) => current.update(view);
    current.update(idle.last);
    return () => {
      current.dispose();
      idle.current = null;
      if (loader.current === current) loader.current = null;
    };
  }, [epoch, idle, history, beforeId]);
  useEffect(() => {
    loader.current?.commit(pages);
  }, [pages]);
  if (!beforeId || !pages.length) return null;
  return (
    <>
      {pages.map((page) => (
        <ImageSource
          key={`${epoch}-${page.id}`}
          id={page.id}
          url={page.uri}
          coordinates={page.corners as ArtCorners}
        >
          <Layer
            key={`${layerRevision}-${page.id}`}
            id={`${page.id}-raster-${epoch}-${layerRevision}`}
            type="raster"
            beforeId={beforeId}
            minzoom={ART_MIN_ZOOM}
            paint={{
              // Gutter overlap must stay opaque: per-page fades expose seam bands.
              'raster-opacity': 1,
              'raster-fade-duration': 0,
              'raster-resampling': 'linear',
            }}
          />
        </ImageSource>
      ))}
    </>
  );
}
