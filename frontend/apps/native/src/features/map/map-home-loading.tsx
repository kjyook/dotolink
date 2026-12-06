import { useEffect, useMemo, useRef, useState } from 'react';
import {
  AccessibilityInfo,
  Animated,
  Easing,
  Image,
  Pressable,
  ScrollView,
  StyleSheet,
  View,
} from 'react-native';
import { MapHomeSvg } from './map-home-svg';
import { nativePlaceCandidateTokens as tokens } from '@pinpop/design-system/native';
import { Text } from '../../components/ui';
import { SquirrelRunner, useSquirrelForeground } from '../../components/ui/squirrel-runner';
import { SquirrelTrail } from '../../components/ui/squirrel-trail';
import { useSquirrelReducedMotion } from '../../components/ui/squirrel-progress';
import motion from '../../../assets/map-home-loading/motion.json';
import footprints from '../../../assets/squirrel-progress/footprints.json';

import squirrel from '../../../assets/map-home-loading/squirrel.png';
import { translateText } from '../../components/ui/localization';

export const useMapHomeReducedMotion = useSquirrelReducedMotion;

const SQUIRREL_WIDTH = 64;
const PAW_SIZE = 11;
const RUN_END = 0.91667;
const TRAIL_FADE_END = 0.95833;
const PAW_REVEAL_DURATION = 80 / motion.durationMs;

export function MapHomeLoading({
  label = '저장한 장소를 불러오는 중',
}: {
  readonly label?: string;
} = {}) {
  const reduced = useMapHomeReducedMotion();
  const foreground = useSquirrelForeground();
  const [width, setWidth] = useState(350);
  const progress = useRef(new Animated.Value(0)).current;
  const travel = Math.max(0, width - SQUIRREL_WIDTH);
  const animationStyles = useMemo(() => {
    const position = motion.runner.position;
    const opacity = motion.runner.opacity;
    return {
      x: progress.interpolate({
        inputRange: position.map((point) => point.offset),
        outputRange: position.map((point) => ((point.x + 136) * travel) / 304),
      }),
      runner: progress.interpolate({
        inputRange: opacity.map((point) => point.offset),
        outputRange: opacity.map((point) => point.opacity),
      }),
      paws: motion.paws.map((paw) => {
        const left = (paw.x * travel) / 350;
        // A footprint appears only after the squirrel has passed its center.
        const reveal = Math.min(
          RUN_END - PAW_REVEAL_DURATION - 0.001,
          Math.max(0.025, ((left + PAW_SIZE / 2) / Math.max(1, travel)) * RUN_END),
        );
        return {
          left,
          opacity: progress.interpolate({
            inputRange: [0, reveal, reveal + PAW_REVEAL_DURATION, RUN_END, TRAIL_FADE_END, 1],
            outputRange: [0, 0, 0.88, 0.88, 0, 0],
            extrapolate: 'clamp',
          }),
        };
      }),
    };
  }, [progress, travel]);
  useEffect(() => {
    AccessibilityInfo.announceForAccessibility(translateText(label));
  }, [label]);
  useEffect(() => {
    if (reduced || !foreground) {
      progress.setValue(RUN_END / 2);
      return;
    }
    progress.setValue(0);
    // One native clock keeps the runner and every new footprint synchronized.
    const animation = Animated.loop(
      Animated.timing(progress, {
        toValue: 1,
        duration: motion.durationMs,
        easing: Easing.linear,
        useNativeDriver: true,
        isInteraction: false,
      }),
      { resetBeforeIteration: true },
    );
    animation.start();
    return () => animation.stop();
  }, [foreground, progress, reduced]);
  return (
    <View
      pointerEvents="none"
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
      style={styles.loadingOverlay}
      testID="map-home-loading"
    >
      <View style={styles.loadingScene} testID="map-home-loading-scene">
        <SquirrelTrail
          width={width}
          style={styles.rail}
          onLayout={(event) => setWidth(event.nativeEvent.layout.width)}
          testID="map-home-loading-rail"
        >
          {motion.paws.map((_, index) => (
            <Animated.View
              key={index}
              testID={`map-home-loading-paw-${index}`}
              style={[
                styles.paw,
                {
                  left: animationStyles.paws[index]!.left,
                  top: index % 2 === 0 ? 2 : 1,
                  opacity: animationStyles.paws[index]!.opacity,
                },
              ]}
            >
              <View style={{ transform: [{ rotate: '102deg' }] }}>
                <MapHomeSvg xml={footprints.empty[index]!} width={PAW_SIZE} height={PAW_SIZE} />
                <View style={[StyleSheet.absoluteFill, { opacity: 0.88 }]}>
                  <MapHomeSvg xml={footprints.filled[index]!} width={PAW_SIZE} height={PAW_SIZE} />
                </View>
              </View>
            </Animated.View>
          ))}
        </SquirrelTrail>
        <Animated.View
          style={[
            styles.runner,
            {
              opacity: animationStyles.runner,
              transform: [{ translateX: animationStyles.x }],
            },
          ]}
          testID="map-home-loading-squirrel"
        >
          <SquirrelRunner size={SQUIRREL_WIDTH} height={50} reducedMotion={reduced} />
        </Animated.View>
      </View>
    </View>
  );
}

