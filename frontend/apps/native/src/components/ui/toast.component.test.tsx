import { beforeEach, afterEach, expect, it, vi } from 'vitest';
import { hooks } from '../../features/map/native-sheet-test-support';
vi.mock('react', async load => ({ ...await load<typeof import('react')>(),
  useState: hooks.useState.bind(hooks), useRef: hooks.useRef.bind(hooks), useEffect: hooks.useEffect.bind(hooks),
}));
vi.mock('react-native', () => ({ View: 'view', Animated: { View: 'animated-view' }, StyleSheet: { create: (value: unknown) => value } }));
vi.mock('react-native-safe-area-context', () => ({ useSafeAreaInsets: () => ({ top: 59 }) }));
vi.mock('./toast-icon', () => ({ ToastIcon: 'icon' }));
vi.mock('../layout/app-overlay-layer', () => ({ AppOverlayPortal: 'portal' }));
vi.mock('./feedback-motion', () => ({ useFeedbackPresence: (visible: boolean, _enter: number, _exit: number, active: boolean) => ({ present: visible && active, progress: { interpolate: () => 0 } }) }));
import { NoticeToast, TransientToast, Toast } from './toast';
beforeEach(() => { hooks.reset(); vi.useFakeTimers(); });
afterEach(() => { hooks.reset(); vi.useRealTimers(); });
it('expires after two seconds and restarts an identical notice with a new revision', () => {
  const render = (revision: number) => hooks.render(() => TransientToast({ message: '저장했어요', revision })) as any;
  expect(render(1).props.visible).toBe(true);
  vi.advanceTimersByTime(1999); expect(render(1).props.visible).toBe(true);
  vi.advanceTimersByTime(1); expect(render(1).props.visible).toBe(false);
  expect(render(2).props.visible).toBe(true);
  hooks.reset(); expect(vi.getTimerCount()).toBe(0);
});
it('gives the same text its full lifetime after an explicit hide and re-show', () => {
  const render = (show: boolean) => hooks.render(() => TransientToast({ message: '저장했어요', show })) as any;
  render(true); vi.advanceTimersByTime(2000); expect(render(true).props.visible).toBe(false);
  render(false); expect(render(true).props.visible).toBe(true);
  vi.advanceTimersByTime(1999); expect(render(true).props.visible).toBe(true);
});
it('retains the outgoing message and error icon for the fade but removes an inactive owner immediately', () => {
  const render = (message: string | null, tone?: 'success'|'error') => hooks.render(() => NoticeToast({ message, tone, transient: false })) as any;
  expect(render(null)).toBeNull(); render('실패했어요', 'error');
  const closing = render(null); expect(closing.props).toMatchObject({ message: '실패했어요', tone: 'error', visible: false });
  expect(Toast({ message: '저장했어요', active: false })).toBeNull();
});
