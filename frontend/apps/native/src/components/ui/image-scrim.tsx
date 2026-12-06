import { StyleSheet, View } from 'react-native';

/** Continuous photo contrast, with no image request or animated lifecycle. */
export function ImageScrim({ cinematic = false, variant }: {
  readonly cinematic?: boolean;
  readonly variant?: 'archive';
}) {
  const { SvgXml } = require('react-native-svg') as typeof import('react-native-svg');
  const stops = variant === 'archive'
    ? '<stop offset="0" stop-opacity="0.36"/><stop offset="0.38" stop-opacity="0"/><stop offset="1" stop-opacity="0.78"/>'
    : cinematic
      ? '<stop offset="0" stop-color="#000000" stop-opacity="0.08"/><stop offset="0.46" stop-color="#08090A" stop-opacity="0.32"/><stop offset="1" stop-color="#060708" stop-opacity="1"/>'
      : '<stop offset="0" stop-opacity="0.12"/><stop offset="0.45" stop-opacity="0.2"/><stop offset="1" stop-opacity="0.72"/>';
  return (
    <View
      pointerEvents="none"
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
      style={StyleSheet.absoluteFill}
    >
      <SvgXml
        width="100%"
        height="100%"
        xml={`<svg xmlns="http://www.w3.org/2000/svg" width="100%" height="100%"><defs><linearGradient id="shade" x1="0" y1="0" x2="0" y2="1">${stops}</linearGradient></defs><rect width="100%" height="100%" fill="url(#shade)"/></svg>`}
      />
    </View>
  );
}
