import { StyleSheet, View, useWindowDimensions } from 'react-native';
import { SkeletonBlock, useSkeletonMotion } from '../../components/ui/loading-skeleton';
import { translateText } from '../../components/ui/localization';

export function SavedPlaceCardDetailSkeleton({ reduceMotion }: { readonly reduceMotion: boolean }) {
  const { width: windowWidth } = useWindowDimensions();
  const width = Math.min(windowWidth, 480);
  const progress = useSkeletonMotion(reduceMotion);
  const block = (blockWidth: number | `${number}%`, height: number, offsetX = 24, radius = 8) => (
    <SkeletonBlock
      width={blockWidth}
      height={height}
      radius={radius}
      progress={progress}
      sweepWidth={width}
      offsetX={offsetX}
    />
  );
  return (
    <View
      accessible
      accessibilityLabel={translateText('카드 정보를 불러오고 있어요')}
      accessibilityRole="progressbar"
      accessibilityState={{ busy: true }}
      accessibilityLiveRegion="polite"
      style={styles.root}
    >
      <View accessibilityElementsHidden importantForAccessibility="no-hide-descendants">
        {block('100%', 266, 0, 0)}
        <View style={styles.heroCopy}>
          {block(84, 12)}
          <View style={styles.titleRow}>
            {block(Math.min(234, width - 92), 28)}
            {block(28, 28, 40 + Math.min(234, width - 92), 999)}
          </View>
          {block(272, 12)}
          <View style={styles.chips}>
            {block(64, 24)}
            {block(72, 24, 96)}
            {block(56, 24, 176)}
          </View>
        </View>
        <View style={styles.information}>
          {block(148, 18)}
          {[174, 130, 174, 130].map((valueWidth, index) => (
            <View key={index} style={styles.informationRow}>
              {block(76, 12)}
              {block(Math.min(valueWidth, width - 148), 12, 124)}
            </View>
          ))}
        </View>
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1, overflow: 'hidden' },
  heroCopy: { padding: 24, gap: 12 },
  titleRow: { flexDirection: 'row', gap: 16 },
  chips: { flexDirection: 'row', gap: 8 },
  information: { paddingHorizontal: 24, paddingTop: 8, paddingBottom: 24, gap: 16 },
  informationRow: { flexDirection: 'row', gap: 24 },
});
