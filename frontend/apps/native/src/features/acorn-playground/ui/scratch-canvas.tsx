import { useEffect } from 'react';
import { StyleSheet } from 'react-native';
import { Canvas, Group, Path, RoundedRect, Skia } from '@shopify/react-native-skia';
import { Gesture, GestureDetector } from 'react-native-gesture-handler';
import { runOnJS, useDerivedValue, useSharedValue } from 'react-native-reanimated';

export interface ScratchCanvasProps {
  readonly size: number;
  readonly gap: number;
  readonly enabled: boolean;
  /** Called once per newly touched cell (0..8, row-major). */
  readonly onCell: (index: number) => void;
  readonly onStart: () => void;
}

const MAX_POINTS = 3000;
const BRUSH = 46;
const COVER = '#A79BE0';
const COVER_EDGE = '#8C7DD0';

/**
 * Skia scratch mask: violet cover tiles in one layer, erased along the finger with a clear
 * blend stroke. The finger path lives in a shared value (UI thread); only first touches of a
 * cell cross to JS.
 */
export function ScratchCanvas({ size, gap, enabled, onCell, onStart }: ScratchCanvasProps) {
  const points = useSharedValue<number[]>([]);
  const touched = useSharedValue(0);
  const cell = (size - gap * 2) / 3;
  useEffect(() => {
    points.value = [];
    touched.value = 0;
  }, [size, points, touched]);
  const path = useDerivedValue(() => {
    const result = Skia.Path.Make();
    const list = points.value;
    let move = true;
    for (let i = 0; i + 1 < list.length; i += 2) {
      const x = list[i]!;
      const y = list[i + 1]!;
      if (x < 0) {
        move = true;
        continue;
      }
      if (move) {
        result.moveTo(x, y);
        result.lineTo(x + 0.1, y);
        move = false;
      } else result.lineTo(x, y);
    }
    return result;
  });
  const track = (x: number, y: number, start: boolean) => {
    'worklet';
    const list = points.value;
    if (list.length < MAX_POINTS) points.value = start ? [...list, -1, -1, x, y] : [...list, x, y];
    const column = Math.floor(x / (cell + gap));
    const row = Math.floor(y / (cell + gap));
    if (column < 0 || column > 2 || row < 0 || row > 2) return;
    const index = row * 3 + column;
    const bit = 1 << index;
    if ((touched.value & bit) === 0) {
      touched.value |= bit;
      runOnJS(onCell)(index);
    }
  };
  const pan = Gesture.Pan()
    .enabled(enabled)
    .minDistance(0)
    .onBegin((event) => {
      'worklet';
      runOnJS(onStart)();
      track(event.x, event.y, true);
    })
    .onUpdate((event) => {
      'worklet';
      track(event.x, event.y, false);
    });
  const tiles = [0, 1, 2, 3, 4, 5, 6, 7, 8].map((index) => ({
    x: (index % 3) * (cell + gap),
    y: Math.floor(index / 3) * (cell + gap),
  }));
  // Five-point ★ on each cover (Figma G2), erased with the cover.
  const star = (cx: number, cy: number, r: number) => {
    const path = Skia.Path.Make();
    for (let i = 0; i < 10; i += 1) {
      const radius = i % 2 === 0 ? r : r * 0.45;
      const angle = -Math.PI / 2 + (i * Math.PI) / 5;
      const x = cx + Math.cos(angle) * radius;
      const y = cy + Math.sin(angle) * radius;
      if (i === 0) path.moveTo(x, y);
      else path.lineTo(x, y);
    }
    path.close();
    return path;
  };
  return (
    <GestureDetector gesture={pan}>
      <Canvas style={[StyleSheet.absoluteFill, { width: size, height: size }]}>
        <Group layer>
          {tiles.map((tile, index) => (
            <Group key={index}>
              <RoundedRect x={tile.x} y={tile.y} width={cell} height={cell} r={18} color={COVER_EDGE} />
              <RoundedRect x={tile.x + 3} y={tile.y + 3} width={cell - 6} height={cell - 9} r={16} color={COVER} />
              <Path path={star(tile.x + cell / 2, tile.y + cell / 2 - 2, cell * 0.11)} color="rgba(255,255,255,0.8)" />
            </Group>
          ))}
          <Path
            path={path}
            style="stroke"
            strokeWidth={BRUSH}
            strokeCap="round"
            strokeJoin="round"
            color="black"
            blendMode="clear"
          />
        </Group>
      </Canvas>
    </GestureDetector>
  );
}
