import { StyleSheet, View } from 'react-native';
import { nativePlaceCandidateTokens as c } from '@pinpop/design-system/native';
import { SkeletonBlock, useSkeletonMotion } from '../../components/ui/loading-skeleton';
import { translateText } from '../../components/ui/localization';

/** Reserve content space instead of inserting a spinner above already visible rows. */
export function CourseLoading({ kind = 'list', label, active = true }: {
  kind?: 'list' | 'schedule' | 'detail' | 'preference'; label: string; active?: boolean;
}) {
  const progress = useSkeletonMotion(undefined, active);
  const block = (width: number | `${number}%`, height: number, radius = 8) =>
    <SkeletonBlock width={width} height={height} radius={radius} progress={progress} sweepWidth={360} />;
  return <View testID={'course-loading-' + kind} accessible accessibilityLabel={translateText(label)} accessibilityState={{ busy: true }} style={styles.stack}>
    {kind === 'detail' ? <>
      {/* Same blocks as a schedule detail: 152pt cover, stop card and the action list, so nothing jumps when it loads. */}
      <View style={styles.heroCard}>{block('100%', 152, 0)}</View>
      <View style={styles.detailCard}>{[0, 1].map(row => <View key={row} style={styles.dayRow}>
        {block(44, 14, 7)}{block(52, 52, 14)}<View style={styles.copy}>{block('60%', 15, 7)}{block('40%', 12, 6)}</View>
      </View>)}{block('70%', 12, 6)}</View>
      <View style={styles.detailCard}>{block('55%', 16, 8)}{block('35%', 16, 8)}</View>
    </> : kind === 'schedule' ? <View style={styles.dayCard}>
      {block('100%', 136, 0)}
      <View style={styles.dayRows}>{[0, 1, 2].map(row => <View key={row} style={[styles.dayRow, row === 2 && styles.fade]}>
        {block(20, 12, 6)}{block(46, 46, 14)}<View style={styles.copy}>{block('55%', 14, 7)}{block('85%', 11, 6)}</View>
      </View>)}</View>
    </View> : kind === 'preference' ? [0, 1, 2].map(group => <View key={group} style={styles.group}>
      {block(120, 22)}<View style={styles.chips}>{[76, 80, 88].map((width, i) => <View key={i}>{block(width, 44, 22)}</View>)}</View>
    </View>) : [0, 1, 2].map(row => <View key={row} style={styles.row}>
      {block(72, 72, 16)}<View style={styles.copy}>{block('60%', 18)}{block('85%', 14)}</View>{block(18, 18, 9)}
    </View>)}
  </View>;
}
const styles = StyleSheet.create({
  stack: { gap: 10 }, row: { minHeight: 96, borderRadius: 20, backgroundColor: c.surface, padding: 12, gap: 12, flexDirection: 'row', alignItems: 'center' },
  copy: { flex: 1, gap: 8 },
  dayCard: { borderRadius: 24, backgroundColor: c.surface, overflow: 'hidden' },
  heroCard: { borderRadius: 24, overflow: 'hidden' },
  detailCard: { borderRadius: 24, backgroundColor: c.surface, padding: 16, gap: 18 },
  dayRows: { padding: 12, gap: 14 }, dayRow: { flexDirection: 'row', alignItems: 'center', gap: 10 }, fade: { opacity: 0.6 },
  group: { gap: 12, marginBottom: 20 }, chips: { flexDirection: 'row', flexWrap: 'wrap', gap: 8 },
});
