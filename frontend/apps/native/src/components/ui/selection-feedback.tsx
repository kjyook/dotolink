import { useEffect, useRef, type ReactNode } from 'react';
import { Animated, Easing } from 'react-native';
import { useFeedbackMotionEnabled } from './feedback-motion';
import { feedbackTokens } from './feedback-tokens';

/** Animate only a changed selection, not initial reads or remounts. */
export function SelectionFeedback({ selected, ready = true, children }: { selected: boolean; ready?: boolean; children: ReactNode }) {
  const enabled = useFeedbackMotionEnabled();
  const previous = useRef(selected);
  const wasReady = useRef(ready);
  const scale = useRef(new Animated.Value(1)).current;
  useEffect(() => {
    const changed = ready && wasReady.current && previous.current !== selected;
    previous.current = selected;
    wasReady.current = ready;
    if (!enabled || !changed) { scale.setValue(1); return; }
    const step = (toValue: number, duration: number) => Animated.timing(scale, {
      toValue, duration, easing: Easing.bezier(0.2, 0, 0, 1), useNativeDriver: true, isInteraction: false,
    });
    const animation = selected
      ? Animated.sequence([step(1.16, 80), step(1, feedbackTokens.duration.favorite - 80)])
      : step(1, 120);
    animation.start();
    return () => animation.stop();
  }, [enabled, ready, scale, selected]);
  return <Animated.View pointerEvents="none" style={{ transform: [{ scale }] }}>{children}</Animated.View>;
}
