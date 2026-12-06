import { beforeEach, afterEach, expect, it, vi } from 'vitest';
import { elements, hooks } from '../native-sheet-test-support';
vi.mock('react', async (original) => {
  const actual = await original<typeof import('react')>();
  const { hooks: h } = await import('../native-sheet-test-support');
  return {
    ...actual,
    useState: h.useState.bind(h),
    useRef: h.useRef.bind(h),
    useMemo: h.useMemo.bind(h),
    useEffect: h.useEffect.bind(h),
    useCallback: (fn: unknown, deps: unknown[]) => h.useMemo(() => fn, deps),
  };
});
vi.mock('react-native', () => ({
  Platform: { OS: 'ios' },
  Pressable: 'Pressable',
  Image: 'Image',
  ScrollView: 'ScrollView',
  Text: 'Text',
  View: 'View',
  StyleSheet: { create: (x: unknown) => x },
}));
vi.mock('../../../components/ui/text', () => ({ Text: 'Text' }));
import {
  RegionalPilotControls,
  regionalPilotEnabled,
  useRegionalPilot,
} from './controls';
import screenSource from '../map-validation-screen.tsx?raw';
const preview = vi.hoisted(() => ({ value: null as null | { origin: string; start: 'busan-seomyeon-jeonpo' | 'daegu-central' } }));
vi.mock('./preview-runtime', () => ({ currentArtPreview: () => preview.value }));
let pilot!: ReturnType<typeof useRegionalPilot>;
const render = () =>
  hooks.render(() => {
    pilot = useRegionalPilot();
    return RegionalPilotControls({ pilot });
  });
beforeEach(() => {
  hooks.reset();
  preview.value = null;
  delete process.env.EXPO_PUBLIC_PINPOP_REGIONAL_VECTOR_PILOT;
});
afterEach(() => {
  hooks.reset();
  preview.value = null;
  delete process.env.EXPO_PUBLIC_PINPOP_REGIONAL_VECTOR_PILOT;
});
it('keeps the pilot opt-in and starts with illustrated mode enabled', () => {
  expect(regionalPilotEnabled()).toBe(false);
  process.env.EXPO_PUBLIC_PINPOP_REGIONAL_VECTOR_PILOT = '1';
  expect(regionalPilotEnabled()).toBe(true);
  expect(screenSource).toContain('regionalPilot={regionalEnabled ? regionalPilot.input : undefined}');
  expect(screenSource.indexOf('<RegionalPilotControls')).toBeGreaterThan(screenSource.indexOf('style={styles.productMapFrame}'));
  render();
  expect(pilot.input.mode).toBe('illustrated');
});
it('offers one accessible artwork switch, preserves camera and resets on a new session', () => {
  let tree = render();
  const camera = pilot.input.cameraIntent;
  const button = () => elements(tree, (n) => n.type === 'Pressable')[0]!;
  expect(elements(tree, (n) => n.type === 'Pressable')).toHaveLength(1);
  expect(button().props.accessibilityRole).toBe('switch');
  expect(button().props.accessibilityLabel).toBe('도토리 지도');
  expect(button().props.accessibilityState.checked).toBe(true);
  expect(button().props.style.some((s: { minHeight?: number; minWidth?: number }) => (s?.minHeight ?? 0) >= 44 && (s?.minWidth ?? 0) >= 44)).toBe(true);
  button().props.onPress(); tree = render();
  expect(pilot.input.mode).toBe('geometry');
  expect(button().props.accessibilityState.checked).toBe(false);
  expect(pilot.input.cameraIntent).toBe(camera);
  button().props.onPress(); tree = render();
  expect(pilot.input.mode).toBe('illustrated');
  expect(pilot.input.cameraIntent).toBe(camera);
  button().props.onPress(); render();
  hooks.reset(); render();
  expect(pilot.input.mode).toBe('illustrated');
});
it.each(['vector', 'artwork'])('offers the bounded explicit retry only after a failed enabled %s attempt', (kind) => {
  render();
  pilot.setMode('geometry'); render();
  if (kind === 'artwork') pilot.input.onArtStatus('fallback');
  else pilot.input.onStatus({ phase: 'FALLBACK', reason: 'TIMEOUT' });
  let tree = render();
  expect(elements(tree, (n) => n.props.accessibilityLabel === '도토리 지도 다시 준비')).toHaveLength(0);
  pilot.setMode('illustrated'); tree = render();
  const retry = elements(tree, (n) => n.props.accessibilityLabel === '도토리 지도 다시 준비');
  expect(retry).toHaveLength(1);
  retry[0]!.props.onPress(); tree = render();
  pilot.retry(); render();
  expect(pilot.input.retry).toBe(1);
  expect(elements(tree, (n) => n.props.accessibilityLabel === '도토리 지도 다시 준비')).toHaveLength(0);
  expect(Object.keys(pilot.status).sort()).toEqual(['phase', 'reason']);
});

it('offers city camera intents only in the marked local preview', () => {
  preview.value = { origin: 'http://pinpop.local:8765', start: 'busan-seomyeon-jeonpo' };
  let tree = render();
  expect(pilot.input.cameraIntent?.center).toEqual([129.0595, 35.1578]);
  const mode = pilot.input.mode;
  elements(tree, (n) => n.props.accessibilityLabel === '검토 도시 이동')[0]!.props.onPress();
  tree = render();
  expect(elements(tree, (n) => n.props.testID === 'art-preview-cities')).toHaveLength(1);
  elements(tree, (n) => n.props.accessibilityLabel === '동성로 검토')[0]!.props.onPress();
  tree = render();
  expect(pilot.input.cameraIntent).toEqual({ id: 2, center: [128.5955, 35.868], zoom: 16.8 });
  expect(pilot.input.mode).toBe(mode);
  expect(elements(tree, (n) => n.props.testID === 'art-preview-cities')).toHaveLength(0);
  preview.value = null;
  tree = render();
  expect(elements(tree, (n) => n.props.accessibilityLabel === '검토 도시 이동')).toHaveLength(0);
});
