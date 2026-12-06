import { useEffect, useId, useRef, useState } from 'react';
import {
  AccessibilityInfo,
  Animated,
  AppState,
  Easing,
  StyleSheet,
  View,
  type DimensionValue,
} from 'react-native';
import { placeCandidateTokens } from '@pinpop/design-system/tokens';

/** One non-interactive clock per loading surface, shared by all of its blocks. */
export function useSkeletonMotion(reduceMotion?: boolean, active = true): Animated.Value | null {
  const [systemReduceMotion, setSystemReduceMotion] = useState(true);
  const [foreground, setForeground] = useState(AppState.currentState === 'active');
  const progress = useRef(new Animated.Value(0)).current;

  useEffect(() => {
    if (reduceMotion !== undefined) return;
    let mounted = true;
    let changed = false;
    const subscription = AccessibilityInfo.addEventListener('reduceMotionChanged', (value) => {
      changed = true;
      if (mounted) setSystemReduceMotion(value);
    });
    void AccessibilityInfo.isReduceMotionEnabled()
      .then((value) => {
        if (mounted && !changed) setSystemReduceMotion(value);
      })
      .catch(() => {});
    return () => {
      mounted = false;
      subscription.remove();
    };
  }, [reduceMotion]);

  useEffect(() => {
    const subscription = AppState.addEventListener('change', (state) => {
      setForeground(state === 'active');
    });
    return () => subscription.remove();
  }, []);

  const animate = active && foreground && !(reduceMotion ?? systemReduceMotion);
  useEffect(() => {
    progress.setValue(0);
    if (!animate) return;
    const animation = Animated.loop(
      Animated.sequence([
        Animated.timing(progress, {
          toValue: 1,
          duration: 1350,
          easing: Easing.linear,
          isInteraction: false,
          useNativeDriver: true,
        }),
        Animated.delay(250),
      ]),
    );
    animation.start();
    return () => animation.stop();
  }, [animate, progress]);
  return animate ? progress : null;
}

export function SkeletonBlock({
  width,
  height,
  radius = 8,
  progress,
  sweepWidth,
  offsetX = 0,
}: {
  readonly width: DimensionValue;
  readonly height: number;
  readonly radius?: number;
  readonly progress: Animated.Value | null;
  readonly sweepWidth: number;
  readonly offsetX?: number;
}) {
  const gradientId = useId();
  // Keep platform SVG loading at the render boundary, like the existing app icons.
  const {
    default: Svg,
    Defs,
    LinearGradient,
    Rect,
    Stop,
  } = require('react-native-svg') as typeof import('react-native-svg');
  return (
    <View
      accessible={false}
      pointerEvents="none"
      style={[styles.block, { width, height, borderRadius: radius }]}
    >
      {progress === null ? null : (
        <Animated.View
          style={[
            styles.highlight,
            {
              transform: [
                {
                  translateX: progress.interpolate({
                    inputRange: [0, 1],
                    outputRange: [-190 - offsetX, sweepWidth - offsetX],
                  }),
                },
              ],
            },
          ]}
        >
          <Svg width={190} height="100%">
            <Defs>
              <LinearGradient id={gradientId} x1="0%" y1="0%" x2="100%" y2="0%">
                <Stop offset="0" stopColor="#FFFFFF" stopOpacity={0} />
                <Stop offset="0.5" stopColor="#FFFFFF" stopOpacity={0.72} />
                <Stop offset="1" stopColor="#FFFFFF" stopOpacity={0} />
              </LinearGradient>
            </Defs>
            <Rect width="100%" height="100%" fill={`url(#${gradientId})`} />
          </Svg>
        </Animated.View>
      )}
    </View>
  );
}

const styles = StyleSheet.create({
  block: {
    backgroundColor: placeCandidateTokens.disabledSurface,
    flexShrink: 0,
    maxWidth: '100%',
    overflow: 'hidden',
  },
  highlight: { position: 'absolute', top: 0, bottom: 0, left: 0, width: 190 },
});
