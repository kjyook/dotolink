import type { PlatformOSType, ViewStyle } from 'react-native';

/** Figma MyRoom action surfaces: x 0, y 4, blur 4, black at 25%. */
export const floatingActionShadow = {
  boxShadow: '0px 4px 4px 0px rgba(0, 0, 0, 0.25)',
} satisfies ViewStyle;

const iosArtworkShadow = {
  shadowColor: '#000000',
  shadowOffset: { width: 0, height: 4 },
  shadowOpacity: 0.25,
  shadowRadius: 2,
} satisfies ViewStyle;

const filteredArtworkShadow = {
  filter: 'drop-shadow(0px 4px 2px rgba(0, 0, 0, 0.25))',
} satisfies ViewStyle;

/** Transparent artwork casts from its visible pixels, without a rectangular shadow path. */
export function floatingArtworkShadow(platform: PlatformOSType): ViewStyle {
  return platform === 'ios' ? iosArtworkShadow : filteredArtworkShadow;
}
