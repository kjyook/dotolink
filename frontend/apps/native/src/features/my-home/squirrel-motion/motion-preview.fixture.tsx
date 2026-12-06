/** Disposable Native QA only; App/index never import this entry. */
import { useEffect, useLayoutEffect, useState } from 'react';
import { Button, PixelRatio, StyleSheet, Text, View } from 'react-native';
import { Image } from 'expo-image';
import {
  Canvas,
  Fill,
  ImageShader,
  Shader,
  Skia,
  FilterMode,
  MipmapMode,
  TileMode,
  processUniforms,
  type SkImage,
} from '@shopify/react-native-skia';
import {
  MY_HOME_CATALOG,
  createDefaultMyHomeSelection,
  type MyHomeSelection,
} from '@pinpop/shared/my-home-customization';
import { NativeHomeScene } from '../home-scene';
import { nativeMyHomeArtworkCache, resolveMyHomeScene } from '../assets';
import { squirrelGeometry } from './geometry';
import { squirrelPoseAt, STILL_SQUIRREL_POSE, type SquirrelPose } from './pose';
import { prepareSquirrelTexture, squirrelMotionEffect } from './skia-squirrel';
import { squirrelUniforms } from './uniforms';
import { SquirrelTextureLoader, type PreparedTexture } from './texture-loader';

export type MotionInspectionMode =
  'live' | 'static' | 'neutral' | 'blink' | 'tail' | 'breath' | 'drowsy' | 'failure';
export interface MotionPreviewProps {
  readonly selection: MyHomeSelection;
  readonly mode: MotionInspectionMode;
  readonly active: boolean;
  readonly autoAudit?: boolean;
  readonly onAuditComplete?: () => void;
  readonly interactionEpoch?: number;
  readonly onSampleReady?: () => void | (() => void);
}
const samples: Readonly<Record<string, SquirrelPose>> = {
  neutral: STILL_SQUIRREL_POSE,
  blink: { ...STILL_SQUIRREL_POSE, closed: 1 },
  tail: squirrelPoseAt(1.2),
  breath: squirrelPoseAt(13.9),
  drowsy: squirrelPoseAt(32.6),
};
async function sourceFor(selection: MyHomeSelection) {
  const id = resolveMyHomeScene(selection).avatar[0].id;
  const file = await nativeMyHomeArtworkCache().acquire(id, PixelRatio.get() > 1 ? 2 : 1);
  return {
    kind: 'verified' as const,
    key: file.key,
    uri: file.uri,
    retain: file.retain,
    release: file.release,
  };
}

/** Sequential real Native shader readback; never preloads the 84 textures. */
async function audit(cancelled: () => boolean) {
  const effect = squirrelMotionEffect;
  if (!effect) throw new Error('Native shader compilation failed');
  const surface = Skia.Surface.Make(512, 512);
  if (!surface) throw new Error('Native readback surface unavailable');
  let neutralPairs = 0,
    fixedFeetSamples = 0;
  try {
    const canvas = surface.getCanvas();
    for (const body of MY_HOME_CATALOG.filter((item) => item.category === 'BODY')) {
      for (const outfit of [
        null,
        ...MY_HOME_CATALOG.filter((item) => item.category === 'OUTFIT').map((item) => item.id),
      ]) {
        if (cancelled()) return null;
        const selection = {
          ...createDefaultMyHomeSelection(),
          bodyId: body.id as MyHomeSelection['bodyId'],
          outfitId: outfit as MyHomeSelection['outfitId'],
        };
        const source = await sourceFor(selection);
        let image: SkImage;
        try {
          image = await prepareSquirrelTexture(source);
        } catch (error) {
          source.release();
          throw error;
        }
        const child = image.makeShaderOptions(
          TileMode.Decal,
          TileMode.Decal,
          FilterMode.Linear,
          MipmapMode.None,
          Skia.Matrix().scale(512 / image.width(), 512 / image.height()),
        );
        const paint = Skia.Paint();
        const render = () => {
          canvas.clear(Skia.Color('transparent'));
          canvas.drawPaint(paint);
          surface.flush();
          const snapshot = surface.makeImageSnapshot();
          try {
            const pixels = snapshot.readPixels();
            if (!(pixels instanceof Uint8Array)) throw new Error('Native RGBA readback failed');
            return pixels;
          } finally {
            snapshot.dispose();
          }
        };
        try {
          paint.setShader(child);
          const original = render();
          const geometry = squirrelGeometry(selection.outfitId);
          for (const [name, pose] of Object.entries(samples)) {
            const shader = effect.makeShaderWithChildren(
              processUniforms(effect, squirrelUniforms(geometry, pose, 512, 512)),
              [child],
            );
            try {
              paint.setShader(shader);
              const actual = render();
              const start = name === 'neutral' ? 0 : 478 * 512 * 4;
              for (let i = start; i < original.length; i++) {
                if (actual[i] !== original[i])
                  throw new Error(
                    `${selection.bodyId}/${selection.outfitId}/${name}: changed pixel ${i}`,
                  );
              }
              if (name === 'neutral') neutralPairs++;
              else fixedFeetSamples++;
            } finally {
              paint.setShader(null);
              shader.dispose();
            }
          }
        } finally {
          paint.dispose();
          child.dispose();
          image.dispose();
          source.release();
        }
      }
    }
    const result = { neutralPairs, fixedFeetSamples, density: PixelRatio.get() > 1 ? 2 : 1 };
    console.info('PINPOP_MOTION_NATIVE_AUDIT', JSON.stringify(result));
    return result;
  } finally {
    surface.dispose();
  }
}

