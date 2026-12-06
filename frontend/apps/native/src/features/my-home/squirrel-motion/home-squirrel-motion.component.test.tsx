import { beforeEach, describe, expect, it, vi } from 'vitest';
const harness = vi.hoisted(() => ({
  state: null as string | null,
  foreground: undefined as boolean | undefined,
  listener: undefined as ((state: string) => void) | undefined,
  cleanup: undefined as (() => void) | undefined,
  get: vi.fn(),
  remove: vi.fn(),
  registered: false,
}));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useState: (initial: boolean) => {
    if (harness.foreground === undefined) harness.foreground = initial;
    return [
      harness.foreground,
      (value: boolean) => {
        harness.foreground = value;
      },
    ];
  },
  useEffect: (effect: () => () => void) => {
    if (!harness.registered) {
      harness.registered = true;
      harness.cleanup = effect();
    }
  },
}));
vi.mock('react-native', () => ({
  AppState: {
    get currentState() {
      return harness.state;
    },
    addEventListener: (_: string, listener: (state: string) => void) => {
      harness.listener = listener;
      return { remove: harness.remove };
    },
  },
  TurboModuleRegistry: { get: harness.get },
}));
const props = {
  source: { key: 'exact-avatar-hash@2', module: 1 },
  outfitId: null,
  interactionEpoch: 0,
  enabled: true,
  fallback: 'exact-original',
};
beforeEach(() => {
  vi.resetModules();
  harness.state = null;
  harness.foreground = undefined;
  harness.listener = undefined;
  harness.registered = false;
  harness.get.mockReset();
  harness.remove.mockReset();
});
describe('the optional renderer capability and foreground boundary', () => {
  it('does not evaluate the optional module for null, background, inactive or unprepared scenes', async () => {
    const { HomeSquirrelMotion } = await import('./home-squirrel-motion');
    expect(HomeSquirrelMotion(props)).toBe('exact-original');
    harness.listener!('background');
    expect(HomeSquirrelMotion(props)).toBe('exact-original');
    harness.listener!('inactive');
    expect(HomeSquirrelMotion(props)).toBe('exact-original');
    harness.listener!('active');
    expect(HomeSquirrelMotion({ ...props, enabled: false })).toBe('exact-original');
    expect(harness.get).not.toHaveBeenCalled();
    harness.cleanup!();
    expect(harness.remove).toHaveBeenCalledOnce();
  });
  it('returns the exact static avatar for an older Native binary without Skia', async () => {
    harness.state = 'active';
    harness.get.mockReturnValue(null);
    const { HomeSquirrelMotion } = await import('./home-squirrel-motion');
    expect(HomeSquirrelMotion(props)).toBe('exact-original');
    expect(harness.get).toHaveBeenCalledExactlyOnceWith('RNSkiaModule');
    expect(HomeSquirrelMotion(props)).toBe('exact-original');
    expect(harness.get).toHaveBeenCalledOnce();
    harness.cleanup!();
  });
  it.each([false, 'throw'])(
    'contains a failed Native installer before the Metro factory: %s',
    async (result) => {
      harness.state = 'active';
      const install = vi.fn(() => {
        if (result === 'throw') throw new Error('JSI unavailable');
        return false;
      });
      harness.get.mockReturnValue({ install });
      const { HomeSquirrelMotion } = await import('./home-squirrel-motion');
      expect(HomeSquirrelMotion(props)).toBe('exact-original');
      expect(install).toHaveBeenCalledOnce();
      harness.cleanup!();
    },
  );
});
