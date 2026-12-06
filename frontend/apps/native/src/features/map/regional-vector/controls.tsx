import { useCallback, useState } from 'react';
import { Image, Pressable, StyleSheet, View } from 'react-native';
import { currentArtPreview } from './preview-runtime';
import { artRegion } from './regions';
import { nativeLightTokens } from '@pinpop/design-system/native';
import { Text } from '../../../components/ui/text';
import acorn from '../../../../assets/regional-vector/acorn-toggle.png';
import { createRegionalRetryBudget, type RegionalStatus } from './lifecycle';
import type { RegionalPilotInput } from './session';
import type { RegionalMode } from './recipe';
import type { ArtStatus } from './raster-pack';
import { translateText } from '../../../components/ui/localization';

export const REGIONAL_SCENES = [
  { id: 'seoul-forest', label: '서울숲', center: [127.0405, 37.54675], zoom: 17, detail: true },
  { id: 'seongsu', label: '성수', center: [127.0535, 37.5445], zoom: 17.4, detail: true },
  { id: 'seoul-city-hall', label: '시청', center: [126.978, 37.5665], zoom: 15.8, detail: false },
  { id: 'seomyeon', label: '서면', center: [129.0595, 35.1578], zoom: 16.8, detail: false },
  { id: 'dongseongro', label: '동성로', center: [128.5955, 35.868], zoom: 16.8, detail: false },
] as const;
export function regionalPilotEnabled() {
  return process.env.EXPO_PUBLIC_PINPOP_REGIONAL_VECTOR_PILOT === '1';
}
export function useRegionalPilot() {
  const preview = currentArtPreview();
  const startScene =
    preview?.start === 'busan-seomyeon-jeonpo'
      ? REGIONAL_SCENES[3]
      : preview?.start === 'daegu-central'
        ? REGIONAL_SCENES[4]
        : REGIONAL_SCENES[0];
  const [artStatus, setArtStatus] = useState<ArtStatus>('off');
  const [mode, setMode] = useState<RegionalMode>('illustrated');
  const [region, setRegion] = useState<(typeof REGIONAL_SCENES)[number]>(startScene);
  const [cameraIntent, setCameraIntent] = useState<NonNullable<RegionalPilotInput['cameraIntent']>>(
    { id: 1, center: [...startScene.center], zoom: startScene.zoom },
  );
  const [retry, setRetry] = useState(0);
  const [retryBudget] = useState(createRegionalRetryBudget);
  const [status, setStatus] = useState<RegionalStatus>({ phase: 'OFF', reason: null });
  const onStatus = useCallback(
    (next: RegionalStatus) =>
      setStatus((current) =>
        current.phase === next.phase &&
        current.reason === next.reason &&
        JSON.stringify(current.details) === JSON.stringify(next.details)
          ? current
          : next,
      ),
    [],
  );
  const chooseRegion = useCallback((scene: (typeof REGIONAL_SCENES)[number]) => {
    setRegion(scene);
    setCameraIntent((current) => ({
      id: current.id + 1,
      center: [...scene.center],
      zoom: scene.zoom,
    }));
  }, []);
  return {
    input: {
      mode,
      cameraIntent,
      retry,
      retryBudget,
      onStatus,
      onArtStatus: setArtStatus,
    } satisfies RegionalPilotInput,
    region,
    status,
    artStatus,
    setMode,
    chooseRegion,
    retry: () => setRetry((current) => Math.min(1, current + 1)),
  };
}
const styles = StyleSheet.create({
  controls: { position: 'absolute', top: 12, right: 20, alignItems: 'flex-end', gap: 6 },
  button: {
    minHeight: 48,
    minWidth: 44,
    paddingHorizontal: 12,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 8,
    borderRadius: nativeLightTokens.radius.full,
    borderWidth: 1,
    borderColor: nativeLightTokens.color.borderSubtle,
    backgroundColor: nativeLightTokens.color.surface,
    shadowColor: nativeLightTokens.color.navigationShadow,
    shadowOpacity: 0.12,
    shadowRadius: 6,
    shadowOffset: { width: 0, height: 2 },
    elevation: 3,
  },
  selected: { borderColor: nativeLightTokens.color.navigationSelected },
  pressed: { opacity: 0.82 },
  acorn: { width: 24, height: 24 },
  text: {
    color: nativeLightTokens.color.navigationLabel,
    fontSize: 14,
    lineHeight: 20,
    fontWeight: '700',
  },
  activeText: { color: nativeLightTokens.color.navigationSelected },
  track: {
    width: 28,
    height: 18,
    padding: 3,
    borderRadius: 9,
    backgroundColor: nativeLightTokens.color.borderSubtle,
    justifyContent: 'center',
    alignItems: 'flex-start',
  },
  activeTrack: {
    backgroundColor: nativeLightTokens.color.navigationSelected,
    alignItems: 'flex-end',
  },
  thumb: {
    width: 12,
    height: 12,
    borderRadius: 6,
    backgroundColor: nativeLightTokens.color.surface,
  },
  attribution: {
    position: 'absolute',
    bottom: 6,
    left: 10,
    right: 76,
    color: '#554C3C',
    fontSize: 9,
    textShadowColor: '#FFFCF6',
    textShadowRadius: 2,
  },
});

