import { useEffect, useRef, useState } from 'react';
import { AccessibilityInfo, Animated, Easing, StyleSheet, View } from 'react-native';
import footprints from '../../../assets/squirrel-progress/footprints.json';
import { SquirrelRunner, useSquirrelForeground } from './squirrel-runner';
import { SquirrelTrail } from './squirrel-trail';

export function squirrelProgressGeometry(width: number, position: number) {
  const bounded = Math.max(0, Math.min(1, Number.isFinite(position) ? position : 0));
  const sceneWidth = Math.max(64, Number.isFinite(width) ? width : 64);
  return {
    width: sceneWidth,
    squirrelLeft: (sceneWidth - 64) * bounded,
    filledCount: Math.floor(bounded * 12),
    footprints: Array.from({ length: 12 }, (_, index) => ({
      left: ((sceneWidth - 15) * index) / 11 + 1.5,
      top: index % 2 === 0 ? 78 : 77,
    })),
  };
}

export function useSquirrelReducedMotion() {
  const [reduced, setReduced] = useState(true);
  useEffect(() => {
    let alive = true;
    let changed = false;
    void AccessibilityInfo.isReduceMotionEnabled().then(
      (value) => {
        if (alive && !changed) setReduced(value);
      },
      () => undefined,
    );
    const subscription = AccessibilityInfo.addEventListener('reduceMotionChanged', (value) => {
      changed = true;
      if (alive) setReduced(value);
    });
    return () => {
      alive = false;
      subscription.remove();
    };
  }, []);
  return reduced;
}

/** App-local determinate artwork. Extraction owns the meaning of each position. */
export function SquirrelProgress({
  position,
  reducedMotion,
  active = true,
  width: initialWidth = 350,
}: {
  position: number;
  reducedMotion: boolean;
  active?: boolean;
  width?: number;
}) {
  const { SvgXml } = require('react-native-svg') as typeof import('react-native-svg');
  const [width, setWidth] = useState(initialWidth);
  const foreground = useSquirrelForeground();
  const progress = useRef(new Animated.Value(position)).current;
  const previous = useRef(position);
  const geometry = squirrelProgressGeometry(width, position);
  useEffect(() => {
    // COMPLETE must already show all twelve footprints throughout the 1.1s hold.
    if (reducedMotion || !foreground || !active || position === 1 || position === 0) {
      progress.setValue(position);
      previous.current = position;
      return;
    }
    const animation = Animated.timing(progress, {
      toValue: position,
      duration: 2_000 * Math.abs(position - previous.current),
      easing: Easing.linear,
      useNativeDriver: false,
      isInteraction: false,
    });
    previous.current = position;
    animation.start();
    return () => animation.stop();
  }, [active, foreground, position, progress, reducedMotion]);
  return (
    <View
      testID="squirrel-progress"
      accessible={false}
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
      style={styles.scene}
      onLayout={(event) => setWidth(event.nativeEvent.layout.width)}
    >
      <SquirrelTrail width={geometry.width} style={styles.trail} />
      {geometry.footprints.map((paw, index) => (
        <View
          key={index}
          testID={`squirrel-footprint-${index}`}
          style={[styles.paw, { left: paw.left, top: paw.top, transform: [{ rotate: '102deg' }] }]}
        >
          <SvgXml xml={footprints.empty[index]!} width={11} height={11} />
          <Animated.View
            testID={`squirrel-filled-footprint-${index}`}
            style={[
              StyleSheet.absoluteFill,
              {
                opacity: progress.interpolate({
                  inputRange: [0, (index + 1) / 12 - 0.001, (index + 1) / 12, 1.001],
                  outputRange: [0, 0, 0.88, 0.88],
                  extrapolate: 'clamp',
                }),
              },
            ]}
          >
            <SvgXml xml={footprints.filled[index]!} width={11} height={11} />
          </Animated.View>
        </View>
      ))}
      <Animated.View
        testID="squirrel-progress-runner"
        style={[
          styles.runner,
          {
            transform: [
              {
                translateX: progress.interpolate({
                  inputRange: [0, 1],
                  outputRange: [0, geometry.width - 64],
                }),
              },
            ],
          },
        ]}
      >
        <SquirrelRunner
          size={64}
          height={50}
          reducedMotion={reducedMotion}
          active={active && position < 1}
        />
      </Animated.View>
    </View>
  );
}
const styles = StyleSheet.create({
  scene: { width: '100%', height: 104 },
  trail: {
    position: 'absolute',
    top: 76,
    left: 0,
    right: 0,
  },
  paw: { position: 'absolute', width: 11, height: 11, opacity: 0.88 },
  runner: { position: 'absolute', left: 0, top: 26, width: 64, height: 50 },
});
