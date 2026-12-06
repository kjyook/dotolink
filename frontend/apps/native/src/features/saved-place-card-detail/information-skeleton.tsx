import { StyleSheet, View, useWindowDimensions } from 'react-native';
import { Text } from '../../components/ui';
import { SkeletonBlock, useSkeletonMotion } from '../../components/ui/loading-skeleton';
import { translateText } from '../../components/ui/localization';

export function InformationSkeleton({ kind, reduceMotion, showMenuAndPrice = true }: {
  readonly kind: 'practical' | 'web';
  readonly reduceMotion: boolean;
  readonly showMenuAndPrice?: boolean;
}) {
  const { width } = useWindowDimensions();
  const progress = useSkeletonMotion(reduceMotion);
  const practical = kind === 'practical';
  const widths: readonly `${number}%`[] = practical
    ? showMenuAndPrice ? ['94%', '78%', '88%', '64%'] : ['94%', '64%']
    : ['100%', '92%', '70%'];
  return (
    <View
      testID={`${kind}-information-skeleton`}
      accessible
      accessibilityLabel={translateText(practical ? '방문 전 정보 수집하는 중' : '웹 정보 수집하는 중')}
      accessibilityRole="progressbar"
      accessibilityState={{ busy: true }}
      accessibilityLiveRegion="polite"
      style={styles.root}
    >
      {practical ? <Text accessible={false} style={styles.message}>정보 수집하는 중</Text> : null}
      <View accessibilityElementsHidden importantForAccessibility="no-hide-descendants" pointerEvents="none" style={practical ? styles.practicalLines : styles.webLines}>
        {widths.map(lineWidth => (
          <SkeletonBlock key={lineWidth} width={lineWidth} height={12} radius={999}
            progress={progress} sweepWidth={Math.min(width, 480)} offsetX={24} />
        ))}
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  root: { gap: 18, paddingVertical: 12 },
  message: { color: '#626A74', fontSize: 14, lineHeight: 24 },
  practicalLines: { gap: 24, paddingVertical: 4, opacity: 0.72 },
  webLines: { gap: 16, paddingVertical: 4, opacity: 0.72 },
});
