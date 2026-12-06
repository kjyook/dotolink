import { useCallback, useState, type ReactNode } from 'react';
import { useNativeAuth } from '../features/auth';
import {
  useNativeNotificationRegistration,
  useNativeShareGrantRegistration,
  type NativeNotificationRegistrationController,
  type NativeShareGrantRegistrationController,
} from '../features/extraction-jobs';

export interface NativeExtractionRegistrationState {
  readonly notificationRegistration: NativeNotificationRegistrationController;
  readonly shareRegistration: NativeShareGrantRegistrationController;
}
interface RegistrationProps {
  readonly children: (state: NativeExtractionRegistrationState) => ReactNode;
}
const inactive: NativeExtractionRegistrationState = {
  notificationRegistration: { status: 'unavailable', deviceRegistrationId: null, bindingReady: true, enable: () => undefined, disable: () => undefined },
  shareRegistration: { status: 'idle', canRetry: false, retry: () => undefined },
};

/** Registration belongs to the authenticated app, not a particular screen. */
export function NativeExtractionRegistration({ children, enabled = true }: RegistrationProps & { readonly enabled?: boolean }) {
  return enabled ? <ActiveRegistration>{children}</ActiveRegistration> : children(inactive);
}

function ActiveRegistration({ children }: RegistrationProps) {
  const auth = useNativeAuth();
  const enabled = process.env.EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED === '1';
  const authenticated = auth.state.phase === 'authenticated';
  const clearLocalCredential = ['anonymous', 'logging-out', 'withdrawing', 'deletion-pending'].includes(auth.state.phase);
  const common = { authenticated, clearLocalCredential, principalEpoch: auth.principalBindingEpoch, sessionReady: auth.savedPlaceRuntimeActive };
  // A bounded share installation reset rotates the native installation; the notification owner re-registers on it.
  const [installationEpoch, setInstallationEpoch] = useState(0);
  const onInstallationReset = useCallback(() => setInstallationEpoch(value => value + 1), []);
  const notificationRegistration = useNativeNotificationRegistration({
    hybridCompletion: auth.placeProfile === 'NAVER_V1',
    ...common,
    installationEpoch,
    enabled: enabled && process.env.EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED === '1',
    put: auth.putExtractionNotificationDevice,
    remove: auth.deleteExtractionNotificationDevice,
  });
  const shareRegistration = useNativeShareGrantRegistration({
    ...common, enabled,
    bindingReady: notificationRegistration.bindingReady,
    storageReady: notificationRegistration.storageReady,
    deviceRegistrationId: notificationRegistration.deviceRegistrationId,
    deviceClientGeneration: notificationRegistration.confirmedBinding?.clientGeneration ?? null,
    issue: auth.issueShareIngestionGrant,
    onInstallationReset,
    bindingEpoch: notificationRegistration.bindingEpoch,
  });
  return children({ notificationRegistration, shareRegistration });
}
