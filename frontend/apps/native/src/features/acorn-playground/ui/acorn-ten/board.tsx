import { memo, useEffect, useRef } from 'react';
import { Animated as RNAnimated, StyleSheet, View } from 'react-native';
import { Image } from 'expo-image';
import { Gesture, GestureDetector, GestureHandlerRootView } from 'react-native-gesture-handler';
import Animated, { runOnJS, useAnimatedStyle, useSharedValue } from 'react-native-reanimated';
import {
  ACORN_TEN_COLUMNS,
  ACORN_TEN_ROWS,
  ACORN_TEN_SELECTION_COVERAGE,
  cellsCoveredBySelection,
  type AcornTenLayout,
  type AcornTenRect,
} from '@pinpop/shared/acorn-playground';
import { Text } from '../../../../components/ui';
import { PLAYGROUND_ART } from '../../assets';
import { C, Tray, WoodPanel } from '../kit';

export type BoardPop = Readonly<{ id: number; rect: AcornTenRect; acorns: number }>;

export interface AcornTenBoardProps {
  readonly cells: readonly number[];
  /** Board number; a change replays the deal-in animation. */
  readonly boardIndex: number;
  readonly width: number;
  readonly enabled: boolean;
  readonly reduced: boolean;
  readonly pops: readonly BoardPop[];
  /** A valid rectangle to wiggle after the player has been stuck for a while; null otherwise. */
  readonly hint: AcornTenRect | null;
  /** Finger released over at least one cell; the rect is the Shared 50% coverage bounding box. */
  readonly onSelect: (rect: AcornTenRect) => void;
}

const PADDING = 10;
/** Wood rim (4) + wood padding (6) on each side, matching Figma's 372 board around a 344 tray. */
const FRAME = 10;

/**
 * Worklet copy of Shared `cellsCoveredBySelection` so the highlight follows the finger on the UI
 * thread; the release is re-checked on JS with the Shared function itself.
 */
function coveredOnUi(x0: number, y0: number, x1: number, y1: number, size: number): number[] {
  'worklet';
  const left = Math.min(x0, x1);
  const right = Math.max(x0, x1);
  const top = Math.min(y0, y1);
  const bottom = Math.max(y0, y1);
  let c0 = 99;
  let r0 = 99;
  let c1 = -1;
  let r1 = -1;
  for (let r = 0; r < ACORN_TEN_ROWS; r += 1) {
    const h = Math.max(0, Math.min(bottom, (r + 1) * size) - Math.max(top, r * size));
    if (h === 0) continue;
    for (let c = 0; c < ACORN_TEN_COLUMNS; c += 1) {
      const w = Math.max(0, Math.min(right, (c + 1) * size) - Math.max(left, c * size));
      if (w * h < size * size * ACORN_TEN_SELECTION_COVERAGE) continue;
      c0 = Math.min(c0, c);
      r0 = Math.min(r0, r);
      c1 = Math.max(c1, c);
      r1 = Math.max(r1, r);
    }
  }
  // Same anchors as Shared: the cells under the start and end points are always selected.
  const anchors = [x0, y0, x1, y1];
  for (let i = 0; i < 4; i += 2) {
    const x = anchors[i]!;
    const y = anchors[i + 1]!;
    const c = x === right && right > left ? Math.ceil(x / size) - 1 : Math.floor(x / size);
    const r = y === bottom && bottom > top ? Math.ceil(y / size) - 1 : Math.floor(y / size);
    if (c < 0 || c >= ACORN_TEN_COLUMNS || r < 0 || r >= ACORN_TEN_ROWS) continue;
    c0 = Math.min(c0, c);
    r0 = Math.min(r0, r);
    c1 = Math.max(c1, c);
    r1 = Math.max(r1, r);
  }
  return c1 < 0 ? [] : [c0, r0, c1, r1];
}

