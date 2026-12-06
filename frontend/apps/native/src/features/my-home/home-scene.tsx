import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { AppState, PixelRatio, StyleSheet, View } from 'react-native';
import { Image, type ImageRef } from 'expo-image';
import Animated, {
  cancelAnimation,
  useAnimatedStyle,
  useSharedValue,
  withSequence,
  withTiming,
} from 'react-native-reanimated';
import type { MyHomeSelection } from '@pinpop/shared/my-home-customization';
import { Text } from '../../components/ui';
import { HomeAction as Button } from './home-ui';
import { nativeMyHomeArtworkCache, resolveMyHomeScene, type MyHomeSceneRecipe } from './assets';
import { MyHomeSceneLoader, type PreparedHomeScene } from './scene-loader';
import { HomeSquirrelMotion } from './squirrel-motion/home-squirrel-motion';
import type { TextureSource } from './squirrel-motion/texture-loader';
import type { VerifiedArtwork } from './assets/delivery-cache';
import { IMMERSIVE_SQUIRREL_STYLE } from './home-scene-layout';
import { translateText } from '../../components/ui/localization';

interface DecodedScene {
  readonly recipe: MyHomeSceneRecipe;
  readonly avatar: ImageRef;
  readonly avatarSource: TextureSource;
  readonly room: readonly ImageRef[];
  readonly artwork: readonly VerifiedArtwork[];
}
export async function prepareHomeScene(
  selection: MyHomeSelection,
  immersive: boolean,
  displayIdentity: string,
): Promise<DecodedScene> {
  const recipe = resolveMyHomeScene(selection, immersive);
  const density = PixelRatio.get() > 1 ? 2 : 1;
  const layers = [...recipe.avatar, ...recipe.room];
  const acquired = await Promise.allSettled(
    layers.map((layer) =>
      nativeMyHomeArtworkCache().acquire(layer.id, layer.asset.space === 'avatar' ? density : 1),
    ),
  );
  if (acquired.some((value) => value.status === 'rejected')) {
    acquired.forEach((value) => {
      if (value.status === 'fulfilled') value.value.release();
    });
    throw new Error('Unable to prepare verified artwork');
  }
  const artwork = acquired.map((value) => (value as PromiseFulfilledResult<VerifiedArtwork>).value);
  const loaded = await Promise.allSettled(
    artwork.map((file) =>
      Image.loadAsync({ uri: file.uri, cacheKey: file.key }, { maxWidth: 2048, maxHeight: 2048 }),
    ),
  );
  if (loaded.some((value) => value.status === 'rejected')) {
    loaded.forEach((value) => {
      if (value.status === 'fulfilled') value.value.release();
    });
    artwork.forEach((value) => value.release());
    throw new Error('Unable to decode verified scene');
  }
  const refs = loaded.map((value) => (value as PromiseFulfilledResult<ImageRef>).value),
    file = artwork[0]!;
  return {
    recipe,
    avatar: refs[0]!,
    room: refs.slice(1),
    artwork,
    avatarSource: {
      kind: 'verified',
      uri: file.uri,
      key: `${file.key}:${displayIdentity}`,
      retain: file.retain,
    },
  };
}
const release = (scene: DecodedScene) => {
  scene.avatar.release();
  scene.room.forEach((ref) => ref.release());
  scene.artwork.forEach((file) => file.release());
};

