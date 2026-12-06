import type { ReactNode } from 'react';
import { StyleSheet, View, type ViewProps } from 'react-native';
import vectors from '../../../assets/map-home-loading/vectors.json';

/** Shared dirt and grass from the existing map loader, with caller-owned footprints. */
export function SquirrelTrail({
  width,
  children,
  style,
  ...props
}: ViewProps & { width: number; children?: ReactNode }) {
  const { SvgXml } = require('react-native-svg') as typeof import('react-native-svg');
  return (
    <View {...props} style={[styles.trail, style]}>
      <View style={styles.grass}>
        <SvgXml xml={vectors.grass} width={width} height={5} />
      </View>
      {children}
    </View>
  );
}

const styles = StyleSheet.create({
  trail: { height: 20, borderRadius: 10, backgroundColor: '#cfb897' },
  grass: { position: 'absolute', left: 0, top: -2, height: 5 },
});
