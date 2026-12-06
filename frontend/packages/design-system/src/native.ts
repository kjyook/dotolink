import {
  kakaoOtfContract,
  lightTokens,
  placeCandidateTokens,
  resolveKakaoOtfFace,
  type KakaoOtfRequestedWeight,
} from "./tokens";

// Figma action palette, approved 2026-10-13. Backgrounds and artwork are unchanged.
const chestnut = {
  primary: "#6B4632",
  pressed: "#513321",
  soft: "#F1E7DC",
} as const;
export const nativeLightTokens = {
  ...lightTokens,
  color: {
    ...lightTokens.color,
    primary: chestnut.primary,
    primaryPressed: chestnut.pressed,
    onPrimary: lightTokens.color.surface,
    focusRing: chestnut.pressed,
    secondaryPressedSurface: chestnut.soft,
    tertiaryPressedSurface: chestnut.soft,
    disabledSurface: placeCandidateTokens.disabledSurface,
    disabledContent: placeCandidateTokens.disabledContent,
    navigationFab: chestnut.primary,
    navigationOnFab: lightTokens.color.surface,
  },
} as const;
export const nativePlaceCandidateTokens = {
  ...placeCandidateTokens,
  cta: chestnut.primary,
  onCta: lightTokens.color.surface,
} as const;

export type NativeFontPlatform = "android" | "ios";

export function resolveNativeKakaoOtfFamily(
  platform: NativeFontPlatform,
  requestedWeight: KakaoOtfRequestedWeight,
): string {
  if (platform === "android") {
    return kakaoOtfContract.androidFamily;
  }

  return resolveKakaoOtfFace(requestedWeight) === "bold"
    ? kakaoOtfContract.iosBoldFace
    : kakaoOtfContract.iosRegularFace;
}