function FixedSample({ selection, mode, onSampleReady }: MotionPreviewProps) {
  const [source, setSource] = useState<Awaited<ReturnType<typeof sourceFor>> | null>(null);
  useLayoutEffect(() => {
    let stale = false,
      current: Awaited<ReturnType<typeof sourceFor>> | undefined;
    setSource(null);
    void sourceFor(selection).then(
      (value) => {
        if (stale) value.release();
        else {
          current = value;
          setSource(value);
        }
      },
      () => undefined,
    );
    return () => {
      stale = true;
      current?.release();
    };
  }, [JSON.stringify(selection)]);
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
    if (!source) return;
    loader.select(mode === 'failure' ? { key: source.key + ':decode-failure', module: 0 } : source);
  }, [loader, source, mode === 'failure']);
  useLayoutEffect(() => {
    loader.commit(texture?.generation ?? null);
  }, [loader, texture]);
  useLayoutEffect(() => () => loader.dispose(), [loader]);
  const ready =
    !failed &&
    mode !== 'failure' &&
    !!source &&
    texture?.source.key === source.key &&
    size.width > 0 &&
    size.height > 0;
  useEffect(() => {
    if (ready && squirrelMotionEffect) return onSampleReady?.();
  }, [ready, mode, onSampleReady]);
  const geometry = squirrelGeometry(selection.outfitId);
  return (
    <View
      style={{ width: '100%', aspectRatio: 1 }}
      onLayout={(event) => setSize(event.nativeEvent.layout)}
      accessible
      accessibilityRole="image"
      accessibilityLabel="다람쥐 고정 동작 검사"
    >
      {ready && squirrelMotionEffect ? (
        <Canvas style={StyleSheet.absoluteFill}>
          <Fill>
            <Shader
              source={squirrelMotionEffect}
              uniforms={squirrelUniforms(
                geometry,
                samples[mode] ?? STILL_SQUIRREL_POSE,
                size.width,
                size.height,
              )}
            >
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
        <Image
          source={source ? { uri: source.uri } : undefined}
          style={StyleSheet.absoluteFill}
          contentFit="contain"
        />
      )}
      {failed && (
        <Text style={{ position: 'absolute', bottom: 0 }}>Decode 실패: 원화 fallback</Text>
      )}
    </View>
  );
}

export function NativeMyHomeMotionPreviewFixture(props: MotionPreviewProps) {
  const [result, setResult] = useState('84쌍 Native shader 중립·발 고정 검사');
  const [busy, setBusy] = useState(false);
  const [lifetime] = useState(() => ({ cancelled: false }));
  useEffect(
    () => () => {
      lifetime.cancelled = true;
    },
    [lifetime],
  );
  const run = async () => {
    setBusy(true);
    try {
      const report = await audit(() => lifetime.cancelled);
      if (report && !lifetime.cancelled)
        setResult(
          `중립 ${report.neutralPairs}/84 · 발 고정 ${report.fixedFeetSamples}/336 · ${report.density}x`,
        );
      if (report && !lifetime.cancelled) props.onAuditComplete?.();
    } catch (error) {
      if (!lifetime.cancelled) setResult(`검사 실패: ${String(error)}`);
    } finally {
      if (!lifetime.cancelled) setBusy(false);
    }
  };
  useEffect(() => {
    if (props.autoAudit) void run();
  }, [props.autoAudit]);
  return (
    <View>
      {props.mode === 'live' || props.mode === 'static' ? (
        <NativeHomeScene
          selection={props.selection}
          portrait
          active={props.active}
          reduceMotion={props.mode === 'static'}
          ambientMotion={props.mode === 'live'}
          interactionEpoch={props.interactionEpoch ?? 0}
          onReady={() => undefined}
        />
      ) : (
        <FixedSample {...props} />
      )}
      <Button
        title={busy ? 'Native 원화 검사 중…' : '84쌍 원화 검사'}
        disabled={busy}
        onPress={() => void run()}
      />
      <Text selectable>{result}</Text>
    </View>
  );
}
