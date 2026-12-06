import { useEffect, useState, type ReactNode } from 'react';
import { AppState } from 'react-native';
import { useNativeAuth } from '../auth';
import { retainsNaverImportOwner } from '../auth/auth-runtime';
import { NaverImportController } from './import-controller';

/** A route can unmount while its save is unconfirmed. The session belongs to the auth shell. */
export function NaverImportSession({ children, invalidateArchive }: {
  readonly children: (controller: NaverImportController, activation: number) => ReactNode;
  readonly invalidateArchive: () => void;
}) {
  const auth = useNativeAuth();
  const [binding] = useState(() => ({ auth, invalidateArchive }));
  binding.auth = auth;
  binding.invalidateArchive = invalidateArchive;
  const [activation, setActivation] = useState(0);
  const [controller] = useState(() => new NaverImportController({
    owner: () => {
      const current = binding.auth;
      const projection = current.currentPlaceProjectionContext?.();
      if (!projection || !current.naverImportEnabled || !retainsNaverImportOwner(current.state) ||
          current.currentAccessToken() === null) return null;
      return {
        principal: projection,
        dataEpoch: current.currentPlaceDataEpoch?.() ?? null,
      };
    },
    preview: (url, signal) => binding.auth.previewNaverImport?.(url, signal) ?? Promise.resolve({ kind: 'inactive' }),
    resolve: (token, signal) => binding.auth.resolveNaverImport?.(token, signal) ?? Promise.resolve({ kind: 'inactive' }),
    save: (rows, signal) => binding.auth.saveNaverImport?.(rows, signal) ?? Promise.resolve({ kind: 'inactive' }),
    createKey: () => binding.auth.createSavedPlaceLibraryIdempotencyKey(),
    now: Date.now,
    saved: (rows) => {
      binding.invalidateArchive();
      binding.auth.sharedEnrichment?.invalidate([...new Set(rows.flatMap((row) => 'cardId' in row ? [row.cardId] : []))]);
    },
  }));
  useEffect(() => { controller.syncOwner(); }, [auth.placeProjectionContext, auth.placeDataEpoch, auth.state.phase, controller]);
  useEffect(() => {
    if (!auth.naverImportEnabled) return;
    controller.setForeground(AppState.currentState === 'active');
    const subscription = AppState.addEventListener('change', (next) => {
      controller.setForeground(next === 'active');
      if (next === 'active') setActivation((generation) => generation + 1);
    });
    return () => { subscription.remove(); controller.close(); };
  }, [auth.naverImportEnabled, controller]);
  return children(controller, activation);
}
