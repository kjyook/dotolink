import { useEffect, useMemo, useRef } from 'react';
import { Animated, Easing, StyleSheet, View } from 'react-native';
import { nativeLightTokens } from '@pinpop/design-system/native';
import { feedbackTokens } from './feedback-tokens';
import { useFeedbackMotionEnabled } from './feedback-motion';

export interface CheckboxMarkProps { readonly checked: boolean; readonly mixed?: boolean; readonly disabled?: boolean }

/** Visual only: the existing parent Pressable retains checkbox semantics and a >=44pt target. */
export function CheckboxMark({ checked, mixed = false, disabled = false }: CheckboxMarkProps) {
  const enabled = useFeedbackMotionEnabled();
  const progress = useRef(new Animated.Value(checked ? 1 : 0)).current;
  const previous = useRef(checked);
  useEffect(() => {
    const draw = checked && !previous.current && enabled && !mixed;
    previous.current = checked;
    if (!draw) { progress.setValue(checked ? 1 : 0); return; }
    progress.setValue(0);
    const animation = Animated.timing(progress, {
      toValue: 1, duration: feedbackTokens.duration.check,
      easing: Easing.bezier(0.2, 0, 0, 1), useNativeDriver: false, isInteraction: false,
    });
    animation.start();
    return () => animation.stop();
  }, [checked, enabled, mixed, progress]);
  return <View accessible={false} importantForAccessibility="no-hide-descendants" pointerEvents="none"
    style={[styles.box, (checked || mixed) && styles.selected, disabled && styles.disabled]}>
    {mixed ? <View style={styles.dash} /> : checked ? <CheckStroke progress={progress} /> : null}
  </View>;
}

function CheckStroke({ progress }: { progress: Animated.Value }) {
  const { default: Svg, Path } = require('react-native-svg') as typeof import('react-native-svg');
  const AnimatedPath = useMemo(() => Animated.createAnimatedComponent(Path), [Path]);
  // Exact path from assets/feedback-check.svg (Figma FiCheck), kept inline to draw the stroke.
  const length = 20.75;
  return <Svg width={22} height={22} viewBox="0 0 22 22" fill="none" accessible={false}>
    <AnimatedPath d="M18.3333 5.5L8.25 15.5833L3.66667 11" stroke="white" strokeWidth={2}
      strokeLinecap="round" strokeLinejoin="round" strokeDasharray={[length, length]}
      strokeDashoffset={progress.interpolate({ inputRange: [0, 1], outputRange: [length, 0] })} />
  </Svg>;
}

const styles = StyleSheet.create({
  box: { width: feedbackTokens.checkbox.size, height: feedbackTokens.checkbox.size,
    borderRadius: feedbackTokens.checkbox.radius, borderWidth: feedbackTokens.checkbox.border,
    borderColor: feedbackTokens.checkbox.outline, backgroundColor: feedbackTokens.surface,
    alignItems: 'center', justifyContent: 'center', flexShrink: 0 },
  selected: { backgroundColor: nativeLightTokens.color.primary, borderColor: nativeLightTokens.color.primary },
  disabled: { opacity: 0.45 },
  dash: { width: 14, height: 2, borderRadius: 1, backgroundColor: feedbackTokens.surface },
});
