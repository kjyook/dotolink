import { useMemo, useRef, type ReactNode } from 'react';
import { Animated, PanResponder, Pressable, StyleSheet } from 'react-native';
import { useMapSheetMotion } from './recent-places-drawer';

/** Keeps existing summary/visit UI intact, adding only vertical dismissal and outside-tap. */
export function MapSummaryDismissSurface({
  children,
  visible,
  onClose,
}: {
  children: ReactNode;
  visible: boolean;
  onClose: () => void;
}) {
  const offset = useRef(new Animated.Value(0)).current;
  const reduceMotion = useMapSheetMotion();
  const gesture = useMemo(
    () =>
      PanResponder.create({
        onMoveShouldSetPanResponder: (_, value) =>
          visible && value.dy > 8 && value.dy > Math.abs(value.dx) * 1.3,
        onPanResponderGrant: () => offset.stopAnimation(),
        onPanResponderMove: (_, value) => offset.setValue(Math.max(0, value.dy)),
        onPanResponderRelease: (_, value) => {
          if (value.dy > 56 || value.vy > 0.6) {
            onClose();
            offset.setValue(0);
          } else
            Animated.timing(offset, {
              toValue: 0,
              duration: reduceMotion ? 0 : 200,
              useNativeDriver: true,
            }).start();
        },
        onPanResponderTerminate: () => offset.setValue(0),
        onPanResponderTerminationRequest: () => false,
      }),
    [onClose, offset, reduceMotion, visible],
  );
  return (
    <Animated.View
      {...gesture.panHandlers}
      pointerEvents={visible ? 'box-none' : 'none'}
      style={[StyleSheet.absoluteFill, { transform: [{ translateY: offset }] }]}
      testID="map-summary-dismiss-surface"
    >
      {visible ? (
        <Pressable
          testID="map-summary-backdrop"
          accessible={false}
          style={StyleSheet.absoluteFill}
          onPress={onClose}
        />
      ) : null}
      {children}
    </Animated.View>
  );
}
