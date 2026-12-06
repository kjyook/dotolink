import { useEffect, useState } from 'react';
import { AppState, type AppStateStatus } from 'react-native';
import { useFrameCallback, useSharedValue } from 'react-native-reanimated';
import { anchoredWallMs } from '../model/clock';

function useForeground() {
  const read = (state: AppStateStatus | null | undefined) => state === 'active';
  const [foreground, setForeground] = useState(() => read(AppState.currentState));
  useEffect(() => {
    const subscription = AppState.addEventListener('change', (state) => setForeground(read(state)));
    setForeground(read(AppState.currentState));
    return () => subscription.remove();
  }, []);
  return foreground;
}

/**
 * Scene clock on the UI thread. It runs only while the village is shown and the app is in the
 * foreground; every (re)start re-anchors to the wall clock so the day continues where it would be.
 */
export function useVillageClock(active: boolean) {
  const foreground = useForeground();
  const running = active && foreground;
  const wallAnchor = useSharedValue(Date.now());
  const frameAnchor = useSharedValue(-1);
  const sceneMs = useSharedValue(Date.now());
  const frame = useFrameCallback((info) => {
    'worklet';
    if (frameAnchor.value < 0) frameAnchor.value = info.timestamp;
    sceneMs.value = anchoredWallMs(wallAnchor.value, frameAnchor.value, info.timestamp);
  }, false);
  useEffect(() => {
    if (running) {
      const now = Date.now();
      wallAnchor.value = now;
      frameAnchor.value = -1;
      sceneMs.value = now;
    }
    frame.setActive(running);
    return () => frame.setActive(false);
  }, [running]);
  return { sceneMs, running };
}
