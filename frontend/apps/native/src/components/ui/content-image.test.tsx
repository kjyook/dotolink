import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
vi.mock('react', async original => {
  const actual = await original<typeof import('react')>();
  const { hooks } = await import('../../features/auth/place-images-lifecycle-test-support');
  return { ...actual, useState: hooks.useState.bind(hooks), useRef: hooks.useRef.bind(hooks), useEffect: hooks.useEffect.bind(hooks) };
});
vi.mock('react-native', () => ({ Image: 'image', View: 'view', StyleSheet: {create: (value: unknown) => value, absoluteFill: {position: 'absolute'}} }));
vi.mock('./loading-skeleton', () => ({ SkeletonBlock: 'skeleton', useSkeletonMotion: () => 0 }));
import { ContentImage } from './content-image';
import { hooks, elements, type TestElement } from '../../features/auth/place-images-lifecycle-test-support';
const preview = 'https://scontent.cdninstagram.com/source.jpg';
const place = 'https://images.pinpop.test/place.jpg';
const image = (tree: unknown, uri: string) => elements(tree, node => node.type === 'image' && node.props.source.uri === uri)[0]!;
const frame = (tree: unknown) => tree as TestElement;
beforeEach(() => hooks.reset());
afterEach(() => hooks.reset());
describe('source thumbnail until usable place photo', () => {
  it.each(['pending', 'failed'] as const)('retains the loaded source while the place photo is %s', state => {
    let uri: string | null = null;
    const render = () => hooks.render(() => ContentImage({uri, fallbackUri: preview}));
    let tree = render();
    expect(frame(tree).props.accessibilityState.busy).toBe(true);
    image(tree, preview).props.onLoad(); tree = render();
    expect(frame(tree).props.accessibilityLabel).toBe('게시글 썸네일');
    uri = place; tree = render();
    if (state === 'failed') { image(tree, place).props.onError(); tree = render(); }
    expect(frame(tree).props.accessibilityLabel).toBe('게시글 썸네일');
    expect(image(tree, preview).props.style.at(-1).opacity).toBe(1);
    if (state === 'pending') {
      image(tree, place).props.onLoad(); tree = render();
      expect(frame(tree).props.accessibilityLabel).toBe('장소 사진');
      expect(elements(tree, node => node.type === 'image' && node.props.source.uri === preview)).toHaveLength(0);
    }
  });
  it('rejects late callbacks from another source/active lease and falls back to no-image after both failures', () => {
    let fallbackUri = preview, active = true;
    const render = () => hooks.render(() => ContentImage({uri: place, fallbackUri, active}));
    const old = render(); fallbackUri = preview + '?new'; let tree = render();
    image(old, preview).props.onLoad(); tree = render();
    expect(frame(tree).props.accessibilityState.busy).toBe(true);
    const pending = tree; active = false; tree = render(); image(pending, place).props.onLoad();
    expect(frame(render()).props.accessibilityLabel).toBe('대표 이미지 없음');
    active = true; tree = render(); image(tree, fallbackUri).props.onError(); image(tree, place).props.onError(); tree = render();
    expect(frame(tree).props.accessibilityLabel).toBe('대표 이미지 없음');
    expect(elements(tree, node => node.props.testID === 'content-image-unavailable')).toHaveLength(1);
  });
});

describe('Archive refresh presentation', () => {
  it('keeps an already loaded primary mounted during refresh, but never caches a withdrawn URI', () => {
    let pending = false, uri: string | null = place;
    const render = () => hooks.render(() => ContentImage({uri, pending, retainDuringRefresh: true, fallbackMode: 'on-error'}));
    expect(frame(render()).props.accessibilityState.busy).toBe(true);
    image(render(), place).props.onLoad();
    pending = true;
    expect(frame(render()).props.accessibilityLabel).toBe('장소 사진');
    expect(image(render(), place).props.style.at(-1).opacity).toBe(1);
    expect(elements(render(), node => node.props.testID === 'content-image-loading')).toHaveLength(0);
    uri = null;
    expect(elements(render(), node => node.type === 'image')).toHaveLength(0);
  });
  it('uses skeletons only before a source has loaded and retains it during metadata refresh', () => {
    let pending = true, fallbackUri: string | null = preview;
    const render = () => hooks.render(() => ContentImage({uri: null, fallbackUri, pending,
      retainDuringRefresh: true, fallbackMode: 'on-error', fallbackAllowed: !pending}));
    expect(frame(render()).props.accessibilityState.busy).toBe(true);
    expect(elements(render(), node => node.type === 'image')).toHaveLength(0);
    pending = false;
    image(render(), preview).props.onLoad();
    pending = true;
    expect(frame(render()).props.accessibilityLabel).toBe('게시글 썸네일');
    fallbackUri = preview + '?new';
    expect(frame(render()).props.accessibilityState.busy).toBe(true);
    expect(elements(render(), node => node.type === 'image')).toHaveLength(0);
  });
});
