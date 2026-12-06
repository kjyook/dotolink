import { useEffect, useMemo, useState } from 'react';
import { AppState, Image, StyleSheet, View } from 'react-native';
import { Camera, GeoJSONSource, Images, Layer, Map as MapLibreMap, Marker } from '@maplibre/maplibre-react-native';
import { nativePlaceCandidateTokens as c } from '@pinpop/design-system/native';
import { Text } from '../../../components/ui';
import { SkeletonBlock, useSkeletonMotion } from '../../../components/ui/loading-skeleton';
import { readNativeBasemapConfig } from '../basemap-env';
import { createNativeMapViewProps } from '../native-map-model';
import { useNativeProviderStyle, type NativeProviderStyleResource } from '../native-provider-style';
import { createNativeUserApprovedThemeImages } from '../native-user-approved-theme-assets';
import { routePreviewBounds, routePreviewPins, type RoutePreviewPin, type RoutePreviewStop } from './route-preview-model';
import { translateText } from '../../../components/ui/localization';

const LINE_PAINT = { 'line-color': c.cta, 'line-width': 3, 'line-opacity': 0.7, 'line-dasharray': [2, 1.5] };
const PADDING = { top: 36, right: 36, bottom: 36, left: 36 };
// While a stop is being edited its sheet covers the lower part of the map, so the route fits the visible top band.
const EDITING_PADDING = { top: 24, right: 36, bottom: 120, left: 36 };
const noop = () => undefined;

type Props = Readonly<{ stops: readonly RoutePreviewStop[]; selectedId?: string | null; height?: number }>;

/**
 * Non-interactive day route preview: visit-order pins and a dashed line on the map-home basemap.
 * It only exists on that basemap: no located stop, the background, or no usable provider style shows nothing.
 */
export function RoutePreviewMap({ stops, selectedId = null, height = 200 }: Props) {
  const pins = routePreviewPins(stops);
  const foreground = useForeground();
  // Leaving the foreground unmounts the map, which ends any provider attempt; returning starts a new one.
  if (pins.length === 0 || !foreground) return null;
  return <RoutePreviewProviderMap pins={pins} skipped={stops.length - pins.length} selectedId={selectedId} height={height} />;
}

function useForeground(): boolean {
  const [active, setActive] = useState(AppState.currentState !== 'background');
  useEffect(() => {
    const subscription = AppState.addEventListener('change', state => setActive(state !== 'background'));
    return () => subscription.remove();
  }, []);
  return active;
}

/**
 * One provider style attempt per mount through the map home's own guarded loader, no retry and no shared cache.
 * A skeleton holds the space while it loads; debug, local mode, a missing key or any failure hides the map.
 */
export function RoutePreviewProviderMap({ pins, skipped, selectedId, height }: Readonly<{
  pins: readonly RoutePreviewPin[]; skipped: number; selectedId: string | null; height: number;
}>) {
  const resolution = useMemo(readNativeBasemapConfig, []);
  const [failed, setFailed] = useState(false);
  const fail = () => setFailed(true);
  const provider = useNativeProviderStyle({ resolution, providerRevision: resolution.kind === 'provider' && !failed ? 1 : 0,
    onStyleReady: noop, onStyleFailure: fail, onAttemptTimeout: fail });
  const remote = failed ? null : provider.resource;
  const images = useMemo(() => remote === null ? null : createNativeUserApprovedThemeImages(remote.activeAssets, Image.resolveAssetSource), [remote]);
  const { terminateAttempt } = provider;
  // Theme images that cannot be created close the provider style, as the map home does.
  const themeUnavailable = remote !== null && remote.activeAssets.length > 0 && images !== null && Object.keys(images).length === 0;
  useEffect(() => {
    if (!themeUnavailable) return;
    terminateAttempt(); setFailed(true);
  }, [themeUnavailable, terminateAttempt]);
  if (resolution.kind !== 'provider' || failed || themeUnavailable) return null;
  const label = '동선 지도, ' + pins.length + '곳' + (skipped > 0 ? ', 위치 없는 장소 ' + skipped + '곳 제외' : '');
  return <View>
    <View testID="route-preview-map" accessible accessibilityRole="image" accessibilityLabel={translateText(label)} style={[styles.frame, { height }]}>
      {remote === null ? <RoutePreviewSkeleton height={height} />
        : <RoutePreviewCanvas pins={pins} selectedId={selectedId} remote={remote} images={images ?? {}}
          onLoaded={provider.completeAttempt} onFailure={() => { terminateAttempt(); setFailed(true); }} />}
    </View>
    {remote !== null && skipped > 0 && <Text testID="route-preview-skipped" style={styles.caption}>{'위치 없는 장소 ' + skipped + '곳은 지도에서 빠졌어요'}</Text>}
  </View>;
}