/** Only the two user-facing presentations; selection stays in this session. */
export function RegionalPilotControls({
  pilot,
  topInset = 12,
}: {
  readonly topInset?: number;
  readonly pilot: ReturnType<typeof useRegionalPilot>;
}) {
  const [pressed, setPressed] = useState(false);
  const [citiesOpen, setCitiesOpen] = useState(false);
  const preview = currentArtPreview();
  const enabled = pilot.input.mode === 'illustrated';
  const failed = enabled && (pilot.artStatus === 'fallback' || pilot.status.phase === 'FALLBACK');
  return (
    <View
      pointerEvents="box-none"
      style={[styles.controls, { top: topInset }]}
      testID="regional-vector-controls"
    >
      <Pressable
        accessibilityRole="switch"
        accessibilityLabel={translateText('도토리 지도')}
        accessibilityHint={translateText('제작된 지역에서 손그림 지도를 표시합니다. 다른 지역과 멀리 축소한 화면은 기본 지도로 표시합니다.')}
        accessibilityState={{ checked: enabled }}
        style={[styles.button, enabled && styles.selected, pressed && styles.pressed]}
        onPressIn={() => setPressed(true)}
        onPressOut={() => setPressed(false)}
        onPress={() => pilot.setMode(enabled ? 'geometry' : 'illustrated')}
      >
        <Image source={acorn} style={styles.acorn} resizeMode="contain" accessible={false} />
        <Text style={[styles.text, enabled && styles.activeText]}>도토리 지도</Text>
        <View accessible={false} style={[styles.track, enabled && styles.activeTrack]}>
          <View style={styles.thumb} />
        </View>
      </Pressable>
      {preview ? (
        <>
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={translateText('검토 도시 이동')}
            style={styles.button}
            onPress={() => setCitiesOpen((value) => !value)}
          >
            <Text style={styles.text}>검토 도시</Text>
          </Pressable>
          {citiesOpen ? (
            <View style={styles.button} testID="art-preview-cities">
              {[REGIONAL_SCENES[3], REGIONAL_SCENES[4]].map((scene) => (
                <Pressable
                  key={scene.id}
                  accessibilityRole="button"
                  accessibilityLabel={translateText(`${scene.label} 검토`)}
                  style={styles.button}
                  onPress={() => {
                    pilot.chooseRegion(scene);
                    setCitiesOpen(false);
                  }}
                >
                  <Text style={styles.text}>{scene.label}</Text>
                </Pressable>
              ))}
            </View>
          ) : null}
        </>
      ) : null}
      {failed && pilot.input.retry === 0 ? (
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={translateText('도토리 지도 다시 준비')}
          style={styles.button}
          onPress={pilot.retry}
        >
          <Text style={styles.text}>다시 시도</Text>
        </Pressable>
      ) : null}
    </View>
  );
}

export function RegionalMapAttribution() {
  return (
    <Text pointerEvents="none" style={styles.attribution} translate={false}>
      {artRegion('busan-seomyeon-jeonpo').attribution}
    </Text>
  );
}