const Cell = memo(function Cell({
  value,
  size,
  index,
  boardIndex,
  reduced,
  hinted,
}: {
  value: number;
  size: number;
  index: number;
  boardIndex: number;
  reduced: boolean;
  hinted: boolean;
}) {
  const enter = useRef(new RNAnimated.Value(reduced ? 1 : 0)).current;
  const wiggle = useRef(new RNAnimated.Value(0)).current;
  useEffect(() => {
    if (!hinted || reduced) {
      wiggle.setValue(0);
      return;
    }
    const loop = RNAnimated.loop(
      RNAnimated.sequence([
        RNAnimated.timing(wiggle, { toValue: 1, duration: 80, useNativeDriver: true }),
        RNAnimated.timing(wiggle, { toValue: -1, duration: 160, useNativeDriver: true }),
        RNAnimated.timing(wiggle, { toValue: 1, duration: 160, useNativeDriver: true }),
        RNAnimated.timing(wiggle, { toValue: 0, duration: 80, useNativeDriver: true }),
        RNAnimated.delay(700),
      ]),
    );
    loop.start();
    return () => loop.stop();
  }, [hinted, reduced, wiggle]);
  useEffect(() => {
    if (reduced) {
      enter.setValue(1);
      return;
    }
    enter.setValue(0);
    const animation = RNAnimated.timing(enter, {
      toValue: 1,
      duration: 220,
      delay: index * 9,
      useNativeDriver: true,
    });
    animation.start();
    return () => animation.stop();
  }, [boardIndex, reduced, enter, index]);
  if (value === 0)
    return (
      <View style={{ width: size, height: size, alignItems: 'center', justifyContent: 'center' }}>
        <View style={styles.emptyDot} />
      </View>
    );
  return (
    <RNAnimated.View
      style={{
        width: size,
        height: size,
        alignItems: 'center',
        justifyContent: 'center',
        opacity: enter,
        transform: [
          { translateY: enter.interpolate({ inputRange: [0, 1], outputRange: [-14, 0] }) },
          { rotate: wiggle.interpolate({ inputRange: [-1, 1], outputRange: ['-12deg', '12deg'] }) },
        ],
      }}
    >
      {hinted && reduced ? <View style={[styles.hintRing, { borderRadius: size / 2 }]} /> : null}
      <Image source={PLAYGROUND_ART.tile} style={{ width: size * 0.93, height: size * 0.93 }} accessible={false} />
      <Text
        style={[styles.number, { fontSize: Math.round(size * 0.44), lineHeight: Math.round(size * 0.56), top: size * 0.36 }]}
        maxFontSizeMultiplier={1}
      >
        {value}
      </Text>
    </RNAnimated.View>
  );
});

function PopBurst({ pop, size, reduced }: { pop: BoardPop; size: number; reduced: boolean }) {
  const progress = useRef(new RNAnimated.Value(0)).current;
  useEffect(() => {
    const animation = RNAnimated.timing(progress, { toValue: 1, duration: reduced ? 500 : 750, useNativeDriver: true });
    animation.start();
    return () => animation.stop();
  }, [progress, reduced]);
  const cx = ((pop.rect.c0 + pop.rect.c1 + 1) / 2) * size;
  const cy = ((pop.rect.r0 + pop.rect.r1 + 1) / 2) * size;
  const particles = reduced ? [] : [0, 1, 2, 3, 4, 5, 6, 7];
  return (
    <View pointerEvents="none" style={[StyleSheet.absoluteFill]}>
      {particles.map((i) => {
        const angle = (i / particles.length) * Math.PI * 2;
        return (
          <RNAnimated.View
            key={i}
            style={[
              styles.particle,
              {
                left: cx - 4,
                top: cy - 4,
                backgroundColor: i % 2 ? '#F7B731' : '#5CCB8A',
                opacity: progress.interpolate({ inputRange: [0, 0.8, 1], outputRange: [1, 0.8, 0] }),
                transform: [
                  { translateX: progress.interpolate({ inputRange: [0, 1], outputRange: [0, Math.cos(angle) * size * 0.9] }) },
                  { translateY: progress.interpolate({ inputRange: [0, 1], outputRange: [0, Math.sin(angle) * size * 0.9] }) },
                ],
              },
            ]}
          />
        );
      })}
      <RNAnimated.Text
        style={[
          styles.plus,
          {
            left: cx - 40,
            top: cy - 20,
            opacity: progress.interpolate({ inputRange: [0, 0.7, 1], outputRange: [1, 1, 0] }),
            transform: [{ translateY: progress.interpolate({ inputRange: [0, 1], outputRange: [0, -28] }) }],
          },
        ]}
      >
        +{pop.acorns}
      </RNAnimated.Text>
    </View>
  );
}

