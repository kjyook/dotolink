import { describe, expect, it, vi } from 'vitest';

import { createNativeProviderRenderer } from './provider-renderer';

function createBinding() {
  const onProviderReady = vi.fn();
  const onProviderFailure = vi.fn();

  return {
    binding: createNativeProviderRenderer({ onProviderReady, onProviderFailure }),
    onProviderFailure,
    onProviderReady,
  };
}

describe('Native provider renderer binding (R25 / R33 / AC5)', () => {
  it('reports a fully validated provider renderer ready exactly once', () => {
    const { binding, onProviderReady } = createBinding();

    binding.onProviderRendererReady();
    binding.onProviderRendererReady();

    expect(onProviderReady).toHaveBeenCalledTimes(1);
  });

  it('emits only STYLE_LOAD_FAILED from onDidFailLoadingMap', () => {
    const { binding, onProviderFailure, onProviderReady } = createBinding();

    binding.onDidFailLoadingMap();

    expect(onProviderFailure).toHaveBeenCalledExactlyOnceWith('STYLE_LOAD_FAILED');
    expect(onProviderReady).not.toHaveBeenCalled();
  });

  it('keeps one terminal outcome per attempt', () => {
    const { binding, onProviderFailure, onProviderReady } = createBinding();

    binding.onDidFailLoadingMap();
    binding.onProviderRendererReady();

    expect(onProviderFailure).toHaveBeenCalledTimes(1);
    expect(onProviderReady).not.toHaveBeenCalled();
  });

  it('ignores a late failure after ready, which Native cannot detect anyway (R17)', () => {
    const { binding, onProviderFailure, onProviderReady } = createBinding();

    binding.onProviderRendererReady();
    binding.onDidFailLoadingMap();

    expect(onProviderReady).toHaveBeenCalledTimes(1);
    expect(onProviderFailure).not.toHaveBeenCalled();
  });

  it('drops callbacks that arrive after disposal', () => {
    const { binding, onProviderFailure, onProviderReady } = createBinding();

    binding.dispose();
    binding.onProviderRendererReady();
    binding.onDidFailLoadingMap();

    expect(onProviderReady).not.toHaveBeenCalled();
    expect(onProviderFailure).not.toHaveBeenCalled();
  });
});
