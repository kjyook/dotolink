import type { ElementRef, ReactNode, RefObject } from 'react';
import {
  ActivityIndicator,
  Image,
  Pressable,
  ScrollView,
  StyleSheet,
  View,
  useWindowDimensions,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { nativeLightTokens } from '@pinpop/design-system/native';
import { Text } from '../../components/ui';
import { myRoomColors } from '../../components/ui/my-room-colors';
import squirrel from '../../../assets/app-launch/squirrel.png';
import wordmark from '../../../assets/app-launch/wordmark.png';
import tagline from '../../../assets/app-launch/tagline.png';
import { translateText } from '../../components/ui/localization';

type HeadingRef = RefObject<ElementRef<typeof View> | null>;

function Landing({ children }: { readonly children: ReactNode }) {
  const { height } = useWindowDimensions();
  const insets = useSafeAreaInsets();
  return (
    <ScrollView
      testID="native-auth-landing"
      style={styles.screen}
      contentContainerStyle={[
        styles.content,
        {
          paddingTop: Math.max(insets.top + 24, height / 2 - 130),
          paddingBottom: Math.max(insets.bottom, 24),
          paddingLeft: Math.max(insets.left, 24),
          paddingRight: Math.max(insets.right, 24),
        },
      ]}
    >
      <View
        style={styles.brand}
        accessibilityElementsHidden
        importantForAccessibility="no-hide-descendants"
      >
        <Image source={squirrel} style={styles.squirrel} resizeMode="contain" />
        <Image source={wordmark} style={styles.wordmark} resizeMode="contain" />
        <View style={styles.taglineCrop}>
          <Image source={tagline} style={styles.tagline} resizeMode="contain" />
        </View>
      </View>
      {children}
    </ScrollView>
  );
}

export function NativeAuthLoadingScreen({ headingRef }: { readonly headingRef?: HeadingRef }) {
  return (
    <Landing>
      <View
        ref={headingRef}
        style={styles.loading}
        accessible
        accessibilityLabel={translateText('로그인 상태 확인 중')}
        accessibilityState={{ busy: true }}
        accessibilityLiveRegion="polite"
      >
        <ActivityIndicator
          size="small"
          color={nativeLightTokens.color.primary}
          style={styles.spinner}
          accessible={false}
        />
        <Text style={styles.description} accessibilityElementsHidden>
          로그인 상태 확인 중
        </Text>
      </View>
    </Landing>
  );
}

export function NativeAuthLanding({
  heading,
  description,
  headingRef,
  children,
}: {
  readonly heading: string;
  readonly description: string;
  readonly headingRef: HeadingRef;
  readonly children: ReactNode;
}) {
  return (
    <Landing>
      <View style={styles.status}>
        <View accessibilityLiveRegion="assertive" accessibilityRole="alert" style={styles.copy}>
          <View ref={headingRef} accessible accessibilityRole="header" accessibilityLabel={translateText(heading)}>
            <Text style={styles.heading} accessibilityElementsHidden>
              {heading}
            </Text>
          </View>
          <Text style={styles.description}>{description}</Text>
        </View>
        <View style={styles.actions}>{children}</View>
      </View>
    </Landing>
  );
}

export function NativeAuthAction({
  label,
  onPress,
  variant = 'primary',
  disabled = false,
  minWidth = 104,
}: {
  readonly label: string;
  readonly onPress: () => void;
  readonly variant?: 'primary' | 'secondary' | 'close';
  readonly disabled?: boolean;
  readonly minWidth?: number;
}) {
  return (
    <Pressable
      cssInterop={false}
      accessibilityRole="button"
      accessibilityLabel={translateText(label)}
      accessibilityState={{ disabled }}
      disabled={disabled}
      onPress={onPress}
      style={({ pressed }) => [
        styles.button,
        { minWidth },
        variant === 'primary'
          ? styles.primary
          : variant === 'close'
            ? styles.close
            : styles.secondary,
        disabled ? styles.disabled : pressed ? styles.pressed : null,
      ]}
    >
      <Text
        textRole="label"
        style={[
          styles.buttonLabel,
          { color: variant === 'primary' ? nativeLightTokens.color.onPrimary : myRoomColors.ink },
          disabled ? styles.disabledLabel : null,
        ]}
      >
        {label}
      </Text>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: nativeLightTokens.color.canvas },
  content: { flexGrow: 1, alignItems: 'center' },
  brand: { alignItems: 'center' },
  squirrel: { width: 80, height: 80 },
  wordmark: { width: 120, height: 51, marginTop: 1 },
  taglineCrop: { width: 120, height: 20, overflow: 'hidden' },
  tagline: { position: 'absolute', top: -10, width: 120, height: 40 },
  loading: { marginTop: 19, gap: 12, alignItems: 'center', width: '100%', maxWidth: 354 },
  spinner: { width: 24, height: 24 },
  status: { marginTop: 19, gap: 20, width: '100%', maxWidth: 306 },
  copy: { gap: 8 },
  heading: {
    color: myRoomColors.ink,
    fontSize: 16,
    lineHeight: 24,
    fontWeight: '700',
    textAlign: 'center',
  },
  description: {
    color: nativeLightTokens.color.contentSecondary,
    fontSize: 14,
    lineHeight: 20,
    textAlign: 'center',
  },
  actions: { flexDirection: 'row', flexWrap: 'wrap', justifyContent: 'center', gap: 12 },
  button: {
    minHeight: 44,
    maxWidth: '100%',
    borderRadius: 12,
    borderWidth: 1,
    paddingHorizontal: 16,
    paddingVertical: 11,
    alignItems: 'center',
    justifyContent: 'center',
  },
  primary: {
    backgroundColor: nativeLightTokens.color.primary,
    borderColor: nativeLightTokens.color.primary,
  },
  secondary: {
    backgroundColor: nativeLightTokens.color.canvas,
    borderColor: nativeLightTokens.color.borderSubtle,
  },
  close: {
    backgroundColor: nativeLightTokens.color.navigationSurface,
    borderColor: nativeLightTokens.color.disabledContent,
  },
  disabled: {
    backgroundColor: nativeLightTokens.color.disabledSurface,
    borderColor: nativeLightTokens.color.disabledContent,
  },
  disabledLabel: { color: nativeLightTokens.color.disabledContent },
  buttonLabel: { textAlign: 'center' },
  pressed: { opacity: 0.75 },
});
