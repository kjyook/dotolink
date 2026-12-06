import { beforeEach, describe, expect, it, vi } from 'vitest';

const get = vi.hoisted(() => vi.fn());
vi.mock('react-native', () => ({ TurboModuleRegistry: { get } }));

beforeEach(() => {
  vi.resetModules();
  get.mockReset();
  delete (globalThis as { SkiaApi?: unknown }).SkiaApi;
});

describe('loadVillageCanvas', () => {
  it('returns the static fallback for a binary without Skia and checks only once', async () => {
    get.mockReturnValue(null);
    const { loadVillageCanvas } = await import('./canvas-loader');
    expect(loadVillageCanvas()).toBeNull();
    expect(loadVillageCanvas()).toBeNull();
    expect(get).toHaveBeenCalledExactlyOnceWith('RNSkiaModule');
  });

  it.each([false, 'throw'] as const)('contains a failed installer (%s) before evaluating Skia', async (result) => {
    const install = vi.fn(() => {
      if (result === 'throw') throw new Error('JSI unavailable');
      return false;
    });
    get.mockReturnValue({ install });
    const { loadVillageCanvas } = await import('./canvas-loader');
    expect(loadVillageCanvas()).toBeNull();
    expect(install).toHaveBeenCalledOnce();
  });
});
