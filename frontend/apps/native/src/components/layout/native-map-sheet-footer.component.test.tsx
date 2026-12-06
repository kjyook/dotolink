import { beforeEach, afterEach, expect, it, vi } from 'vitest';
import { hooks } from '../../features/map/native-sheet-test-support';
const host = vi.hoisted(() => ({ slot: null as ((id: string, node: unknown) => void) | null }));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useContext: () => host.slot,
  useId: () => hooks.useRef('footer-owner').current,
  useLayoutEffect: hooks.useEffect.bind(hooks),
}));
vi.mock('react-native', () => ({ View: 'view' }));
import { NativeMapSheetFixedFooter } from './native-map-sheet-footer';
beforeEach(() => {
  hooks.reset();
  host.slot = null;
});
afterEach(() => hooks.reset());
it('keeps inline absolute positioning when no library layout host is present', () => {
  const children = <view>상세 길찾기 발자국</view>;
  const tree = hooks.render(() => NativeMapSheetFixedFooter({ children })) as any;
  expect(tree.props.style).toMatchObject({ position: 'absolute', bottom: 0, left: 0, right: 0 });
  expect(tree.props.children).toBe(children);
});
it('registers current actions with one owner, updates them atomically and releases them on unmount/Strict replay', () => {
  const slot = vi.fn();
  host.slot = slot;
  let children = <view>장소 액션</view>;
  const render = () => hooks.render(() => NativeMapSheetFixedFooter({ children }));
  expect(render()).toBeNull();
  expect(slot).toHaveBeenLastCalledWith('footer-owner', children, undefined);
  const calls = slot.mock.calls.length;
  render();
  expect(slot).toHaveBeenCalledTimes(calls);
  children = <view>변경된 방문 상태</view>;
  render();
  expect(slot.mock.calls.slice(-2)).toEqual([
    ['footer-owner', null],
    ['footer-owner', children, undefined],
  ]);
  hooks.replayEffects();
  expect(slot).toHaveBeenLastCalledWith('footer-owner', children, undefined);
  hooks.reset();
  expect(slot).toHaveBeenLastCalledWith('footer-owner', null);
});
