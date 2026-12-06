import { useEffect, useRef } from 'react';
import { Platform } from 'react-native';

/** Reports existing modal occupancy only; never completes a domain action. */
export function useMapModalPresentation(visible: boolean, onBusyChange?: (busy: boolean) => void) {
  const latest = useRef({ visible, onBusyChange });
  latest.current = { visible, onBusyChange };
  const requested = useRef(false);
  const mounted = useRef(true);
  const reported = useRef<{ callback: typeof onBusyChange; busy: boolean } | null>(null);
  const report = (busy: boolean) => {
    const callback = latest.current.onBusyChange;
    if (reported.current !== null && reported.current.callback === callback && reported.current.busy === busy) return;
    reported.current = { callback, busy }; callback?.(busy);
  };
  useEffect(() => {
    if (!onBusyChange) return;
    if (visible) { requested.current = true; report(true); }
    else if (!requested.current || Platform.OS !== 'ios') {
      requested.current = false; report(false);
    }
  }, [visible, onBusyChange]);
  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; report(false); };
  }, []);
  return {
    onShow: () => {
      if (!mounted.current || !latest.current.visible) return;
      requested.current = true; report(true);
    },
    onDismiss: () => {
      if (!mounted.current || latest.current.visible) return;
      requested.current = false; report(false);
    },
  };
}
