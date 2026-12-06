import { Image } from 'expo-image';
import { View } from 'react-native';

import pencilActionIcon from '../../../../assets/pet-companion/icons/pencil-action.svg';
import bellActionIcon from '../../../../assets/pet-companion/icons/bell-action.svg';
import moreActionIcon from '../../../../assets/pet-companion/icons/more-action.svg';
import clockActionIcon from '../../../../assets/pet-companion/icons/clock-action.svg';
import pinActionIcon from '../../../../assets/pet-companion/icons/pin-action.svg';
import checkWhiteIcon from '../../../../assets/pet-companion/icons/check-white.svg';
import closeInkIcon from '../../../../assets/pet-companion/icons/close-ink.svg';
import chevronRightTertiaryIcon from '../../../../assets/pet-companion/icons/chevron-right-tertiary.svg';
import chevronRightSettingIcon from '../../../../assets/pet-companion/icons/chevron-right-setting.svg';
import eyeOffSettingIcon from '../../../../assets/pet-companion/icons/eye-off-setting.svg';
import rotateSettingIcon from '../../../../assets/pet-companion/icons/rotate-setting.svg';
import maximizeSettingIcon from '../../../../assets/pet-companion/icons/maximize-setting.svg';
import compassSettingIcon from '../../../../assets/pet-companion/icons/compass-setting.svg';

/**
 * Feather glyphs used by the Figma `6781:1838` pet flow, pre-tinted per tone
 * (`action` #6B4632, `white`, `ink` #1E1B18, `tertiary` #8B8377, `setting` #4B342A).
 * Shipped as local SVG assets like `DpIcon`, so no vector runtime is needed.
 */
const SOURCES = {
  'pencil-action': pencilActionIcon,
  'bell-action': bellActionIcon,
  'more-action': moreActionIcon,
  'clock-action': clockActionIcon,
  'pin-action': pinActionIcon,
  'check-white': checkWhiteIcon,
  'close-ink': closeInkIcon,
  'chevron-right-tertiary': chevronRightTertiaryIcon,
  'chevron-right-setting': chevronRightSettingIcon,
  'eye-off-setting': eyeOffSettingIcon,
  'rotate-setting': rotateSettingIcon,
  'maximize-setting': maximizeSettingIcon,
  'compass-setting': compassSettingIcon,
} as const;

export type PetIconName = keyof typeof SOURCES;

export function PetIcon({ name, size = 19 }: Readonly<{ name: PetIconName; size?: number }>) {
  return (
    <View accessible={false} pointerEvents="none" style={{ width: size, height: size }}>
      <Image source={SOURCES[name]} contentFit="contain" accessible={false} style={{ width: size, height: size }} />
    </View>
  );
}
