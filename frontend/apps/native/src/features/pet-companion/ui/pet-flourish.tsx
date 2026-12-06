import { useEffect, useState } from 'react';
import { Animated, Easing, StyleSheet, View } from 'react-native';

import { Text } from '../../../components/ui';
import { PET_COLORS } from './pet-theme';

/** Speech bubble over the pet's head (prototype `.bubble`): pops in, follows the pet, fades out. */
export function PetBubble({ text, size, reducedMotion = false }: Readonly<{ text: string | null; size: number; reducedMotion?: boolean }>) {
  const [shown, setShown] = useState(text);
  const [pop] = useState(() => new Animated.Value(reducedMotion ? 1 : 0));
  useEffect(() => {
    // Reduced Motion (R3): the bubble may show, but it appears and leaves at once without scale or fade.
    if (reducedMotion) {
      pop.setValue(1);
      setShown(text);
      return;
    }
    if (text !== null) {
      setShown(text);
      pop.setValue(0);
      Animated.spring(pop, { toValue: 1, useNativeDriver: true, speed: 20, bounciness: 10 }).start();
      return;
    }
    Animated.timing(pop, { toValue: 0, duration: 160, useNativeDriver: true }).start(({ finished }) => { if (finished) setShown(null); });
  }, [pop, reducedMotion, text]);
  if (shown === null) return null;
  return (
    <Animated.View
      testID="pet-bubble"
      pointerEvents="none"
      accessibilityLiveRegion="polite"
      style={[styles.bubbleWrap, { bottom: size + 6 }, !reducedMotion && { opacity: pop, transform: [{ scale: pop.interpolate({ inputRange: [0, 1], outputRange: [0.8, 1] }) }] }]}
    >
      <View style={styles.bubble}><Text textRole="caption" style={styles.bubbleText}>{shown}</Text></View>
      <View style={styles.tail} />
    </Animated.View>
  );
}

type Particle = Readonly<{ id: string; glyph: string; left: number; dx: number; rot: number; delay: number; duration: number }>;
export type PetBurst = Readonly<{ glyphs: readonly string[]; nonce: number }>;

function Spark({ particle, size, onDone }: Readonly<{ particle: Particle; size: number; onDone: (id: string) => void }>) {
  const [run] = useState(() => new Animated.Value(0));
  useEffect(() => {
    const animation = Animated.sequence([
      Animated.delay(particle.delay),
      Animated.timing(run, { toValue: 1, duration: particle.duration, easing: Easing.bezier(0.2, 0.7, 0.4, 1), useNativeDriver: true }),
    ]);
    animation.start(() => onDone(particle.id));
    return () => animation.stop();
  }, [onDone, particle, run]);
  return (
    <Animated.Text
      style={[styles.spark, {
        left: size * particle.left,
        top: size * 0.26,
        opacity: run.interpolate({ inputRange: [0, 0.18, 1], outputRange: [0, 1, 0] }),
        transform: [
          { translateX: run.interpolate({ inputRange: [0, 1], outputRange: [0, particle.dx] }) },
          { translateY: run.interpolate({ inputRange: [0, 1], outputRange: [0, -46] }) },
          { scale: run.interpolate({ inputRange: [0, 1], outputRange: [0.4, 1.1] }) },
          { rotate: run.interpolate({ inputRange: [0, 1], outputRange: ['0deg', `${particle.rot}deg`] }) },
        ],
      }]}
    >
      {particle.glyph}
    </Animated.Text>
  );
}

/** Rising particles (prototype `burst`): 💛✨ on a pet, ✨🌰 when something is found. */
export function PetBurstLayer({ burst, size }: Readonly<{ burst: PetBurst | null; size: number }>) {
  const [particles, setParticles] = useState<readonly Particle[]>([]);
  useEffect(() => {
    if (burst === null) return;
    setParticles((current) => [
      ...current,
      ...burst.glyphs.map((glyph, index) => ({
        id: `${burst.nonce}:${index}`,
        glyph,
        left: 0.26 + Math.random() * 0.26,
        dx: Math.random() * 52 - 26,
        rot: Math.random() * 60 - 30,
        delay: index * 90,
        duration: 850 + Math.random() * 350,
      })),
    ]);
  }, [burst]);
  const done = useState(() => (id: string) => setParticles((current) => current.filter((particle) => particle.id !== id)))[0];
  if (particles.length === 0) return null;
  return (
    <View pointerEvents="none" style={StyleSheet.absoluteFill}>
      {particles.map((particle) => <Spark key={particle.id} particle={particle} size={size} onDone={done} />)}
    </View>
  );
}

/** Spinning ring while the pet is off finding something (prototype `.spinring`). */
export function PetWorkingRing({ active }: Readonly<{ active: boolean }>) {
  const [spin] = useState(() => new Animated.Value(0));
  useEffect(() => {
    if (!active) return;
    spin.setValue(0);
    const loop = Animated.loop(Animated.timing(spin, { toValue: 1, duration: 1000, easing: Easing.linear, useNativeDriver: true }));
    loop.start();
    return () => loop.stop();
  }, [active, spin]);
  if (!active) return null;
  return (
    <Animated.View
      testID="pet-working-ring"
      pointerEvents="none"
      style={[styles.ring, { transform: [{ rotate: spin.interpolate({ inputRange: [0, 1], outputRange: ['0deg', '360deg'] }) }] }]}
    />
  );
}

const styles = StyleSheet.create({
  bubbleWrap: { position: 'absolute', left: -60, right: -60, alignItems: 'center' },
  bubble: {
    backgroundColor: PET_COLORS.action,
    borderRadius: 13,
    paddingHorizontal: 11,
    paddingVertical: 7,
    shadowColor: '#000',
    shadowOpacity: 0.25,
    shadowRadius: 8,
    shadowOffset: { width: 0, height: 4 },
  },
  bubbleText: { color: '#FFF8EC', fontSize: 11.5, lineHeight: 16, fontWeight: '700' },
  tail: {
    width: 0,
    height: 0,
    borderLeftWidth: 5,
    borderRightWidth: 5,
    borderTopWidth: 5,
    borderLeftColor: 'transparent',
    borderRightColor: 'transparent',
    borderTopColor: PET_COLORS.action,
  },
  spark: { position: 'absolute', fontSize: 14 },
  ring: {
    position: 'absolute',
    top: -5,
    left: -5,
    right: -5,
    bottom: -5,
    borderRadius: 999,
    borderWidth: 2.5,
    borderColor: 'transparent',
    borderTopColor: PET_COLORS.action,
    borderRightColor: PET_COLORS.action,
  },
});
