import { View } from 'react-native';
import { Image } from 'expo-image';

/** Shared DP icons. Bell/settings reuse the assets introduced by map home. */
export function DpIcon({ name, size = 24 }: { name: DpIconName; size?: number }) {
  const sources = {
    announcement: require('../../../assets/map-home-ui/announcement.svg'),
    megaphone: require('../../../assets/my-page-ui/megaphone.svg'),
    bell: require('../../../assets/map-home-ui/bell.svg'),
    settings: require('../../../assets/map-home-ui/settings.svg'),
    guide: require('../../../assets/my-page-ui/guide.svg'),
    share: require('../../../assets/my-page-ui/share.svg'),
    support: require('../../../assets/my-page-ui/support.svg'),
    account: require('../../../assets/my-page-ui/account.svg'),
    logout: require('../../../assets/my-page-ui/logout.svg'),
    back: require('../../../assets/my-page-ui/back.svg'),
    chevron: require('../../../assets/my-page-ui/chevron.svg'),
    external: require('../../../assets/my-page-ui/external.svg'),
    location: require('../../../assets/my-page-ui/location.svg'),
    shield: require('../../../assets/my-page-ui/shield.svg'),
    phone: require('../../../assets/my-page-ui/phone.svg'),
    devices: require('../../../assets/my-page-ui/devices.svg'),
    info: require('../../../assets/my-page-ui/info.svg'),
    trash: require('../../../assets/my-page-ui/trash.svg'),
  };
  const intrinsic =
    name === 'guide'
      ? 21
      : ['external', 'shield', 'info'].includes(name)
        ? 16
        : ['chevron', 'location', 'logout', 'support'].includes(name)
          ? 20
          : 24;
  return (
    <View
      style={{
        width: size,
        height: size,
        alignItems: 'center',
        justifyContent: 'center',
        flexShrink: 0,
      }}
      accessible={false}
    >
      <Image
        source={sources[name]}
        contentFit="contain"
        accessible={false}
        style={{
          width: intrinsic,
          height: intrinsic,
          transform: [{ scale: size / intrinsic }],
        }}
      />
    </View>
  );
}

export type DpIconName =
  | 'announcement'
  | 'megaphone'
  | 'bell'
  | 'settings'
  | 'guide'
  | 'share'
  | 'support'
  | 'account'
  | 'logout'
  | 'back'
  | 'chevron'
  | 'external'
  | 'location'
  | 'shield'
  | 'phone'
  | 'devices'
  | 'info'
  | 'trash';
