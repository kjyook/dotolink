import { StyleSheet, View, useWindowDimensions } from 'react-native';
import { nativeLightTokens } from '@pinpop/design-system/native';
import { SkeletonBlock, useSkeletonMotion } from '../../components/ui/loading-skeleton';
import { translateText } from '../../components/ui/localization';
import { createNativeArchiveResponsiveMetrics } from './archive-layout';

export function ArchiveSkeleton({
  active = true,
  append = false,
  label = '보관함을 불러오고 있어요',
}: {
  readonly active?: boolean;
  readonly append?: boolean;
  readonly label?: string;
}) {
  const { width, height, fontScale } = useWindowDimensions();
  const progress = useSkeletonMotion(undefined, active);
  const metrics = createNativeArchiveResponsiveMetrics(fontScale, width);
  const rows = append ? 1 : Math.ceil(height / (metrics.cardHeight + 12));
  return (
    <View
      accessible
      accessibilityLabel={translateText(label)}
      accessibilityRole="progressbar"
      accessibilityState={{ busy: true }}
      accessibilityLiveRegion="polite"
      style={[styles.root, append ? styles.append : styles.initial]}
    >
      <View
        accessibilityElementsHidden
        importantForAccessibility="no-hide-descendants"
        style={styles.cards}
      >
        {Array.from({ length: rows }, (_, index) => (
          <View key={index} style={styles.row}>
            {Array.from({ length: metrics.columns }, (_, column) => (
              <View key={column} style={[styles.card, { width: metrics.cardWidth, height: metrics.cardHeight }]}>
                <SkeletonBlock width={metrics.cardWidth} height={metrics.photoHeight} radius={0}
                  progress={progress} sweepWidth={width} offsetX={16 + column * (metrics.cardWidth + 12)} />
                <View style={[styles.copy, { height: metrics.cardCopyHeight }]}>
                  {[0.88, 0.65].map((ratio) => (
                    <SkeletonBlock key={ratio} width={(metrics.cardWidth - 20) * ratio} height={10}
                      progress={progress} sweepWidth={width} offsetX={26 + column * (metrics.cardWidth + 12)} />
                  ))}
                </View>
              </View>
            ))}
          </View>
        ))}
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  root: { overflow: 'hidden' },
  initial: { flex: 1, paddingHorizontal: 16 },
  append: { paddingTop: 12 },
  cards: { gap: 12 },
  row: { flexDirection: 'row', gap: 12 },
  card: {
    backgroundColor: nativeLightTokens.color.navigationSurface,
    borderRadius: 8,
    overflow: 'hidden',
  },
  copy: { gap: 6, paddingHorizontal: 10, paddingVertical: 8 },
});
