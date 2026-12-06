import { StyleSheet, View } from 'react-native';
import type { CourseListPreviewStop } from '@pinpop/shared/saved-place-course';
import { useCoursePhotoUrl, useCoursePhotosPending } from './course-place-images';
import { CourseThumbnail } from './course-thumbnail';

const GAP = 2;

/**
 * Course row cover built from up to three leading stops: one fills the square, two split it,
 * three put the first on the left and stack the rest. Each tile prefers the saved-place photo over the preview.
 */
export function CourseMosaic({ stops, size }: Readonly<{ stops: readonly CourseListPreviewStop[]; size: number }>) {
  const half = (size - GAP) / 2;
  const [first, second, third] = stops;
  if (first === undefined) return <CourseThumbnail url={null} size={size} />;
  return <View testID="course-mosaic" style={[styles.frame, { width: size, height: size, borderRadius: size >= 64 ? 16 : 14 }]}>
    <MosaicTile stop={first} width={second === undefined ? size : half} height={size} />
    {second !== undefined && <View style={styles.column}>
      <MosaicTile stop={second} width={half} height={third === undefined ? size : half} />
      {third !== undefined && <MosaicTile stop={third} width={half} height={half} />}
    </View>}
  </View>;
}

function MosaicTile({ stop, width, height }: Readonly<{ stop: CourseListPreviewStop; width: number; height: number }>) {
  const url = useCoursePhotoUrl([[stop.cardId, stop.thumbnail?.url ?? null]]);
  const pending = useCoursePhotosPending(url === null ? [stop.cardId] : []);
  return <View testID={'course-mosaic-' + stop.cardId}><CourseThumbnail url={url} pending={pending} size={width} height={height} radius={0} /></View>;
}

const styles = StyleSheet.create({
  frame: { flexDirection: 'row', gap: GAP, overflow: 'hidden' },
  column: { gap: GAP },
});
