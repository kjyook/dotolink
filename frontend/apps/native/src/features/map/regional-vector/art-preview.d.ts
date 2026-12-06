import type { ArtRegionId } from './regions';
export interface ArtPreview { readonly origin: string; readonly start: ArtRegionId }
export interface ArtPreviewEnvironment {
  readonly EXPO_PUBLIC_PINPOP_ART_SOURCE?: string;
  readonly EXPO_PUBLIC_PINPOP_ART_PREVIEW_ORIGIN?: string;
  readonly EXPO_PUBLIC_PINPOP_ART_PREVIEW_REGION?: string;
  readonly EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO?: string;
  readonly PINPOP_NATIVE_BUILD_TARGET?: string;
  readonly EAS_BUILD?: string;
  readonly EAS_BUILD_PROFILE?: string;
  readonly EAS_BUILD_ID?: string;
  readonly EXPO_OS?: string;
}
export function readArtPreview(env: ArtPreviewEnvironment): ArtPreview | null;
export function artPreviewBuild(env: ArtPreviewEnvironment, release: boolean): ArtPreview | null;
export function artPreviewRuntime(env: ArtPreviewEnvironment, platform: string, dev: boolean): ArtPreview | null;
