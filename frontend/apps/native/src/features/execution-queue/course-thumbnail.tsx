import { useState } from 'react';
import { Image, StyleSheet, View } from 'react-native';
import { nativePlaceCandidateTokens as c } from '@pinpop/design-system/native';
import acorn from '../../../assets/map-theme/pinpop-saved-place-acorn-round-badge.png';
import { Text } from '../../components/ui';
import { SkeletonBlock, useSkeletonMotion } from '../../components/ui/loading-skeleton';

/**
 * Place photo square. While the saved-place photo is still being looked up (`pending`) or the image is downloading,
 * it shows the archive's highlight skeleton instead of flashing the acorn fallback.
 */
export function CourseThumbnail({ url, size = 56, height = size, radius, removed = false, pending = false }: Readonly<{
  url: string | null; size?: number; height?: number; radius?: number; removed?: boolean; pending?: boolean;
}>) {
  const [failed, setFailed] = useState<string | null>(null), [loaded, setLoaded] = useState<string | null>(null);
  const photo = url !== null && url !== failed;
  const loading = !removed && (pending || photo && loaded !== url);
  const motion = useSkeletonMotion(undefined, loading);
  // A mosaic tile is a rectangle inside a clipped frame; its acorn stays square so it never stretches.
  const mark = Math.min(size, height);
  return <View style={[styles.frame, { width: size, height, borderRadius: radius ?? (size >= 64 ? 16 : size >= 44 ? 14 : 10) }]}>
    {removed ? <Text style={styles.removed}>—</Text> : <>
      {pending ? null : <Image accessible={false} source={photo ? { uri: url } : acorn} resizeMode={photo ? 'cover' : 'contain'}
        onLoad={() => setLoaded(url)} onError={() => setFailed(url)} style={photo ? { width: size, height } : { width: mark, height: mark }} />}
      {loading ? <View testID="course-thumbnail-loading" style={StyleSheet.absoluteFill} pointerEvents="none">
        <SkeletonBlock width={size} height={height} radius={0} progress={motion} sweepWidth={size} />
      </View> : null}
    </>}
  </View>;
}
const styles = StyleSheet.create({
  frame: { backgroundColor: c.disabledSurface, borderRadius: 12, overflow: 'hidden', alignItems: 'center', justifyContent: 'center' },
  removed: { color: c.textSecondary, fontSize: 12 },
});
