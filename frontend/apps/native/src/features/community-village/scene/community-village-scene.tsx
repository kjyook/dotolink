import { Component, useCallback, useEffect, useRef, useState, type ReactNode } from 'react';
import { AccessibilityInfo, StyleSheet, View, type LayoutChangeEvent } from 'react-native';
import { Image } from 'expo-image';
import { useSharedValue } from 'react-native-reanimated';
import { useSquirrelReducedMotion } from '../../../components/ui';
import { COLORS } from '../model/art';
import { reducedWallMs, villagePhase, villageTau } from '../model/clock';
import { reactionsForTarget } from '../model/dispatch';
import { coverProjection, type Projection } from '../model/projection';
import { nextSquirrel, pushReaction, SQUIRREL_VISIBLE_MS, type VillageReaction } from '../model/reactions';
import type { VillageTarget } from '../model/targets';
import { VILLAGE_BACKGROUND } from './assets';
import { loadVillageCanvas } from './canvas-loader';
import { SquirrelPeek, type SquirrelRenderer } from './squirrel-peek';
import { useVillageClock } from './use-village-clock';
import { VillageTouchLayer } from './village-touch-layer';
import { translateText } from '../../../components/ui/localization';

const REDUCED_SQUIRREL_MS = 2_600;

class CanvasBoundary extends Component<{ children: ReactNode; onError: () => void }, { failed: boolean }> {
  state = { failed: false };
  static getDerivedStateFromError() {
    return { failed: true };
  }
  componentDidCatch() {
    this.props.onError();
  }
  render() {
    return this.state.failed ? null : this.props.children;
  }
}

/** Static fallback: cover background plus the current phase as flat tints, no hit targets. */
function StaticTint({ running }: { readonly running: boolean }) {
  const [wallMs, setWallMs] = useState(() => Date.now());
  useEffect(() => {
    if (!running) return;
    const timer = setInterval(() => setWallMs(Date.now()), 4_000);
    return () => clearInterval(timer);
  }, [running]);
  const phase = villagePhase(villageTau(reducedWallMs(wallMs)));
  return (
    <>
      <View pointerEvents="none" style={[StyleSheet.absoluteFill, { backgroundColor: COLORS.golden, opacity: phase.golden * 0.25 }]} />
      <View pointerEvents="none" style={[StyleSheet.absoluteFill, { backgroundColor: COLORS.night, opacity: phase.dark * 0.55 }]} />
    </>
  );
}

interface Peek {
  readonly spot: number;
  readonly startMs: number;
}

export interface CommunityVillageSceneProps {
  /** Community route shown with no covering surface; the clock also stops in the background. */
  readonly active: boolean;
  /** Optional animated renderer for the bundled squirrel (App injects `NativeBrandSquirrel`). */
  readonly squirrelRenderer?: SquirrelRenderer;
  /**
   * Optional: called with the building index after its in-place reaction, through the same
   * path for touch and accessibility activation. Props and bushes never call it. Returns true
   * when it opens its own UI (a sheet that announces itself), so the scene skips its announcement.
   */
  readonly onBuildingPress?: (buildingIndex: number) => boolean | void;
  readonly testID?: string;
}

/** Community tab village: light, a 48-second day and in-place tap reactions over the village art. */
export function CommunityVillageScene({
  active,
  squirrelRenderer,
  onBuildingPress,
  testID = 'community-village',
}: CommunityVillageSceneProps) {
  const reduced = useSquirrelReducedMotion();
  const { sceneMs, running } = useVillageClock(active);
  const reactions = useSharedValue<readonly VillageReaction[]>([]);
  const [projection, setProjection] = useState<Projection | null>(null);
  const [canvasReady, setCanvasReady] = useState(false);
  const [canvasFailed, setCanvasFailed] = useState(false);
  const [peek, setPeek] = useState<Peek | null>(null);
  const peekRef = useRef<Peek | null>(null);
  const hideTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const seed = useRef(1);
  const VillageCanvas = canvasFailed ? null : loadVillageCanvas();

  const hidePeek = useCallback(() => {
    if (hideTimer.current) clearTimeout(hideTimer.current);
    hideTimer.current = null;
    peekRef.current = null;
    setPeek(null);
  }, []);
  useEffect(() => {
    if (running) return;
    reactions.value = [];
    hidePeek();
  }, [running, hidePeek]);
  useEffect(() => hidePeek, [hidePeek]);

  const onLayout = (event: LayoutChangeEvent) => {
    const { width, height } = event.nativeEvent.layout;
    if (width > 0 && height > 0 && (projection?.width !== width || projection.height !== height))
      setProjection(coverProjection(width, height));
  };
  const onReady = useCallback(() => setCanvasReady(true), []);
  const onCanvasError = useCallback(() => setCanvasFailed(true), []);

  const onTarget = (target: VillageTarget) => {
    if (!running) return;
    const now = sceneMs.value;
    let list = reactions.value;
    for (const reaction of reactionsForTarget(target, now, seed.current++ * 7919, reduced))
      list = pushReaction(list, reaction, now);
    reactions.value = list;
    if (target.kind === 'bush') {
      const next = nextSquirrel(peekRef.current, target.index, now);
      peekRef.current = next;
      setPeek(next);
      if (hideTimer.current) clearTimeout(hideTimer.current);
      const visibleMs = reduced ? REDUCED_SQUIRREL_MS : SQUIRREL_VISIBLE_MS;
      hideTimer.current = setTimeout(hidePeek, next.startMs + visibleMs - now);
    }
    const opened = target.kind === 'building' && onBuildingPress?.(target.index) === true;
    if (!opened) AccessibilityInfo.announceForAccessibility(translateText(target.announcement));
  };

  const interactive = VillageCanvas !== null && canvasReady && projection !== null;
  return (
    <View testID={testID} style={styles.root} onLayout={onLayout}>
      <Image
        source={VILLAGE_BACKGROUND}
        contentFit="cover"
        accessible={false}
        style={StyleSheet.absoluteFill}
      />
      {VillageCanvas === null ? <StaticTint running={running} /> : null}
      {VillageCanvas !== null && projection !== null ? (
        <CanvasBoundary onError={onCanvasError}>
          <VillageCanvas
            projection={projection}
            sceneMs={sceneMs}
            reactions={reactions}
            reduced={reduced}
            onReady={onReady}
            onError={onCanvasError}
          />
        </CanvasBoundary>
      ) : null}
      {interactive && peek ? (
        <SquirrelPeek
          key={`${peek.spot}:${peek.startMs}`}
          projection={projection}
          spot={peek.spot}
          startMs={peek.startMs}
          sceneMs={sceneMs}
          reduced={reduced}
          renderer={squirrelRenderer}
        />
      ) : null}
      {interactive && running ? <VillageTouchLayer projection={projection} onTarget={onTarget} /> : null}
    </View>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1, overflow: 'hidden', backgroundColor: '#E9DCC3' },
});
