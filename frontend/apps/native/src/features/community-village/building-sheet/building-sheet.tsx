import { useEffect, useRef } from 'react';
import { Animated, BackHandler, Easing, Pressable, StyleSheet, Text as NativeText, View } from 'react-native';
import { useFonts } from 'expo-font';
import { Text, useSquirrelReducedMotion } from '../../../components/ui';
import { VILLAGE_TITLE_FONT, VILLAGE_TITLE_FONT_SOURCE } from './title-font';
import { translateText } from '../../../components/ui/localization';

const ENTER_MS = 380;
const HIDDEN_OFFSET = 360;

export interface VillageBuildingSheetProps {
  readonly visible: boolean;
  readonly buildingLabel: string;
  readonly title: string;
  readonly description: string;
  readonly ctaLabel: string;
  readonly onPress: () => void;
  readonly onClose: () => void;
  readonly closeLabel?: string;
  readonly bottomOffset?: number;
  readonly testID?: string;
}

/**
 * Building CTA bottom sheet (Figma 6690:178). Design component only: the village scene does
 * not open it yet; a later game spec wires buildings to their destinations.
 */
export function VillageBuildingSheet({
  visible,
  buildingLabel,
  title,
  description,
  ctaLabel,
  onPress,
  onClose,
  closeLabel = '닫기',
  bottomOffset = 10,
  testID = 'village-building-sheet',
}: VillageBuildingSheetProps) {
  const reducedMotion = useSquirrelReducedMotion();
  const [titleFontLoaded, titleFontError] = useFonts(VILLAGE_TITLE_FONT_SOURCE);
  const offset = useRef(new Animated.Value(visible ? 0 : HIDDEN_OFFSET)).current;

  useEffect(() => {
    const to = visible ? 0 : HIDDEN_OFFSET;
    if (reducedMotion) {
      offset.stopAnimation();
      offset.setValue(to);
      return;
    }
    const animation = Animated.timing(offset, {
      toValue: to,
      duration: ENTER_MS,
      easing: Easing.bezier(0.2, 0.9, 0.3, 1.15),
      useNativeDriver: true,
    });
    animation.start();
    return () => animation.stop();
  }, [visible, reducedMotion, offset]);

  useEffect(() => {
    if (!visible) return;
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => {
      onClose();
      return true;
    });
    return () => subscription.remove();
  }, [visible, onClose]);

  const juaReady = titleFontLoaded && !titleFontError;
  return (
    <Animated.View
      testID={testID}
      pointerEvents={visible ? 'box-none' : 'none'}
      accessibilityElementsHidden={!visible}
      importantForAccessibility={visible ? 'auto' : 'no-hide-descendants'}
      style={[styles.sheet, { bottom: bottomOffset, transform: [{ translateY: offset }] }]}
    >
      <View style={styles.gripRow} accessible={false}>
        <View style={styles.grip} />
      </View>
      <Text style={styles.kicker}>{buildingLabel}</Text>
      {juaReady ? (
        <NativeText accessibilityRole="header" style={[styles.title, styles.titleJua]}>
          {translateText(title)}
        </NativeText>
      ) : (
        <Text accessibilityRole="header" style={[styles.title, styles.titleFallback]}>
          {title}
        </Text>
      )}
      <Text style={styles.description}>{description}</Text>
      <View style={styles.actions}>
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={translateText(ctaLabel)}
          onPress={onPress}
          style={[styles.button, styles.cta]}
          testID={`${testID}-cta`}
        >
          <Text style={styles.ctaLabel}>{ctaLabel}</Text>
        </Pressable>
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={translateText(closeLabel)}
          onPress={onClose}
          style={[styles.button, styles.close]}
          testID={`${testID}-close`}
        >
          <Text style={styles.closeLabel}>{closeLabel}</Text>
        </Pressable>
      </View>
    </Animated.View>
  );
}

const INK = '#3B2A1F';
const BROWN = '#6B4632';
const LINE = '#E6DCCD';

const styles = StyleSheet.create({
  sheet: {
    position: 'absolute',
    left: 10,
    right: 10,
    backgroundColor: '#FFFFFF',
    borderRadius: 22,
    paddingTop: 10,
    paddingHorizontal: 16,
    paddingBottom: 14,
    gap: 6,
    shadowColor: 'rgb(59, 42, 31)',
    shadowOpacity: 0.22,
    shadowRadius: 12,
    shadowOffset: { width: 0, height: -2 },
    elevation: 12,
  },
  gripRow: { alignItems: 'center', paddingBottom: 4 },
  grip: { width: 36, height: 4, borderRadius: 2, backgroundColor: LINE },
  kicker: { fontSize: 12, lineHeight: 17, fontWeight: '400', color: '#8A6650' },
  title: { fontSize: 22, lineHeight: 26.4, color: INK },
  titleJua: { fontFamily: VILLAGE_TITLE_FONT },
  titleFallback: { fontWeight: '700' },
  description: { fontSize: 13, lineHeight: 19.5, fontWeight: '400', color: INK, opacity: 0.8 },
  actions: { flexDirection: 'row', gap: 8, paddingTop: 6, alignItems: 'stretch' },
  button: {
    minHeight: 44,
    borderRadius: 14,
    paddingVertical: 13,
    alignItems: 'center',
    justifyContent: 'center',
  },
  cta: { flex: 1, paddingHorizontal: 14, backgroundColor: BROWN },
  ctaLabel: { fontSize: 15, lineHeight: 18, fontWeight: '700', color: '#FFF7EC', textAlign: 'center' },
  close: {
    paddingHorizontal: 16,
    backgroundColor: '#F7F3EC',
    borderWidth: 1,
    borderColor: LINE,
  },
  closeLabel: { fontSize: 14, lineHeight: 17, fontWeight: '400', color: BROWN },
});
