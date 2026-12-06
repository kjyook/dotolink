import type { NativeMapSheetProps } from '../components/layout/map-sheet-presentation';
import { Platform } from 'react-native';

export function NativeMapSheet(props: NativeMapSheetProps) {
  if (Platform.OS === 'android') {
    const { AndroidNativeMapSheet } =
      require('./native-map-sheet-android') as typeof import('./native-map-sheet-android');
    return <AndroidNativeMapSheet {...props} />;
  }
  const { IOSNativeMapSheet } =
    require('./native-map-sheet-ios') as typeof import('./native-map-sheet-ios');
  return <IOSNativeMapSheet {...props} />;
}

NativeMapSheet.ControlPosition = function NativeMapControlPosition(props: {
  children: import('react').ReactNode;
}) {
  if (Platform.OS === 'android') {
    const { AndroidNativeMapControlPosition } =
      require('./native-map-sheet-android') as typeof import('./native-map-sheet-android');
    return <AndroidNativeMapControlPosition {...props} />;
  }
  const { IOSNativeMapControlPosition } =
    require('./native-map-sheet-ios') as typeof import('./native-map-sheet-ios');
  return <IOSNativeMapControlPosition {...props} />;
};
