import { beforeEach, describe, expect, it, vi } from 'vitest';
const runtime = vi.hoisted(() => ({
  refs: [] as any[],
  deps: [] as unknown[][],
  refIndex: 0,
  effectIndex: 0,
  width: 390,
  fontScale: 1,
  reduced: true,
  begin() {
    this.refIndex = 0;
    this.effectIndex = 0;
  },
  reset() {
    this.refs = [];
    this.deps = [];
    this.begin();
  },
}));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useRef: (value: unknown) => (runtime.refs[runtime.refIndex++] ??= { current: value }),
  useEffect: (fn: () => void, deps: unknown[]) => {
    const index = runtime.effectIndex++,
      previous = runtime.deps[index];
    if (!previous || deps.some((v, i) => v !== previous[i])) {
      runtime.deps[index] = deps;
      fn();
    }
  },
}));
vi.mock('react-native', () => ({
  View: 'view',
  Pressable: 'pressable',
  ScrollView: 'scroll',
  findNodeHandle: () => 7,
  AccessibilityInfo: {},
  StyleSheet: { create: (value: unknown) => value },
  useWindowDimensions: () => ({
    width: runtime.width,
    height: runtime.width === 320 ? 568 : 844,
    fontScale: runtime.fontScale,
  }),
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 47, bottom: 34, left: 4, right: 4 }),
}));
vi.mock('../../components/ui', () => ({
  Text: 'text',
  Button: 'button',
  SquirrelProgress: 'squirrel',
  useSquirrelReducedMotion: () => runtime.reduced,
}));
import { ExtractionLoadingScreen } from './extraction-loading-screen';
import { type ExtractionLoadingState } from './extraction-loading-model';
import { notificationJob } from './extraction-job.test-fixtures';
const state: ExtractionLoadingState = {
  generation: 1,
  jobId: 'test',
  job: notificationJob(),
  stage: 'ORGANIZING_PLACES',
  position: 0.6,
  phase: 'waiting',
};
const nodes = (root: any): any[] =>
  Array.isArray(root)
    ? root.flatMap(nodes)
    : root?.props
      ? [root, ...nodes(root.props.children)]
      : [];
const words = (root: any): string =>
  Array.isArray(root)
    ? root.map(words).join('')
    : typeof root === 'string'
      ? root
      : root?.props
        ? words(root.props.children)
        : '';
const style = (value: any): any =>
  Array.isArray(value) ? Object.assign({}, ...value.map(style)) : (value ?? {});
beforeEach(() => {
  runtime.reset();
  vi.stubGlobal('requestAnimationFrame', (callback: () => void) => {
    callback();
    return 1;
  });
  vi.stubGlobal('cancelAnimationFrame', vi.fn());
});
describe('production extraction loading presentation', () => {
  it.each([320, 390].flatMap((width) => [1, 2].map((fontScale) => ({ width, fontScale }))))(
    'renders scrolling actions and safe areas at $width dp / font scale $fontScale',
    ({ width, fontScale }) => {
      runtime.width = width;
      runtime.fontScale = fontScale;
      const close = vi.fn(),
        reload = vi.fn();
      const root = ExtractionLoadingScreen({
        state: { ...state, phase: 'error' },
        onClose: close,
        onReload: reload,
        onRetry: vi.fn(),
      });
      expect(style(root.props.style)).toMatchObject({
        paddingTop: 47,
        paddingBottom: 34,
        paddingLeft: 4,
        paddingRight: 4,
      });
      expect(root.props.accessibilityViewIsModal).toBe(true);
      const scroll = nodes(root).find((n) => n.type === 'scroll');
      expect(style(scroll.props.contentContainerStyle).flexGrow).toBe(1);
      expect(nodes(scroll).some((n) => n.props.label === '후보 다시 불러오기')).toBe(true);
      nodes(scroll)
        .find((n) => n.props.label === '후보 다시 불러오기')
        .props.onPress();
      expect(reload).toHaveBeenCalledOnce();
      const controls = nodes(root).filter((n) => n.type === 'pressable');
      for (const control of controls) {
        expect(style(control.props.style).minHeight).toBeGreaterThanOrEqual(44);
        expect(control.props.accessibilityRole).toBe('button');
        control.props.onPress();
      }
      expect(close).toHaveBeenCalledTimes(2);
      const header = nodes(root).find((n) => n.props.accessibilityRole === 'header');
      expect(header.props.accessible).toBe(true);
      expect(style(header.props.style).flex).toBe(1);
      expect(words(root)).not.toMatch(/%|ETA|Apify|Gemini|Kakao/);
    },
  );
  it('focuses once per intent and announces only bounded completion/errors', () => {
    const focus = vi.fn(),
      announce = vi.fn();
    const render = (next: ExtractionLoadingState) => {
      runtime.begin();
      return ExtractionLoadingScreen({
        state: next,
        focus,
        announce,
        onClose: vi.fn(),
        onReload: vi.fn(),
        onRetry: vi.fn(),
      });
    };
    render(state);
    render({ ...state, stage: 'CHECKING_LOCATIONS', position: 0.9 });
    expect(focus).toHaveBeenCalledExactlyOnceWith(7);
    expect(announce).not.toHaveBeenCalled();
    render({ ...state, phase: 'complete', stage: 'COMPLETE', position: 1 });
    render({ ...state, phase: 'error' });
    render({ ...state, phase: 'complete', stage: 'COMPLETE', position: 1 });
    render({ ...state, phase: 'projection-invalid' });
    expect(announce).toHaveBeenCalledTimes(2);
    expect(focus).toHaveBeenCalledOnce();
    render({ ...state, generation: 2 });
    expect(focus).toHaveBeenCalledTimes(2);
  });
  it('keeps projection corruption sticky in the UI and passes reduced motion to the artwork', () => {
    const root = ExtractionLoadingScreen({
      state: { ...state, phase: 'projection-invalid' },
      onClose: vi.fn(),
      onReload: vi.fn(),
      onRetry: vi.fn(),
    });
    expect(nodes(root).some((n) => n.type === 'button')).toBe(false);
    expect(nodes(root).find((n) => n.type === 'squirrel').props).toMatchObject({
      position: 0.6,
      reducedMotion: true,
      active: false,
    });
  });
  it.each([
    'waiting',
    'checking',
    'transferring',
    'complete',
    'error',
    'projection-invalid',
    'terminal',
  ] as const)('only animates the loading phases, including %s', (phase) => {
    const root = ExtractionLoadingScreen({
      state: { ...state, phase },
      onClose: vi.fn(),
      onReload: vi.fn(),
      onRetry: vi.fn(),
    });
    expect(nodes(root).find((node) => node.type === 'squirrel').props.active).toBe(
      ['waiting', 'checking', 'transferring'].includes(phase),
    );
  });
});
