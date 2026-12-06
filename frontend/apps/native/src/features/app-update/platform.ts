import React, { type ReactNode } from 'react';
import { Platform } from 'react-native';
import { AppUpdateGate } from './update-gate';
import { bindInstalledUpdatePolicy } from './policy-store';
import { readNativePublicApiOrigin } from '../auth';
import { UpdatePolicyController } from './policy-controller';
import { requestClientReleasePolicy, type PolicyFetch } from './policy-request';

const dismissalKey = 'pinpop.ios-release-policy.dismissal.v1';
let processController: UpdatePolicyController | null = null;
export function installedUpdatePolicyController(): UpdatePolicyController | null {
  if (processController) return processController;
  if (Platform.OS !== 'ios') return null;
  let origin: string;
  try {
    origin = readNativePublicApiOrigin(process.env.EXPO_PUBLIC_PINPOP_API_BASE_URL);
  } catch {
    return null;
  } // No policy endpoint can be queried; preserve existing auth configuration handling.
  // Lazy platform bindings keep Android and configuration failure free of iOS policy side effects.
  const { nativeApplicationVersion } =
    require('expo-application') as typeof import('expo-application');
  const { fetch: expoFetch } = require('expo/fetch') as typeof import('expo/fetch');
  const AsyncStorage = (
    require('@react-native-async-storage/async-storage') as typeof import('@react-native-async-storage/async-storage')
  ).default;
  processController = new UpdatePolicyController({
    platform: Platform.OS,
    installedVersion: nativeApplicationVersion,
    monotonic: () => performance.now(),
    wallClock: Date.now,
    diagnostic: (code) => console.info('[ios-release-policy]', code),
    storage: {
      read: () => AsyncStorage.getItem(dismissalKey),
      write: (value) => AsyncStorage.setItem(dismissalKey, value),
    },
    request: (signal) => requestClientReleasePolicy(origin, expoFetch as PolicyFetch, signal),
  });
  bindInstalledUpdatePolicy(processController);
  return processController;
}

export function InstalledAppUpdateGate({ children }: { children: ReactNode }) {
  const controller = installedUpdatePolicyController();
  if (!controller) return React.createElement(React.Fragment, null, children);
  return React.createElement(AppUpdateGate, { controller, children });
}
