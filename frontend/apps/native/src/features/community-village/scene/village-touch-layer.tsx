import { useMemo } from 'react';
import { Pressable, StyleSheet, View, type AccessibilityActionEvent, type GestureResponderEvent } from 'react-native';
import type { Projection } from '../model/projection';
import { hitTest, touchArea, visibleTargets, type VillageTarget } from '../model/targets';
import { translateText } from '../../../components/ui/localization';

const ACTIVATE = [{ name: 'activate' as const }];

/**
 * One touch surface resolves every tap through the pure priority hit test. Per-target
 * accessibility elements only take screen-reader activation and never receive touches,
 * so they cannot become a second path around the priority rules.
 */
export function VillageTouchLayer({
  projection,
  onTarget,
}: {
  readonly projection: Projection;
  readonly onTarget: (target: VillageTarget) => void;
}) {
  const targets = useMemo(() => visibleTargets(projection), [projection]);
  const press = (event: GestureResponderEvent) => {
    const target = hitTest(projection, event.nativeEvent.locationX, event.nativeEvent.locationY);
    if (target) onTarget(target);
  };
  return (
    <View style={StyleSheet.absoluteFill} testID="village-touch-layer">
      <View accessible accessibilityLabel={translateText('도토리 마을')} style={styles.summary} pointerEvents="none" />
      <Pressable accessible={false} style={StyleSheet.absoluteFill} onPress={press} testID="village-touch-surface" />
      {targets.map((target) => {
        const area = touchArea(projection, target);
        const box =
          area.kind === 'circle'
            ? { left: area.x - area.r, top: area.y - area.r, width: area.r * 2, height: area.r * 2 }
            : { left: area.x, top: area.y, width: area.w, height: area.h };
        return (
          <View
            key={target.id}
            testID={`village-target-${target.id}`}
            accessible
            accessibilityRole="button"
            accessibilityLabel={translateText(target.label)}
            accessibilityActions={ACTIVATE}
            onAccessibilityAction={(event: AccessibilityActionEvent) => {
              if (event.nativeEvent.actionName === 'activate') onTarget(target);
            }}
            pointerEvents="none"
            style={[styles.target, box]}
          />
        );
      })}
    </View>
  );
}

const styles = StyleSheet.create({
  summary: { position: 'absolute', left: 0, top: 0, width: 1, height: 1 },
  target: { position: 'absolute' },
});
