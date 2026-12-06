import { afterAll, afterEach, beforeEach, expect, it, vi } from 'vitest';
import { hooks, elements } from '../map/native-sheet-test-support';

vi.mock('react', async (original) => {
  const real = await original<typeof import('react')>();
  const { hooks } = await import('../map/native-sheet-test-support');
  return {
    ...real,
    useState: hooks.useState.bind(hooks),
    useRef: hooks.useRef.bind(hooks),
    useEffect: hooks.useEffect.bind(hooks),
  };
});
vi.mock('react-native', () => ({
  View: 'View',
  StyleSheet: { create: (s: unknown) => s },
  useWindowDimensions: () => ({ width: 390, fontScale: 1 }),
}));
vi.mock('expo-image', () => ({ Image: 'Image' }));
vi.mock('../../components/ui', () => ({ Text: 'Text' }));
import { MyRoomToast, myRoomToastMessage } from './home-toast';
const { createRequire } = require('node:module');
const assetRequire = createRequire(import.meta.url);
const previousSvg = assetRequire.extensions['.svg'];
assetRequire.extensions['.svg'] = (module: { exports: unknown }, path: string) => {
  module.exports = path;
};
afterAll(() => {
  if (previousSvg) assetRequire.extensions['.svg'] = previousSvg;
  else delete assetRequire.extensions['.svg'];
});
beforeEach(() => {
  hooks.reset();
  vi.useFakeTimers();
});
afterEach(() => {
  hooks.reset();
  vi.useRealTimers();
});
function setup() {
  const props = {
    message: '오늘의 접속 보상 (5도토리)' as string | null,
    revision: 1,
    active: true,
  };
  const render = () => hooks.render(() => MyRoomToast(props));
  const visible = () =>
    elements(render(), (n) => n.props.testID === 'my-room-sign-toast').length === 1;
  return { props, render, visible };
}
it('hides the entire sign after three seconds without waiting for an interaction', () => {
  const { visible } = setup();
  expect(visible()).toBe(true);
  vi.advanceTimersByTime(2_999);
  expect(visible()).toBe(true);
  vi.advanceTimersByTime(1);
  expect(visible()).toBe(false);
});
it('does not extend the timer on ordinary rerenders and restarts it for a new identical reward', () => {
  const { visible, props } = setup();
  expect(visible()).toBe(true);
  vi.advanceTimersByTime(2_000);
  expect(visible()).toBe(true);
  props.revision++;
  expect(visible()).toBe(true);
  vi.advanceTimersByTime(2_999);
  expect(visible()).toBe(true);
  vi.advanceTimersByTime(1);
  expect(visible()).toBe(false);
  props.revision++;
  expect(visible()).toBe(true);
});
it('never replays an old or background completion when returning to the room', () => {
  const { visible, props } = setup();
  expect(visible()).toBe(true);
  props.active = false;
  expect(visible()).toBe(false);
  props.revision++;
  props.message = '퀘스트 보상 (20도토리)';
  expect(visible()).toBe(false);
  props.active = true;
  expect(visible()).toBe(false);
  props.revision++;
  expect(visible()).toBe(true);
});
it('cleans up on unmount and still expires after Strict Mode effect replay', () => {
  const { visible } = setup();
  expect(visible()).toBe(true);
  hooks.replayEffects();
  vi.advanceTimersByTime(3_000);
  expect(visible()).toBe(false);
  hooks.reset();
  expect(vi.getTimerCount()).toBe(0);
});
it.each([
  ['오늘의 접속 보상 5도토리를 받았어요.', '오늘의 접속 보상 (5도토리)'],
  ['30도토리를 받았어요.', '퀘스트 보상 (30도토리)'],
  ['새로운 모습으로 저장했어요.', '새로운 모습으로 저장했어요'],
  ['이미 받은 보상이에요. 추가 지급은 없어요.', '이미 받은 보상이에요'],
  ['결과가 확인되지 않았어요. 같은 요청으로 다시 확인해 주세요.', null],
  ['활동 보상을 정리하고 있어요. 최신 상태를 확인한 뒤 같은 요청으로 다시 시도해 주세요.', null],
  ['도토리 보관 한도에 도달했어요. 상점에서 아이템을 구매해 주세요.', null],
  [null, null],
])('uses transient copy only for confirmed completion: %s', (message, expected) => {
  expect(myRoomToastMessage(message)).toBe(expected);
});
