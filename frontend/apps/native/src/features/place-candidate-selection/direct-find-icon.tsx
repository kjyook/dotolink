import { Image } from 'expo-image';

// Original Figma SVG exports, kept at their intrinsic size and never fetched at runtime.
const icons = {
  check: [require('./assets/direct-find/check.svg'), 15],
  fit: [require('./assets/direct-find/fit.svg'), 18],
  regionPin: [require('./assets/direct-find/regionPin.svg'), 14],
  regionClose: [require('./assets/direct-find/regionClose.svg'), 12],
  close: [require('./assets/direct-find/close.svg'), 18],
  search: [require('./assets/direct-find/search.svg'), 20],
  clear: [require('./assets/direct-find/clear.svg'), 16],
  refresh: [require('./assets/direct-find/refresh.svg'), 28],
  externalSearch: [require('./assets/direct-find/externalSearch.svg'), 18],
  emptySearch: [require('./assets/direct-find/emptySearch.svg'), 24],
  map: [require('./assets/direct-find/map.svg'), 28],
  verifiedCheck: [require('./assets/direct-find/verifiedCheck.svg'), 18],
} as const;

export function DirectFindIcon({ name }: { readonly name: keyof typeof icons }) {
  const [source, size] = icons[name];
  return (
    <Image
      source={source}
      accessible={false}
      contentFit="contain"
      style={{ width: size, height: size, flexShrink: 0 }}
    />
  );
}
