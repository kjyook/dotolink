import { afterEach, expect, it, vi } from 'vitest';
import { hooks } from './native-sheet-test-support';
const native = vi.hoisted(() => ({ platform: 'ios' }));
vi.mock('react', async original => ({ ...(await original<typeof import('react')>()),
  useRef: (value: unknown) => hooks.useRef(value), useEffect: (effect: any, deps: any) => hooks.useEffect(effect, deps) }));
vi.mock('react-native', () => ({ Platform: { get OS() { return native.platform; } } }));
import { useMapModalPresentation } from './use-map-modal-presentation';
afterEach(() => { hooks.reset(); native.platform = 'ios'; });
it('retains iOS occupancy through actual dismiss and coalesces duplicate show events', () => {
  const changed = vi.fn();
  const render = (visible: boolean) => hooks.render(() => useMapModalPresentation(visible, changed)) as ReturnType<typeof useMapModalPresentation>;
  const shown = render(true); shown.onShow(); expect(changed.mock.calls).toEqual([[true]]);
  const closing = render(false); expect(changed.mock.calls).toEqual([[true]]);
  closing.onDismiss(); expect(changed.mock.calls).toEqual([[true],[false]]);
  closing.onDismiss(); expect(changed.mock.calls).toHaveLength(2);
});
it('releases non-iOS occupancy on committed removal without an onDismiss event', () => {
  native.platform = 'android'; const changed = vi.fn();
  hooks.render(() => useMapModalPresentation(true, changed));
  hooks.render(() => useMapModalPresentation(false, changed));
  expect(changed.mock.calls).toEqual([[true],[false]]);
});
it('ignores stale dismiss while a new presentation is visible and callbacks after unmount', () => {
  const changed = vi.fn();
  const previous = hooks.render(() => useMapModalPresentation(true, changed)) as ReturnType<typeof useMapModalPresentation>;
  hooks.render(() => useMapModalPresentation(false, changed));
  hooks.render(() => useMapModalPresentation(true, changed));
  previous.onDismiss(); expect(changed).toHaveBeenLastCalledWith(true);
  hooks.reset(); const calls = changed.mock.calls.length;
  previous.onShow(); previous.onDismiss(); expect(changed).toHaveBeenCalledTimes(calls);
});
it('can attach a new read-only observer while already open', () => {
  const first = vi.fn(), second = vi.fn();
  hooks.render(() => useMapModalPresentation(true, first));
  hooks.render(() => useMapModalPresentation(true, second));
  expect(first).toHaveBeenCalledWith(true); expect(second).toHaveBeenCalledWith(true);
});
