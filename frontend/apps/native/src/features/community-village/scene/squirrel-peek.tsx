import type { ComponentType, ReactNode } from 'react';
import { Image, StyleSheet, View } from 'react-native';
import Animated, { useAnimatedStyle, type SharedValue } from 'react-native-reanimated';
import { SQUIRREL_ART_SIZE, SQUIRREL_SPOTS } from '../model/art';
import { toScreen, type Projection } from '../model/projection';
import { squirrelPose } from '../model/reactions';
import { VILLAGE_SQUIRREL, VILLAGE_SQUIRREL_SOURCE } from './assets';

export interface SquirrelRendererProps {
  readonly source: { readonly key: string; readonly module: number };
  readonly enabled: boolean;
  readonly fallback: ReactNode;
}
export type SquirrelRenderer = ComponentType<SquirrelRendererProps>;

/** The squirrel's feet sit at 93% of the square artwork (same framing as the prototype). */
const FEET = 0.93;

/** One squirrel rising from behind a bush; everything below the bush line is clipped away. */
export function SquirrelPeek({
  projection,
  spot,
  startMs,
  sceneMs,
  reduced,
  renderer: Renderer,
}: {
  readonly projection: Projection;
  readonly spot: number;
  readonly startMs: number;
  readonly sceneMs: SharedValue<number>;
  readonly reduced: boolean;
  readonly renderer?: SquirrelRenderer;
}) {
  const place = SQUIRREL_SPOTS[spot]!;
  const size = SQUIRREL_ART_SIZE * projection.scale;
  const feet = toScreen(projection, place.x, place.y), clip = toScreen(projection, place.x, place.clipY);
  const artTop = feet.y - FEET * size - (clip.y - size);
  const motion = useAnimatedStyle(() => {
    const pose = squirrelPose(sceneMs.value - startMs, reduced);
    return {
      opacity: pose.visible ? 1 : 0,
      transform: [{ translateY: (1 - pose.lift) * size * 1.05 }, { rotate: `${pose.tilt}deg` }],
    };
  });
  const still = <Image source={VILLAGE_SQUIRREL} resizeMode="contain" style={StyleSheet.absoluteFill} accessible={false} />;
  return (
    <View
      pointerEvents="none"
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
      testID="village-squirrel"
      style={[styles.clip, { left: feet.x - size / 2, top: clip.y - size, width: size, height: size }]}
    >
      <Animated.View style={[styles.art, { top: artTop, width: size, height: size }, motion]}>
        {Renderer && !reduced ? <Renderer source={VILLAGE_SQUIRREL_SOURCE} enabled fallback={still} /> : still}
      </Animated.View>
    </View>
  );
}

const styles = StyleSheet.create({
  clip: { position: 'absolute', overflow: 'hidden' },
  // Tilt around the feet like the prototype, not around the image center.
  art: { position: 'absolute', left: 0, transformOrigin: '50% 93%' },
});