/** 6×9 Acorn Ten board with a UI-thread drag rectangle snapped to the covered cells. */
export function AcornTenBoard({ cells, boardIndex, width, enabled, reduced, pops, hint, onSelect }: AcornTenBoardProps) {
  const size = Math.floor((width - FRAME * 2 - PADDING * 2) / ACORN_TEN_COLUMNS);
  const height = size * ACORN_TEN_ROWS;
  const start = useSharedValue({ x: 0, y: 0 });
  const box = useSharedValue<number[]>([]);
  const release = (x0: number, y0: number, x1: number, y1: number) => {
    const layout: AcornTenLayout = { originX: 0, originY: 0, cellWidth: size, cellHeight: size };
    const rect = cellsCoveredBySelection({ x0, y0, x1, y1 }, layout);
    if (rect) onSelect(rect);
  };
  const pan = Gesture.Pan()
    .enabled(enabled)
    .minDistance(0)
    .onBegin((event) => {
      'worklet';
      const x = event.x - PADDING;
      const y = event.y - PADDING;
      start.value = { x, y };
      box.value = coveredOnUi(x, y, x, y, size);
    })
    .onUpdate((event) => {
      'worklet';
      box.value = coveredOnUi(start.value.x, start.value.y, event.x - PADDING, event.y - PADDING, size);
    })
    .onEnd((event) => {
      'worklet';
      runOnJS(release)(start.value.x, start.value.y, event.x - PADDING, event.y - PADDING);
    })
    .onFinalize(() => {
      'worklet';
      box.value = [];
    });
  const highlight = useAnimatedStyle(() => {
    const b = box.value;
    if (b.length < 4) return { opacity: 0, left: 0, top: 0, width: 0, height: 0 };
    return {
      opacity: 1,
      left: b[0]! * size,
      top: b[1]! * size,
      width: (b[2]! - b[0]! + 1) * size,
      height: (b[3]! - b[1]! + 1) * size,
    };
  });
  return (
    <WoodPanel style={[styles.frame, { width }]}>
      <Tray style={{ padding: PADDING }}>
        <GestureHandlerRootView style={{ width: size * ACORN_TEN_COLUMNS, height }}>
          <View pointerEvents="none" style={styles.grid} testID="acorn-ten-cells">
            {cells.map((value, index) => (
              <Cell
                key={index}
                value={value}
                size={size}
                index={index}
                boardIndex={boardIndex}
                reduced={reduced}
                hinted={
                  hint !== null &&
                  index % ACORN_TEN_COLUMNS >= hint.c0 &&
                  index % ACORN_TEN_COLUMNS <= hint.c1 &&
                  Math.floor(index / ACORN_TEN_COLUMNS) >= hint.r0 &&
                  Math.floor(index / ACORN_TEN_COLUMNS) <= hint.r1
                }
              />
            ))}
          </View>
          <Animated.View pointerEvents="none" style={[styles.highlight, highlight]} />
          {pops.map((pop) => (
            <PopBurst key={pop.id} pop={pop} size={size} reduced={reduced} />
          ))}
          {/* One transparent touch layer above every acorn: a drag may start on a tile or between tiles. */}
          <GestureDetector gesture={pan}>
            <View style={styles.touch} testID="acorn-ten-board" />
          </GestureDetector>
        </GestureHandlerRootView>
      </Tray>
    </WoodPanel>
  );
}

const styles = StyleSheet.create({
  frame: { padding: FRAME - 4, alignSelf: 'center' },
  // Reaches into the tray padding so a drag started at the board edge still selects edge cells.
  touch: { position: 'absolute', left: -PADDING, top: -PADDING, right: -PADDING, bottom: -PADDING },
  emptyDot: { width: 8, height: 8, borderRadius: 4, backgroundColor: '#E6D3B8' },
  hintRing: { position: 'absolute', left: 2, right: 2, top: 2, bottom: 2, borderWidth: 3, borderColor: C.orange },
  grid: { flexDirection: 'row', flexWrap: 'wrap' },
  number: { position: 'absolute', fontWeight: '700', color: C.ink, textAlign: 'center', left: 0, right: 0 },
  highlight: {
    position: 'absolute',
    borderRadius: 16,
    borderWidth: 3.5,
    borderColor: C.green,
    backgroundColor: 'rgba(46,173,99,0.22)',
    shadowColor: C.green,
    shadowOpacity: 0.6,
    shadowRadius: 5,
    shadowOffset: { width: 0, height: 0 },
  },
  particle: { position: 'absolute', width: 8, height: 8, borderRadius: 4 },
  plus: { position: 'absolute', width: 80, textAlign: 'center', fontSize: 24, fontWeight: '700', color: C.orange },
});
