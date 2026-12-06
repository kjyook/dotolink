import type { Ref } from 'react';
import { View, type ViewProps } from 'react-native';
import type { SurfaceVariant } from '@pinpop/design-system/tokens';

import { createNativeSurfaceStyle } from './styles';

export interface SurfaceProps extends ViewProps {
  readonly ref?: Ref<View>;
  readonly variant?: SurfaceVariant;
}

export function Surface({ children, ref, style, variant = 'panel', ...props }: SurfaceProps) {
  return (
    <View {...props} ref={ref} style={[createNativeSurfaceStyle(variant), style]}>
      {children}
    </View>
  );
}
