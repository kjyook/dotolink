import { useEffect, useRef, useState } from 'react';
import { Animated, AppState, Easing, StyleSheet, View } from 'react-native';
import gathered from '../../../assets/squirrel-runner/gathered.webp';
import kick from '../../../assets/squirrel-runner/kick.webp';

/** Suspend decorative motion while the app is not visible. */
export function useSquirrelForeground() {
  const [foreground, setForeground] = useState(AppState.currentState === 'active');
  useEffect(() => {
    const subscription = AppState.addEventListener('change', (state) => {
      setForeground(state === 'active');
    });
    return () => subscription.remove();
  }, []);
  return foreground;
}

/** The approved two drawings share a canvas; no independent limb deformation. */
export function SquirrelRunner({
  size,
  height,
  reducedMotion,
  active = true,
}: {
  size: number;
  height: number;
  reducedMotion: boolean;
  active?: boolean;
}) {
  const foreground = useSquirrelForeground();
  const phase = useRef(new Animated.Value(0)).current;
  const running = active && foreground && !reducedMotion;
  useEffect(() => {
    phase.setValue(0);
    if (!running) return;
    const animation = Animated.loop(
      Animated.timing(phase, {
        toValue: 1,
        duration: 500,
        easing: Easing.linear,
        useNativeDriver: true,
        isInteraction: false,
      }),
      { resetBeforeIteration: true },
    );
    animation.start();
    return () => animation.stop();
  }, [phase, running]);

  // At 230ms swap whole poses. A sub-millisecond boundary avoids a crossfade.
  const gatheredOpacity = phase.interpolate({
    inputRange: [0, 0.4599, 0.46, 1],
    outputRange: [1, 1, 0, 0],
    extrapolate: 'clamp',
  });
  const kickOpacity = phase.interpolate({
    inputRange: [0, 0.4599, 0.46, 1],
    outputRange: [0, 0, 1, 1],
    extrapolate: 'clamp',
  });
  const artwork = {
    width: size,
    height: size,
    // The feet meet the trail at pixel 458 of both 512px source canvases.
    bottom: (-size * (512 - 458)) / 512,
  };
  return (
    <View
      testID="squirrel-runner"
      pointerEvents="none"
      accessible={false}
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
      style={{ width: size, height }}
    >
      <Animated.View
        testID="squirrel-runner-poses"
        style={[
          StyleSheet.absoluteFill,
          {
            transform: [
              { scaleX: -1 },
              {
                translateY: phase.interpolate({
                  inputRange: [0, 0.25, 0.5, 0.75, 1],
                  outputRange: [0, -size * 0.009, -size * 0.018, -size * 0.009, 0],
                }),
              },
            ],
          },
        ]}
      >
        <Animated.Image
          testID="squirrel-runner-gathered"
          source={gathered}
          style={[styles.frame, artwork, { opacity: gatheredOpacity }]}
          resizeMode="contain"
          fadeDuration={0}
          accessible={false}
        />
        <Animated.Image
          testID="squirrel-runner-kick"
          source={kick}
          style={[styles.frame, artwork, { opacity: kickOpacity }]}
          resizeMode="contain"
          fadeDuration={0}
          accessible={false}
        />
      </Animated.View>
    </View>
  );
}

const styles = StyleSheet.create({
  frame: { position: 'absolute', left: 0 },
});
