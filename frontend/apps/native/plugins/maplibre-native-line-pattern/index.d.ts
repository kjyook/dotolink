import type { ExpoConfig } from 'expo/config';

export interface LocalPackageIdentity {
  readonly url: string;
  readonly tag: '6.26.0-pinpop.1';
  readonly commit: string;
  readonly tree: string;
}

export function inspectArchiveEntries(
  archive: Uint8Array,
  expected: { readonly entryCount: number; readonly entryNamesSha256: string },
): readonly string[];

export function materializeNativeMapLibrePackage(
  packageRoot: string,
  vendorRoot?: string,
): LocalPackageIdentity;

export function localMapLibreSpmSpec(packageRoot: string): string;
export function installQuotedNativeBundlePath<T>(project: T): T;
export function installExpoConstantsPathSupport(podfile: string): string;

export function withNativeMapLibreLinePattern(config: ExpoConfig): ExpoConfig;
