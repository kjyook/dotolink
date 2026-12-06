import { Image } from 'expo-image';
import { StyleSheet, View } from 'react-native';
import { nativeLightTokens } from '@pinpop/design-system/native';

import { Text } from '../../components/ui';
import villageBackground from '../../../assets/coming-soon/village-background.png';
import woodenSign from '../../../assets/coming-soon/wooden-sign.svg';

/** Shared presentation for primary destinations that are not available yet. */
export function ComingSoonScreen({ testID, message = '개발 예정입니다' }: {
  readonly testID: string;
  readonly message?: string;
}) {
  return (
    <View testID={testID} style={styles.root}>
      <View
        pointerEvents="none"
        accessibilityElementsHidden
        importantForAccessibility="no-hide-descendants"
        style={StyleSheet.absoluteFill}
      >
        <Image source={villageBackground} contentFit="cover" style={StyleSheet.absoluteFill} />
        <View style={[StyleSheet.absoluteFill, styles.veil]} />
      </View>
      <View pointerEvents="none" style={styles.sign}>
        <Image
          source={woodenSign}
          contentFit="contain"
          accessible={false}
          accessibilityElementsHidden
          importantForAccessibility="no-hide-descendants"
          style={styles.signArtwork}
        />
        <Text maxFontSizeMultiplier={1.4} style={styles.message}>
          {message}
        </Text>
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  root: {
    flex: 1,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: nativeLightTokens.color.canvas,
  },
  veil: {
    backgroundColor: nativeLightTokens.color.surface,
    opacity: 0.14,
  },
  sign: {
    width: 224,
    height: 88,
    paddingTop: 16,
    paddingHorizontal: 14,
    alignItems: 'center',
    justifyContent: 'center',
  },
  // The Figma export includes its shadow outside the 224 × 88 sign frame.
  signArtwork: {
    position: 'absolute',
    left: -3.5,
    top: -2.5,
    width: 231.005,
    height: 98.2862,
  },
  message: {
    color: nativeLightTokens.color.primaryPressed,
    fontSize: 20,
    fontWeight: '700',
    lineHeight: 28,
    textAlign: 'center',
  },
});
