import { requireNativeModule, requireNativeView } from 'expo';
import type { ComponentType } from 'react';
import type { ViewProps } from 'react-native';

export interface ShareInstallation {
  readonly installationId: string;
  readonly installationGeneration: string;
}

export interface ShareGrantPublication {
  readonly grant: string;
  readonly generation: number;
  readonly expiresAt: string;
}

export interface ShareGrantMetadata {
  readonly generation: number;
  readonly expiresAt: string;
  readonly deviceRegistrationId: string | null;
}

export interface DeviceRegistrationMetadata {
  readonly deviceRegistrationId: string;
  readonly clientGeneration: number;
  readonly bodyVerifier: string;
}

interface PinPopShareIngestionNativeModule {
  prepareInstallation(): Promise<ShareInstallation>;
  commitGrantMutation(canonicalJson: string, grant: ShareGrantPublication): Promise<boolean>;
  readGrantMetadata(): Promise<ShareGrantMetadata | null>;
  clearSharedState(): Promise<void>;
  resetShareInstallation(): Promise<void>;
  readLastCommittedGrantGeneration(): Promise<number | null>;
  writeGrantMutationJournal(canonicalJson: string): Promise<void>;
  readGrantMutationJournal(): Promise<string | null>;
  writeDeviceMutationJournal(canonicalJson: string): Promise<void>;
  readDeviceMutationJournal(): Promise<string | null>;
  commitDeviceRegistrationMutation(
    canonicalJson: string,
    metadata: DeviceRegistrationMetadata,
  ): Promise<boolean>;
  commitDeviceRevocationMutation(canonicalJson: string): Promise<boolean>;
  readDeviceRegistrationMetadata(): Promise<DeviceRegistrationMetadata | null>;
  readDeviceGenerationHighWater(): Promise<number | null>;
  writeNotificationPreference(enabled: boolean): Promise<void>;
  readNotificationPreference(): Promise<boolean | null>;
  prepareImportInstallation(): Promise<string>;
  readImportBinding(): Promise<{ kind: 'current'; bindingJson: string } | { kind: 'corrupt' } | null>;
  transitionImportBinding(expected: string | null, next: string, mode: 'drop' | 'keep' | 'claimAnonymous'): Promise<boolean>;
  peekImportHandoff(binding: string): Promise<{ kind: 'pending'; slotJson: string } | { kind: 'reshare' } | null>;
  hasImportHandoff(binding: string): Promise<boolean>;
  consumeImportHandoff(handoffId: string, binding: string): Promise<boolean>;
}

export default requireNativeModule<PinPopShareIngestionNativeModule>('PinPopShareIngestion');

interface OnboardingShareNativeModule {
  openNotificationSettings(): Promise<void>;
  present(requestID: string, height: number): Promise<void>;
  dismiss(requestID: string): Promise<void>;
}
export function openOnboardingNotificationSettings(): Promise<void> {
  return requireNativeModule<OnboardingShareNativeModule>(
    'PinPopOnboardingShare',
  ).openNotificationSettings();
}
type OnboardingSheetConfigurationProps = ViewProps & { readonly sheetHeight: number };
let onboardingSheetView: ComponentType<OnboardingSheetConfigurationProps> | undefined;
export function getOnboardingSheetConfigurationView() {
  return (onboardingSheetView ??=
    requireNativeView<OnboardingSheetConfigurationProps>('PinPopOnboardingShare'));
}
export function presentOnboardingShare(requestID: string, height: number): Promise<void> {
  return requireNativeModule<OnboardingShareNativeModule>('PinPopOnboardingShare').present(
    requestID,
    height,
  );
}
export function dismissOnboardingShare(requestID: string): Promise<void> {
  return requireNativeModule<OnboardingShareNativeModule>('PinPopOnboardingShare').dismiss(
    requestID,
  );
}
