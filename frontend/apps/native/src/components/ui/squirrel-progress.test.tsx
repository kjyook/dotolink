import { beforeEach, describe, expect, it, vi } from 'vitest';
const animation = vi.hoisted(() => ({
  timing: vi.fn(() => ({ start: vi.fn(), stop: vi.fn() })),
  setValue: vi.fn(),
}));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useState: (value: unknown) => [value, vi.fn()],
  useRef: (value: unknown) => ({ current: value }),
  useEffect: (fn: () => void) => fn(),
}));
vi.mock('react-native', () => ({
  View: 'view',
  Image: 'image',
  AccessibilityInfo: {},
  AppState: { currentState: 'active', addEventListener: () => ({ remove: vi.fn() }) },
  Easing: { linear: 'linear' },
  StyleSheet: { create: (value: unknown) => value, absoluteFill: { position: 'absolute' } },
  Animated: {
    View: 'animated',
    timing: animation.timing,
    Value: class {
      constructor(readonly value: number) {}
      setValue = animation.setValue;
      interpolate(config: any) {
        return { value: this.value, config };
      }
    },
  },
}));
const localRequire = require('node:module').createRequire(import.meta.url);
localRequire.cache[localRequire.resolve('react-native-svg')] = { exports: { SvgXml: 'svg' } };
import { SquirrelProgress, squirrelProgressGeometry } from './squirrel-progress';
import { SquirrelRunner } from './squirrel-runner';
import { SquirrelTrail } from './squirrel-trail';
const nodes = (root: any): any[] =>
  Array.isArray(root)
    ? root.flatMap(nodes)
    : root?.props
      ? [root, ...nodes(root.props.children)]
      : [];
beforeEach(() => vi.clearAllMocks());
describe('determinate squirrel artwork', () => {
  it('reuses all 24 nonempty footprint design SVGs', () => {
    const fs = localRequire('node:fs');
    const assets = JSON.parse(
      fs.readFileSync(
        new URL('../../../assets/squirrel-progress/footprints.json', import.meta.url),
        'utf8',
      ),
    );
    for (const variant of [assets.empty, assets.filled]) {
      expect(variant).toHaveLength(12);
      for (const svg of variant) {
        expect(svg).toMatch(/<svg\b[^>]*width="11"[^>]*height="11"/);
        expect(svg).toContain('viewBox="0 0 11 11"');
        expect(svg).toMatch(/<ellipse\b[^>]*r[xy]="[\d.]+"/);
        expect(svg).toContain('</svg>');
      }
    }
  });
  it.each([264, 334, 350])(
    'keeps the squirrel and twelve rotated footprints inside width %s',
    (width) => {
      for (const position of [0, 0.25, 0.6, 0.9, 1]) {
        const geometry = squirrelProgressGeometry(width, position);
        expect(geometry.squirrelLeft).toBe((width - 64) * position);
        expect(geometry.squirrelLeft + 64).toBeLessThanOrEqual(width);
        expect(geometry.filledCount).toBe(Math.floor(position * 12));
        expect(geometry.footprints).toHaveLength(12);
        const extent =
          11 *
          (Math.abs(Math.sin((102 * Math.PI) / 180)) + Math.abs(Math.cos((102 * Math.PI) / 180)));
        for (const paw of geometry.footprints) {
          expect(paw.left + 5.5 - extent / 2).toBeGreaterThanOrEqual(0);
          expect(paw.left + 5.5 + extent / 2).toBeLessThanOrEqual(width);
        }
      }
    },
  );
  it.each([0, 0.25, 0.6, 0.9, 1])(
    'renders actual assets with immediate reduced-motion position %s',
    (position) => {
      const root = SquirrelProgress({ position, reducedMotion: true, width: 264 });
      expect(animation.timing).not.toHaveBeenCalled();
      expect(animation.setValue).toHaveBeenCalledWith(position);
      expect(
        nodes(root).filter((n) => String(n.props.testID).startsWith('squirrel-footprint-')),
      ).toHaveLength(12);
      expect(nodes(root).filter((n) => n.type === 'svg')).toHaveLength(24);
      expect(nodes(root).filter((n) => n.type === SquirrelTrail)).toHaveLength(1);
      expect(root.props.importantForAccessibility).toBe('no-hide-descendants');
    },
  );
  it('allows bounded stage motion but completes and UNKNOWN remain immediate', () => {
    SquirrelProgress({ position: 0.6, reducedMotion: false });
    expect(animation.timing).toHaveBeenCalledOnce();
    vi.clearAllMocks();
    SquirrelProgress({ position: 1, reducedMotion: false });
    SquirrelProgress({ position: 0, reducedMotion: false });
    expect(animation.timing).not.toHaveBeenCalled();
    expect(animation.setValue.mock.calls).toEqual([[1], [0]]);
  });
  it.each([
    { position: 0.6, active: true, running: true },
    { position: 0.6, active: false, running: false },
    { position: 1, active: true, running: false },
  ])('runs in place only while loading: %j', ({ position, active, running }) => {
    const tree = SquirrelProgress({ position, active, reducedMotion: false });
    expect(nodes(tree).find((node) => node.type === SquirrelRunner).props).toMatchObject({
      size: 64,
      active: running,
      reducedMotion: false,
    });
    if (!running) expect(animation.timing).not.toHaveBeenCalled();
  });
});