export interface NativeHomeSceneProps {
  readonly selection: MyHomeSelection;
  readonly portrait: boolean;
  readonly active: boolean;
  readonly reduceMotion: boolean;
  readonly ambientMotion?: boolean;
  readonly interactionEpoch?: number;
  readonly tickleEpoch?: number;
  readonly onReady: (ready: boolean) => void;
  readonly immersive?: boolean;
  readonly previewLayout?: 'catalog' | 'receipt';
  readonly ownerEpoch?: number;
  readonly screenKey?: string;
}
export function NativeHomeScene(props: NativeHomeSceneProps) {
  return (
    <OwnedHomeScene key={`${props.ownerEpoch ?? 0}:${props.screenKey ?? 'scene'}`} {...props} />
  );
}
export function OwnedHomeScene({
  selection,
  portrait,
  active,
  reduceMotion,
  ambientMotion = false,
  interactionEpoch = 0,
  tickleEpoch = 0,
  onReady,
  immersive = false,
  previewLayout,
  ownerEpoch = 0,
  screenKey = 'scene',
}: NativeHomeSceneProps) {
  const [scene, setScene] = useState<PreparedHomeScene<DecodedScene> | null>(null);
  const [foreground, setForeground] = useState(AppState.currentState === 'active');
  useEffect(() => {
    const subscription = AppState.addEventListener('change', (value) =>
      setForeground(value === 'active'),
    );
    return () => subscription.remove();
  }, []);
  const visible = active && foreground;
  const [failed, setFailed] = useState(false);
  const [ready, setReady] = useState(false);
  const onReadyRef = useRef(onReady);
  onReadyRef.current = onReady;
  const immersiveRef = useRef(immersive);
  immersiveRef.current = immersive;
  const [loader] = useState(
    () =>
      new MyHomeSceneLoader(
        (selection, generation) =>
          prepareHomeScene(
            selection,
            immersiveRef.current,
            `owner:${ownerEpoch}:screen:${screenKey}:generation:${generation}`,
          ),
        release,
        setScene,
        (next, error) => {
          setReady(next);
          setFailed(error);
          onReadyRef.current(next);
        },
      ),
  );
  const scale = useSharedValue(1);
  const motion = useAnimatedStyle(() => ({ transform: [{ scale: scale.value }] }));
  const identity = JSON.stringify([selection, immersive]);
  useLayoutEffect(() => {
    loader.setActive(visible);
  }, [visible, loader]);
  useLayoutEffect(() => {
    loader.select(selection);
  }, [identity, loader]);
  useLayoutEffect(() => {
    loader.commit(scene?.generation ?? null);
  }, [loader, scene]);
  useEffect(() => {
    cancelAnimation(scale);
    scale.value = 1;
    if (ready && visible && !reduceMotion)
      scale.value = withSequence(
        withTiming(1.035, { duration: 100 }),
        withTiming(1, { duration: 160 }),
      );
    return () => {
      cancelAnimation(scale);
      scale.value = 1;
    };
  }, [visible, ready, reduceMotion, scale, scene]);
  useLayoutEffect(() => () => loader.dispose(), [loader]);
  const value = scene?.value;
  return (
    <View
      style={[styles.card, immersive && { height: '100%', borderRadius: 0 }]}
      testID="my-home-scene"
    >
      <View
        style={[styles.stage, immersive ? { flex: 1 } : { aspectRatio: portrait ? 1 : 358 / 272 }]}
        accessible
        accessibilityRole="image"
        accessibilityLabel={translateText(
          failed && !value
            ? '그림을 불러오지 못했어요.'
            : portrait
              ? '다람쥐 미리보기'
              : '내 집 미리보기',
        )}
        accessibilityState={{ busy: !ready && !failed }}
      >
        {!value ? (
          <View style={styles.placeholder}>{failed && <Text>그림을 불러오지 못했어요.</Text>}</View>
        ) : (
          <>
            {!portrait &&
              value.recipe.room.map((layer, i) => (
                <Image
                  key={layer.id}
                  source={value.room[i]}
                  accessible={false}
                  transition={0}
                  contentFit={layer.id.startsWith('theme.') ? 'cover' : 'contain'}
                  style={[
                    StyleSheet.absoluteFill,
                    immersive && !layer.id.startsWith('theme.') && { top: '48%', bottom: '17%' },
                    { zIndex: layer.asset.order },
                  ]}
                />
              ))}
            <Animated.View
              style={[
                portrait
                  ? styles.portrait
                  : immersive
                    ? {
                        ...IMMERSIVE_SQUIRREL_STYLE,
                        zIndex:
                          1 + Math.max(...value.recipe.room.map((layer) => layer.asset.order)),
                      }
                    : {
                        position: 'absolute',
                        left: previewLayout
                          ? `${((previewLayout === 'receipt' ? 110 : 112) / 358) * 100}%`
                          : '37.15%',
                        top: previewLayout
                          ? `${((previewLayout === 'receipt' ? 113 : 104) / 272) * 100}%`
                          : '50.74%',
                        width: previewLayout ? `${(146 / 358) * 100}%` : '25.7%',
                        height: previewLayout ? `${(146 / 272) * 100}%` : '33.82%',
                        zIndex:
                          1 + Math.max(...value.recipe.room.map((layer) => layer.asset.order)),
                      },
                motion,
              ]}
            >
              {ambientMotion && visible && !reduceMotion ? (
                <HomeSquirrelMotion
                  enabled={ready}
                  source={value.avatarSource}
                  outfitId={scene!.selection.outfitId}
                  interactionEpoch={interactionEpoch}
                  tickleEpoch={tickleEpoch}
                  fallback={
                    <Image
                      source={value.avatar}
                      accessible={false}
                      contentFit="contain"
                      transition={0}
                      style={StyleSheet.absoluteFill}
                    />
                  }
                />
              ) : (
                <Image
                  source={value.avatar}
                  accessible={false}
                  contentFit="contain"
                  transition={0}
                  style={StyleSheet.absoluteFill}
                />
              )}
            </Animated.View>
          </>
        )}
      </View>
      {failed && (
        <View style={[styles.feedback, value && styles.feedbackOverlay]}>
          <Text
            accessibilityLiveRegion="polite"
            color="contentSecondary"
            style={styles.feedbackText}
          >
            {value
              ? '그림 준비에 실패했어요. 마지막 미리보기를 유지해요.'
              : '그림 준비에 실패했어요. 다시 불러와 주세요.'}
          </Text>
          <Button
            label="그림 다시 불러오기"
            variant="secondary"
            onPress={() => loader.select(selection)}
            disabled={!visible}
          />
        </View>
      )}
    </View>
  );
}
const styles = StyleSheet.create({
  card: { backgroundColor: 'transparent', borderRadius: 24, overflow: 'hidden', width: '100%' },
  stage: { width: '100%', overflow: 'hidden' },
  portrait: { ...StyleSheet.absoluteFill },
  placeholder: { flex: 1, justifyContent: 'center', alignItems: 'center', padding: 20 },
  feedback: {
    padding: 12,
    gap: 8,
    backgroundColor: '#FFFFFFF0',
  },
  feedbackOverlay: { position: 'absolute', left: 0, right: 0, bottom: 0 },
  feedbackText: { fontSize: 14, lineHeight: 20 },
});
