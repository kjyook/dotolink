import { useEffect, useRef, useState } from 'react';
import {
  AccessibilityInfo,
  Animated,
  AppState,
  Easing,
  Image,
  StyleSheet,
  View,
} from 'react-native';
import { Text } from '../../components/ui';
import posts from '../../../assets/product-experience/login/shared-posts.png';
import terrace from '../../../assets/product-experience/login/place-terrace.png';
import street from '../../../assets/product-experience/login/place-street.png';
import garden from '../../../assets/product-experience/login/place-garden.png';

const places = [
  {
    image: terrace,
    title: '테라스 카페',
    subtitle: '초록이 머무는 곳',
    x: 33,
    y: 120,
    rotation: -7,
  },
  { image: street, title: '골목 카페', subtitle: '골목에서 만난 여유', x: 131, y: 69, rotation: 0 },
  { image: garden, title: '정원 카페', subtitle: '정원이 있는 오후', x: 229, y: 126, rotation: 7 },
] as const;

/** Decorative introduction only: no requests, saved data, or progress announcements. */
export function LoginSaveStory({ scale }: { readonly scale: number }) {
  // The source fades out completely before any destination card appears.
  const progress = useRef(new Animated.Value(0)).current;
  const cards = useRef(places.map(() => new Animated.Value(0))).current;
  const { SvgXml } = require('react-native-svg') as typeof import('react-native-svg');
  const [reducedMotion, setReducedMotion] = useState(true);
  const [foreground, setForeground] = useState(AppState.currentState === 'active');

  useEffect(() => {
    let mounted = true;
    let motionChanged = false;
    const motion = AccessibilityInfo.addEventListener('reduceMotionChanged', (value) => {
      motionChanged = true;
      setReducedMotion(value);
    });
    void AccessibilityInfo.isReduceMotionEnabled().then(
      (value) => {
        if (mounted && !motionChanged) setReducedMotion(value);
      },
      () => undefined,
    );
    const visibility = AppState.addEventListener('change', (state) => {
      setForeground(state === 'active');
    });
    return () => {
      mounted = false;
      motion.remove();
      visibility.remove();
    };
  }, []);

  useEffect(() => {
    progress.setValue(reducedMotion ? 1 : 0);
    cards.forEach((card) => card.setValue(reducedMotion ? 1 : 0));
    if (reducedMotion || !foreground) return;

    const move = (value: Animated.Value, toValue: number, duration: number) =>
      Animated.timing(value, {
        toValue,
        duration,
        easing: Easing.bezier(0.22, 0.68, 0.18, 1),
        useNativeDriver: true,
        isInteraction: false,
      });
    const animation = Animated.loop(
      Animated.sequence([
        Animated.delay(1800),
        move(progress, 1, 520),
        Animated.delay(100),
        Animated.stagger(
          300,
          cards.map((card) => move(card, 1, 700)),
        ),
        Animated.delay(2600),
        Animated.parallel(cards.map((card) => move(card, 0, 420))),
        move(progress, 0, 520),
        Animated.delay(250),
      ]),
    );
    animation.start();
    return () => animation.stop();
  }, [cards, foreground, progress, reducedMotion]);

  const interpolate = (value: Animated.Value, from: number, to: number) =>
    value.interpolate({ inputRange: [0, 1], outputRange: [from, to], extrapolate: 'clamp' });

  return (
    <View
      testID="login-save-story"
      pointerEvents="none"
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
      style={{ width: 390 * scale, height: 350 * scale, alignSelf: 'center' }}
    >
      <View
        style={{ width: 390, height: 350, transform: [{ scale }], transformOrigin: 'top left' }}
      >
        <SvgXml
          width={390}
          height={350}
          style={StyleSheet.absoluteFill}
          xml={
            '<svg xmlns="http://www.w3.org/2000/svg" width="390" height="350" viewBox="0 0 390 350"><defs><radialGradient id="brown-glow"><stop offset="0" stop-color="#79543B" stop-opacity=".12"/><stop offset=".55" stop-color="#79543B" stop-opacity=".055"/><stop offset="1" stop-color="#79543B" stop-opacity="0"/></radialGradient></defs><ellipse cx="195" cy="184" rx="195" ry="160" fill="url(#brown-glow)"/></svg>'
          }
        />
        <Animated.View style={[styles.post, { opacity: interpolate(progress, 1, 0) }]}>
          <Image source={posts} style={styles.postImage} resizeMode="cover" />
        </Animated.View>
        {places.map((place, index) => {
          const card = cards[index]!;
          return (
            <Animated.View
              key={place.title}
              style={[
                styles.place,
                {
                  left: place.x,
                  top: place.y,
                  zIndex: index === 1 ? 2 : 1,
                  opacity: card,
                  transform: [
                    { translateY: interpolate(card, 24, 0) },
                    { rotate: `${place.rotation}deg` },
                  ],
                },
              ]}
            >
              <Image source={place.image} style={styles.placeImage} resizeMode="cover" />
              <View style={styles.placeCopy}>
                <Text style={styles.placeTitle}>{place.title}</Text>
                <Text style={styles.placeSubtitle}>{place.subtitle}</Text>
              </View>
            </Animated.View>
          );
        })}
        <Animated.View style={[styles.caption, { opacity: interpolate(progress, 1, 0) }]}>
          <Text style={styles.captionText}>게시글 링크를 공유하면</Text>
        </Animated.View>
        <Animated.View style={[styles.caption, { opacity: cards[2] }]}>
          <Text style={styles.captionText}>내 장소에 차곡차곡</Text>
        </Animated.View>
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  post: {
    position: 'absolute',
    left: 84,
    top: 20,
    width: 222,
    padding: 8,
    borderRadius: 22,
    backgroundColor: '#FFFCF5',
    shadowColor: '#624632',
    shadowOffset: { width: 0, height: 10 },
    shadowOpacity: 0.1,
    shadowRadius: 20,
    elevation: 5,
    transform: [{ rotate: '-3deg' }],
  },
  postImage: { width: 206, height: 273, borderRadius: 15 },
  place: {
    position: 'absolute',
    width: 128,
    padding: 6,
    paddingBottom: 14,
    borderRadius: 22,
    borderWidth: 1,
    borderColor: '#E7DCCD',
    backgroundColor: '#FFFCF5',
    shadowColor: '#624632',
    shadowOffset: { width: 0, height: 10 },
    shadowOpacity: 0.11,
    shadowRadius: 18,
    elevation: 5,
  },
  placeImage: { width: 114, height: 122, borderRadius: 16 },
  placeCopy: { paddingTop: 11, paddingHorizontal: 6, gap: 3 },
  placeTitle: {
    fontSize: 13,
    lineHeight: 19,
    fontWeight: '700',
    color: '#503729',
    letterSpacing: -0.35,
  },
  placeSubtitle: {
    fontSize: 9,
    lineHeight: 14,
    fontWeight: '400',
    color: '#937B65',
    letterSpacing: -0.15,
  },
  caption: {
    position: 'absolute',
    top: 332,
    alignSelf: 'center',
  },
  captionText: {
    fontSize: 11,
    lineHeight: 18,
    fontWeight: '500',
    color: '#896C56',
    letterSpacing: 0.15,
  },
});