export function MapHomeNotice({
  title,
  message,
  onRetry,
  inline = false,
}: {
  readonly title: string;
  readonly message?: string;
  readonly onRetry?: () => void;
  readonly inline?: boolean;
}) {
  const content = (
    <>
      <View
        style={styles.noticeArtwork}
        accessibilityElementsHidden
        importantForAccessibility="no-hide-descendants"
      >
        <Image source={squirrel} style={styles.squirrel} resizeMode="contain" accessible={false} />
      </View>
      <Text style={styles.noticeTitle} textRole="label">
        {title}
      </Text>
      {message ? (
        <Text style={styles.noticeMessage} textRole="body">
          {message}
        </Text>
      ) : null}
      {onRetry ? (
        <Pressable accessibilityRole="button" onPress={onRetry} style={styles.retry}>
          <Text style={styles.retryLabel} textRole="label">
            다시 시도
          </Text>
        </Pressable>
      ) : null}
    </>
  );
  return (
    <View
      pointerEvents="box-none"
      style={inline ? styles.inlineNotice : styles.noticeOverlay}
      testID={onRetry ? 'map-home-load-failure' : 'map-home-notice'}
    >
      {inline ? (
        <View style={styles.noticeCard} accessibilityLiveRegion="polite">
          <View style={styles.noticeContent}>{content}</View>
        </View>
      ) : (
        <ScrollView
          style={[styles.noticeCard, styles.noticeScroll]}
          contentContainerStyle={styles.noticeContent}
          bounces={false}
          accessibilityLiveRegion="polite"
        >
          {content}
        </ScrollView>
      )}
    </View>
  );
}

export function MapHomeLoadFailure({
  onRetry,
  inline,
}: {
  readonly onRetry: () => void;
  readonly inline?: boolean;
}) {
  return (
    <MapHomeNotice
      title="장소를 불러오지 못했어요"
      message="잠시 후 다시 불러와 주세요."
      onRetry={onRetry}
      inline={inline}
    />
  );
}

/** A changed login still requires explicit loading, without displaying a failure. */
export function MapHomeReloadControl({ onPress }: { readonly onPress: () => void }) {
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={translateText('저장한 장소 불러오기')}
      onPress={onPress}
      style={styles.reloadControl}
    >
      <Text style={styles.reloadLabel} textRole="label">
        장소 불러오기
      </Text>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  loadingOverlay: {
    position: 'absolute',
    top: 0,
    bottom: 0,
    left: 0,
    right: 0,
    paddingHorizontal: 20,
    alignItems: 'center',
    justifyContent: 'center',
  },
  loadingScene: { width: '100%', maxWidth: 350, height: 66 },
  rail: {
    position: 'absolute',
    top: 46,
    left: 0,
    right: 0,
  },
  paw: {
    position: 'absolute',
    width: PAW_SIZE,
    height: PAW_SIZE,
    alignItems: 'center',
    justifyContent: 'center',
  },
  runner: { position: 'absolute', top: 0, left: 0, width: SQUIRREL_WIDTH, height: 50 },
  squirrel: { width: 46, height: 36 },
  noticeOverlay: {
    position: 'absolute',
    top: 0,
    bottom: 0,
    left: 0,
    right: 0,
    padding: 20,
    alignItems: 'center',
    justifyContent: 'center',
  },
  noticeCard: {
    width: '100%',
    maxWidth: 300,
    flexGrow: 0,
    borderRadius: 24,
    borderWidth: 1,
    borderColor: tokens.border,
    backgroundColor: tokens.page,
    shadowColor: tokens.cta,
    shadowOffset: { width: 0, height: 8 },
    shadowRadius: 24,
    shadowOpacity: 0.12,
    elevation: 3,
  },
  noticeScroll: { maxHeight: '100%' },
  inlineNotice: { width: '100%', alignItems: 'center' },
  noticeContent: { padding: 20, alignItems: 'center', gap: 12 },
  noticeArtwork: {
    width: 64,
    height: 56,
    borderRadius: 28,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: tokens.accentSoft,
  },
  noticeTitle: {
    width: '100%',
    color: tokens.cta,
    fontSize: 18,
    lineHeight: 26,
    textAlign: 'center',
  },
  noticeMessage: {
    width: '100%',
    color: tokens.textSecondary,
    fontSize: 14,
    lineHeight: 22,
    textAlign: 'center',
  },
  retry: {
    alignSelf: 'stretch',
    minHeight: 44,
    justifyContent: 'center',
    alignItems: 'center',
    paddingHorizontal: 16,
    paddingVertical: 10,
    borderRadius: 14,
    backgroundColor: tokens.cta,
  },
  retryLabel: { color: tokens.onCta, fontSize: 16, lineHeight: 24 },
  reloadControl: {
    position: 'absolute',
    bottom: 16,
    left: 20,
    minHeight: 44,
    paddingHorizontal: 16,
    paddingVertical: 10,
    justifyContent: 'center',
    borderRadius: 22,
    borderWidth: 1,
    borderColor: tokens.border,
    backgroundColor: tokens.page,
  },
  reloadLabel: { color: tokens.cta, fontSize: 16, lineHeight: 24 },
});
