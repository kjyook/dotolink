import { createContext, useContext, useEffect, useRef, useState, type ReactNode } from 'react';
import { AccessibilityInfo, Animated, AppState, Easing } from 'react-native';

const FeedbackMotionContext = createContext(false);

/** App-local presentation preference; never owns feature state or loading progress. */
export function FeedbackMotionProvider({ children }: { children: ReactNode }) {
  const [reduced, setReduced] = useState(true);
  const [foreground, setForeground] = useState(AppState.currentState === 'active');
  useEffect(() => {
    let alive = true;
    let changed = false;
    const reduce = AccessibilityInfo.addEventListener('reduceMotionChanged', value => {
      changed = true;
      if (alive) setReduced(value);
    });
    void AccessibilityInfo.isReduceMotionEnabled().then(value => {
      if (alive && !changed) setReduced(value);
    }, () => undefined);
    const app = AppState.addEventListener('change', state => { if (alive) setForeground(state === 'active'); });
    return () => { alive = false; reduce.remove(); app.remove(); };
  }, []);
  return <FeedbackMotionContext.Provider value={!reduced && foreground}>{children}</FeedbackMotionContext.Provider>;
}

export const useFeedbackMotionEnabled = () => useContext(FeedbackMotionContext);

/** A cancelled close cannot unmount a newer presentation. Inactive owners disappear immediately. */
export function useFeedbackPresence(visible: boolean, enter: number, exit: number, active = true) {
  const enabled = useFeedbackMotionEnabled() && active;
  const [present, setPresent] = useState(visible);
  const progress = useRef(new Animated.Value(0)).current;
  useEffect(() => {
    let current = true;
    if (visible && active) setPresent(true);
    if (!enabled) {
      progress.setValue(visible && active ? 1 : 0);
      setPresent(visible && active);
      return;
    }
    const animation = Animated.timing(progress, {
      toValue: visible ? 1 : 0,
      duration: visible ? enter : exit,
      easing: Easing.bezier(0.2, 0, 0, 1),
      useNativeDriver: true,
      isInteraction: false,
    });
    animation.start(({ finished }) => { if (current && finished && !visible) setPresent(false); });
    return () => { current = false; animation.stop(); };
  }, [active, enabled, enter, exit, progress, visible]);
  return { present: active && (visible || present), progress };
}
