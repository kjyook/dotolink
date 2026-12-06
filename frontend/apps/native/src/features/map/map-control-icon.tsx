import { View } from 'react-native';

/** Original Figma exports; preserve each SVG's intrinsic geometry in its 20pt slot. */
export function MapControlIcon({ name }: { name: 'search' | 'crosshair' | 'list' }) {
  const { Image } = require('expo-image') as typeof import('expo-image');
  const icons = {
    search: { source: require('../../../assets/map-home-ui/search.svg'), width: 20, height: 20 },
    crosshair: {
      source: require('../../../assets/map-home-ui/crosshair.svg'),
      width: 18.6667,
      height: 18.6667,
    },
    list: { source: require('../../../assets/map-home-ui/list.svg'), width: 18, height: 13 },
  };

  const icon = icons[name];
  return (
    <View
      accessible={false}
      style={{ width: 20, height: 20, alignItems: 'center', justifyContent: 'center' }}
    >
      <Image
        source={icon.source}
        contentFit="contain"
        accessible={false}
        style={{ width: icon.width, height: icon.height }}
      />
    </View>
  );
}
