import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { Image as NativeImage, StyleSheet, View } from 'react-native';
import { Canvas, Fill, ImageShader, Shader, Skia, type SkImage } from '@shopify/react-native-skia';
import {
  cancelAnimation,
  Easing,
  useDerivedValue,
  useSharedValue,
  withRepeat,
  withTiming,
} from 'react-native-reanimated';
import type { HomeSquirrelMotionProps } from './home-squirrel-motion';
import { squirrelGeometry } from './geometry';
import { blendSquirrelPose, squirrelPoseAt, STILL_SQUIRREL_POSE } from './pose';
import { SquirrelTextureLoader, type PreparedTexture, type TextureSource } from './texture-loader';
import { SQUIRREL_MOTION_SHADER } from './shader';
import { squirrelUniforms } from './uniforms';
import { squirrelTickleAt, SQUIRREL_TICKLE_SECONDS } from './tickle';

export const squirrelMotionEffect = (() => {
  try {
    return Skia.RuntimeEffect.Make(SQUIRREL_MOTION_SHADER);
  } catch {
    return null;
  }
})();
export async function prepareSquirrelTexture(source: TextureSource): Promise<SkImage> {
  const unlease = source.kind === 'verified' ? source.retain() : () => undefined;
  try {
    const uri =
      source.kind === 'verified'
        ? source.uri
        : (source.uri ?? NativeImage.resolveAssetSource(source.module).uri);
    const data = await Skia.Data.fromURI(uri);
    try {
      const image = Skia.Image.MakeImageFromEncoded(data);
      if (!image) throw new Error('Unable to decode complete avatar texture');
      return image;
    } finally {
      data.dispose();
    }
  } finally {
    unlease();
  }
}

export function SkiaSquirrel({
  source,
  outfitId,
  interactionEpoch,
  tickleEpoch = 0,
  fallback,
}: HomeSquirrelMotionProps) {
  const [texture, setTexture] = useState<PreparedTexture<SkImage> | null>(null);
  const [failed, setFailed] = useState(false);
  const [size, setSize] = useState({ width: 0, height: 0 });
  const [loader] = useState(
    () =>
      new SquirrelTextureLoader(
        prepareSquirrelTexture,
        (image) => image.dispose(),
        setTexture,
        () => setFailed(true),
      ),
  );
  useLayoutEffect(() => {
    setFailed(false);
    if (squirrelMotionEffect) loader.select(source);
  }, [loader, source.key]);
  useLayoutEffect(() => {
    loader.commit(texture?.generation ?? null);
  }, [loader, texture]);
  useLayoutEffect(() => () => loader.dispose(), [loader]);
  const ready =
    !!squirrelMotionEffect &&
    !failed &&
    texture?.source.key === source.key &&
    size.width > 0 &&
    size.height > 0;
  const clock = useSharedValue(0);
  const tailClock = useSharedValue(0);
  const blinkClock = useSharedValue(0);
  const recovery = useSharedValue(0);
  const previousPose = useSharedValue(STILL_SQUIRREL_POSE);
  const tickleClock = useSharedValue(SQUIRREL_TICKLE_SECONDS);
  const lastTickle = useRef(tickleEpoch);
  const pose = useDerivedValue(() =>
    blendSquirrelPose(
      previousPose.value,
      squirrelPoseAt(clock.value, tailClock.value, blinkClock.value),
      recovery.value,
    ),
  );
  useEffect(() => {
    cancelAnimation(clock);
    cancelAnimation(tailClock);
    cancelAnimation(blinkClock);
    cancelAnimation(recovery);
    previousPose.value = pose.value;
    recovery.value = ready ? 1 : 0;
    clock.value = 0;
    tailClock.value = 0;
    blinkClock.value = 0;
    if (ready) {
      recovery.value = withTiming(0, { duration: 200 });
      clock.value = withRepeat(
        withTiming(36, { duration: 36000, easing: Easing.linear }),
        -1,
        false,
      );
      tailClock.value = withRepeat(
        withTiming(4.8, { duration: 4800, easing: Easing.linear }),
        -1,
        false,
      );
      blinkClock.value = withRepeat(
        withTiming(5, { duration: 5000, easing: Easing.linear }),
        -1,
        false,
      );
    }
    return () => {
      cancelAnimation(clock);
      cancelAnimation(tailClock);
      cancelAnimation(blinkClock);
      cancelAnimation(recovery);
    };
  }, [clock, tailClock, blinkClock, interactionEpoch, previousPose, ready, recovery, source.key]);
  useEffect(() => {
    // A new texture, foreground mount or readiness transition never replays an old tap.
    cancelAnimation(tickleClock);
    tickleClock.value = SQUIRREL_TICKLE_SECONDS;
    lastTickle.current = tickleEpoch;
    return () => cancelAnimation(tickleClock);
  }, [ready, source.key, tickleClock]);
  useEffect(() => {
    if (lastTickle.current === tickleEpoch) return;
    lastTickle.current = tickleEpoch;
    if (!ready || tickleClock.value < SQUIRREL_TICKLE_SECONDS) return;
    tickleClock.value = 0;
    tickleClock.value = withTiming(SQUIRREL_TICKLE_SECONDS, {
      duration: SQUIRREL_TICKLE_SECONDS * 1000,
      easing: Easing.linear,
    });
  }, [tickleEpoch, ready, source.key, tickleClock]);
  const geometry = useMemo(() => squirrelGeometry(outfitId), [outfitId]);
  // Match the complete avatar's static contentFit="contain" in wide/tall hero rects.
  const edge = Math.min(size.width, size.height);
  const uniforms = useDerivedValue(
    () => squirrelUniforms(geometry, pose.value, edge, edge, squirrelTickleAt(tickleClock.value)),
    [geometry, edge],
  );
  return (
    <View
      testID="my-home-squirrel-motion"
      style={StyleSheet.absoluteFill}
      onLayout={(event) => setSize(event.nativeEvent.layout)}
      pointerEvents="none"
      accessible={false}
    >
      {ready && squirrelMotionEffect ? (
        <Canvas
          style={{
            position: 'absolute',
            left: (size.width - edge) / 2,
            top: (size.height - edge) / 2,
            width: edge,
            height: edge,
          }}
          accessible={false}
        >
          <Fill>
            <Shader source={squirrelMotionEffect} uniforms={uniforms}>
              <ImageShader
                image={texture.value}
                fit="fill"
                rect={{ x: 0, y: 0, width: 512, height: 512 }}
                tx="decal"
                ty="decal"
              />
            </Shader>
          </Fill>
        </Canvas>
      ) : (
        fallback
      )}
    </View>
  );
}