function RoutePreviewSkeleton({ height }: Readonly<{ height: number }>) {
  const motion = useSkeletonMotion(undefined, true);
  return <View testID="route-preview-loading" style={StyleSheet.absoluteFill} pointerEvents="none">
    <SkeletonBlock width="100%" height={height} radius={0} progress={motion} sweepWidth={360} />
  </View>;
}

/** The provider map itself; like the map home, only a missing PinPop theme image fails it, other sprite misses are ignored. */
export function RoutePreviewCanvas({ pins, selectedId, remote, images, onLoaded, onFailure }: Readonly<{
  pins: readonly RoutePreviewPin[]; selectedId: string | null; remote: NativeProviderStyleResource;
  images: ReturnType<typeof createNativeUserApprovedThemeImages>; onLoaded: () => void; onFailure: () => void;
}>) {
  const themeIds = useMemo(() => new Set(remote.activeAssets.map(asset => asset.logicalId)), [remote]);
  const bounds = routePreviewBounds(pins)!;
  const line = { type: 'Feature' as const, properties: {}, geometry: { type: 'LineString' as const, coordinates: pins.map(pin => pin.lngLat) } };
  return <View style={StyleSheet.absoluteFill} importantForAccessibility="no-hide-descendants" accessibilityElementsHidden pointerEvents="none">
    <MapLibreMap {...createNativeMapViewProps(remote.style)} style={styles.fill} dragPan={false} touchZoom={false}
      onDidFinishLoadingMap={onLoaded} onDidFailLoadingMap={onFailure}>
      <Camera bounds={bounds} padding={selectedId === null ? PADDING : EDITING_PADDING} maxZoom={16} duration={0} />
      {Object.keys(images).length > 0 && <Images images={images}
        onImageMissing={(event: { readonly nativeEvent: { readonly image: string } }) => { if (themeIds.has(event.nativeEvent.image)) onFailure(); }} />}
      {pins.length > 1 && <GeoJSONSource id="route-preview-line" data={line}>
        <Layer id="route-preview-line" type="line" layout={{ 'line-cap': 'round', 'line-join': 'round' }} paint={LINE_PAINT} />
      </GeoJSONSource>}
      {pins.map(pin => <Marker key={pin.id} id={'route-preview-pin-' + pin.id} lngLat={pin.lngLat} anchor="center">
        <View testID={'route-preview-pin-' + pin.order} style={[styles.pin, pin.id === selectedId && styles.selectedPin]}>
          <Text style={styles.pinLabel}>{pin.order}</Text>
        </View>
      </Marker>)}
    </MapLibreMap>
  </View>;
}

const styles = StyleSheet.create({
  frame: { borderRadius: 20, overflow: 'hidden', backgroundColor: c.disabledSurface },
  fill: { flex: 1 },
  caption: { marginTop: 6, fontSize: 12, lineHeight: 18, color: c.textSecondary },
  pin: { width: 26, height: 26, borderRadius: 13, alignItems: 'center', justifyContent: 'center', backgroundColor: c.cta, borderWidth: 2, borderColor: c.surface },
  selectedPin: { width: 34, height: 34, borderRadius: 17, backgroundColor: c.textPrimary },
  pinLabel: { color: c.onCta, fontSize: 12, lineHeight: 16, fontWeight: '700' },
});
