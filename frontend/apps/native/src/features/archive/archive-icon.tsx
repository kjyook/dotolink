/** Original Figma SVGs; Expo's decoder stays outside Node fixture imports. */
export function ArchiveIcon({ name }: { readonly name: 'search' | 'sort' | 'more' }) {
  const { Image } = require('expo-image') as typeof import('expo-image');
  const sources = {
    search: require('./assets/search.svg'),
    sort: require('./assets/sort.svg'),
    more: require('./assets/more.svg'),
  };
  const size = { search: 18, sort: 22, more: 20 }[name];
  return <Image accessible={false} source={sources[name]} contentFit="contain" style={{ width: size, height: size }} />;
}
