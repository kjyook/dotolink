import { useEffect, useLayoutEffect, useState } from 'react';
import { AppState, Platform } from 'react-native';
import type { useNativeAuth } from '../auth';
import { bindAndroidNaverShare, type AndroidNaverImportEntry } from '../share-intent/naver-import-entry';
import type { NaverImportController } from './import-controller';

export function NaverImportSharedEntry({
  auth, available, activation, pending, controller, onConsume, onNavigate,
}: {
  readonly auth: Pick<ReturnType<typeof useNativeAuth>, 'notificationPrincipalEpoch' | 'placeProfile' |
    'savedPlacePrincipalEpoch' | 'state' | 'consumeNaverImportHandoff'>;
  readonly available: boolean;
  readonly activation: number;
  readonly pending: AndroidNaverImportEntry | null;
  readonly controller: NaverImportController;
  readonly onConsume: (revision: number) => void;
  readonly onNavigate: () => void;
}) {
  const [gate] = useState(() => ({ available, onConsume, onNavigate }));
  useLayoutEffect(() => {
    Object.assign(gate, { available, onConsume, onNavigate });
    return () => { gate.available = false; };
  }, [available, onConsume, onNavigate, gate]);
  useEffect(() => {
    const canOpen = () => gate.available && AppState.currentState === 'active' && controller.canOpenShared();
    if (!available || !canOpen()) return;
    if (Platform.OS === 'android' && pending !== null) {
      const bound = bindAndroidNaverShare(pending, auth.notificationPrincipalEpoch, auth.placeProfile, auth.state.phase);
      if (bound === null) gate.onConsume(pending.revision);
      else if (controller.open(bound.url)) {
        gate.onConsume(bound.revision);
        gate.onNavigate();
      }
      return;
    }
    if (Platform.OS !== 'ios') return;
    let cancelled = false;
    const eligible = () => !cancelled && canOpen();
    void auth.consumeNaverImportHandoff?.(eligible, (result) => {
      if (!eligible()) return false;
      const opened = result.kind === 'ready' ? controller.open(result.url) : controller.openForReshare();
      if (opened) gate.onNavigate();
      return opened;
    });
    return () => { cancelled = true; };
  }, [auth.notificationPrincipalEpoch, auth.placeProfile, auth.savedPlacePrincipalEpoch, auth.state.phase,
    activation, controller, pending, available, gate]);
  return null;
}
