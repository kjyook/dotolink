import { useEffect, useState, type ReactNode } from 'react';
import { Image, StyleSheet, View, useWindowDimensions } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { nativeLightTokens } from '@pinpop/design-system/native';
import { useSquirrelReducedMotion } from '../../components/ui';
import { NativeBrandSquirrel } from '../my-home';
import squirrel from '../../../assets/app-launch/squirrel.png';
import wordmark from '../../../assets/app-launch/wordmark.png';
import tagline from '../../../assets/app-launch/tagline.png';
import { translateText } from '../../components/ui/localization';

const source = { key: 'default-landing-squirrel-bd47fc7b', module: squirrel };

function AppLaunchArtwork() {
  const { height } = useWindowDimensions();
  const insets = useSafeAreaInsets();
  const reducedMotion = useSquirrelReducedMotion();
  const fallback = <Image source={squirrel} style={styles.squirrel} resizeMode="contain" />;
  return (
    <View
      testID="app-launch-screen"
      style={styles.screen}
      accessible
      accessibilityLabel={translateText('도토링크. 공유 한 번으로 방문 준비까지')}
      accessibilityRole="image"
    >
      <View style={[styles.brand, { top: Math.max(insets.top + 24, height / 2 - 130) }]}>
        <View style={styles.squirrel} accessible={false}>
          <NativeBrandSquirrel source={source} enabled={!reducedMotion} fallback={fallback} />
        </View>
        <Image source={wordmark} style={styles.wordmark} resizeMode="contain" accessible={false} />
        <View style={styles.taglineCrop} accessible={false}>
          <Image source={tagline} style={styles.tagline} resizeMode="contain" />
        </View>
      </View>
    </View>
  );
}

/** One brief brand presentation per root mount; the existing shell owns routing. */
export function AppLaunchPresentation({
  children,
  enabled = true,
}: {
  readonly children: ReactNode;
  readonly enabled?: boolean;
}) {
  const [showLaunch, setShowLaunch] = useState(enabled);
  useEffect(() => {
    if (!enabled) return;
    const timer = setTimeout(() => setShowLaunch(false), 1_000);
    return () => clearTimeout(timer);
  }, [enabled]);
  const visible = showLaunch && enabled;
  return (
    <View style={styles.container}>
      <View
        style={styles.container}
        pointerEvents={visible ? 'none' : 'auto'}
        accessibilityElementsHidden={visible}
        importantForAccessibility={visible ? 'no-hide-descendants' : 'auto'}
      >
        {children}
      </View>
      {visible ? <AppLaunchArtwork /> : null}
    </View>
  );
}

const styles = StyleSheet.create({
  container: { flex: 1 },
  screen: {
    position: 'absolute',
    top: 0,
    bottom: 0,
    left: 0,
    right: 0,
    backgroundColor: nativeLightTokens.color.canvas,
  },
  brand: { position: 'absolute', left: 0, right: 0, alignItems: 'center' },
  squirrel: { width: 80, height: 80 },
  wordmark: { width: 120, height: 51, marginTop: 1 },
  taglineCrop: { width: 120, height: 20, overflow: 'hidden' },
  tagline: { position: 'absolute', top: -10, width: 120, height: 40 },
});
