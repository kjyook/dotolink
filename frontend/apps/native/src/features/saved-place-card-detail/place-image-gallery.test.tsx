vi.mock('../../components/ui/content-image', async () => {
  const {createElement} = await import('react');
  return {ContentImage: (props: any) => createElement('image', {
    ...props, source: props.uri ? {uri: props.uri} : undefined,
    accessibilityLabel: props.uri ? props.label : '대표 이미지 없음',
  })};
});
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
vi.mock('react', async (original) => {
  const actual = await original<typeof import('react')>();
  const { hooks } = await import('../auth/place-images-lifecycle-test-support');
  return { ...actual, useState: hooks.useState.bind(hooks), useRef: hooks.useRef.bind(hooks), useEffect: hooks.useEffect.bind(hooks) };
});
const announced = vi.hoisted(() => vi.fn());
vi.mock('react-native', () => ({
  AccessibilityInfo: { announceForAccessibility: announced, isReduceMotionEnabled: () => Promise.resolve(false), addEventListener: () => ({ remove() {} }) },
  ScrollView: 'scroll-view',
  Image: 'image',
  Pressable: 'pressable',
  Text: 'text',
  View: 'view',
  StyleSheet: { create: (value: unknown) => value, absoluteFill: { position: 'absolute' } },
}));
import { PlaceImageGallery } from './place-image-gallery';
import {
  hooks,
  elements,
  renderedText,
  type TestElement,
} from '../auth/place-images-lifecycle-test-support';
import { imageTestPhotos } from '../auth/place-images-test-fixtures';
const expand = (node: unknown): unknown => {
  if (Array.isArray(node)) return node.map(expand);
  if (!node || typeof node !== 'object' || !('props' in node)) return node;
  const element = node as TestElement;
  if (typeof element.type === 'function') return expand(element.type(element.props));
  return { ...element, props: { ...element.props, children: expand(element.props.children) } };
};
const photo = (tree: unknown) =>
  elements(tree, (node) => node.props.accessible && node.props.accessibilityLabel?.includes('번째'))[0];
const pager = (tree: unknown) => elements(tree, node => node.type === 'scroll-view')[0]!;
const move = (tree: unknown, direction: 'increment' | 'decrement') =>
  pager(tree).props.onAccessibilityAction({nativeEvent: {actionName: direction}});
const indicators = (tree: unknown) => elements(tree, node => /^place-image-indicator-\d$/.test(node.props.testID ?? ''));
const activeIndicator = (tree: unknown) => indicators(tree).findIndex(node =>
  Object.assign({}, ...node.props.style.filter(Boolean)).width === 24);

beforeEach(() => hooks.reset());
afterEach(() => hooks.reset());
describe('native saved place gallery', () => {
  it.each([0, 1, 2, 3])(
    'shows %s images in one stable frame with only needed navigation',
    (count) => {
      const render = () =>
        hooks.render(() => expand(PlaceImageGallery({ images: imageTestPhotos(count) })));
      const tree = render();
      expect(Boolean(photo(tree))).toBe(count > 0);
      expect(elements(tree, node => node.type === 'pressable')).toHaveLength(0);
      expect(indicators(tree)).toHaveLength(count > 1 ? count : 0);
      if (count > 0)
        expect(photo(tree)!.props.source).toEqual({ uri: imageTestPhotos(count)[0]!.url });
      if (count === 0)
        expect(
          elements(tree, (node) => node.props.accessibilityLabel === '대표 이미지 없음'),
        ).toHaveLength(1);
      if (count > 1) {
        expect(activeIndicator(tree)).toBe(0);
        expect(pager(tree).props.accessibilityValue).toEqual({min: 1, max: count, now: 1});
        expect(elements(tree, node => node.props.testID === 'place-image-indicators')[0]!.props).toMatchObject({accessibilityElementsHidden: true, importantForAccessibility: 'no-hide-descendants', pointerEvents: 'none'});
      }
      expect(renderedText(tree)).toBe('');
    },
  );
  it('removes a corrupt image, keeps valid order and retries decoding only after a new revision', () => {
    let revision = '1';
    const render = () => hooks.render(() => expand(PlaceImageGallery({images: imageTestPhotos(3), revision})));
    let tree = render();
    move(tree, 'decrement'); tree = render(); expect(activeIndicator(tree)).toBe(0);
    move(tree, 'increment');
    tree = render();
    expect(photo(tree)!.props.accessibilityLabel).toContain('2번째');
    photo(tree)!.props.onError(); tree = render();
    expect(photo(tree)!.props.source.uri).toBe(imageTestPhotos(3)[0]!.url);
    expect(indicators(tree)).toHaveLength(2); expect(activeIndicator(tree)).toBe(0);
    move(tree, 'increment'); tree = render();
    expect(photo(tree)!.props.source.uri).toBe(imageTestPhotos(3)[2]!.url);
    move(tree, 'increment'); tree = render(); expect(activeIndicator(tree)).toBe(1);
    revision = '2'; tree = render();
    // The current asset remains selected when the renewed set includes it.
    expect(photo(tree)!.props.source.uri).toBe(imageTestPhotos(3)[2]!.url);
    expect(indicators(tree)).toHaveLength(3); expect(activeIndicator(tree)).toBe(2);
    move(tree, 'decrement'); tree = render();
    expect(photo(tree)!.props.source.uri).toBe(imageTestPhotos(3)[1]!.url);
  });
});

describe('carousel event handlers without device interaction',()=>{
 const pager=(tree:unknown)=>elements(tree,n=>n.type==='scroll-view')[0]!;
 const layout=(tree:unknown,width:number)=>elements(tree,n=>typeof n.props.onLayout==='function')[0]!.props.onLayout({nativeEvent:{layout:{width}}});
 it('pages both directions, clamps boundaries, and snaps the same image after a width change',()=>{
   const select=vi.fn();const render=()=>hooks.render(()=>expand(PlaceImageGallery({images:imageTestPhotos(3),onSelectionChange:select})));
   let tree=render();const scrollTo=vi.fn();pager(tree).props.ref.current.scrollTo=scrollTo;
   layout(tree,320);tree=render();
   expect(pager(tree).props).toMatchObject({horizontal:true,pagingEnabled:true,directionalLockEnabled:true,nestedScrollEnabled:true,bounces:false});
   pager(tree).props.onMomentumScrollEnd({nativeEvent:{contentOffset:{x:640}}});tree=render();
   expect(pager(tree).props.accessibilityValue.now).toBe(3); expect(activeIndicator(tree)).toBe(2);
   expect(select).toHaveBeenLastCalledWith(imageTestPhotos(3)[2]!.id);
   layout(tree,480);tree=render();expect(scrollTo).toHaveBeenLastCalledWith({x:960,animated:false});
   pager(tree).props.onMomentumScrollEnd({nativeEvent:{contentOffset:{x:480}}});tree=render();
   expect(pager(tree).props.accessibilityValue.now).toBe(2);
   pager(tree).props.onMomentumScrollEnd({nativeEvent:{contentOffset:{x:-480}}});tree=render();
   expect(pager(tree).props.accessibilityValue.now).toBe(1);
 });
 it('keeps selected identity after reorder and resets to the first surviving image on removal',()=>{
   let images=imageTestPhotos(3);const render=()=>hooks.render(()=>expand(PlaceImageGallery({images})));
   let tree=render();move(tree, 'increment');tree=render();
   const selected=images[1]!;images=[images[2]!,images[0]!,selected];tree=render();
   expect(photo(tree)!.props.source.uri).toBe(selected.url);expect(pager(tree).props.accessibilityValue.now).toBe(3);
   images=images.slice(0,2);tree=render();expect(photo(tree)!.props.source.uri).toBe(images[0]!.url);
   expect(pager(tree).props.accessibilityValue.now).toBe(1);
 });
 it('uses accessible next/previous actions and skips animation for reduced motion',async()=>{
   const rn=await import('react-native');const reduced=vi.spyOn(rn.AccessibilityInfo,'isReduceMotionEnabled').mockResolvedValue(true);
   const render=()=>hooks.render(()=>expand(PlaceImageGallery({images:imageTestPhotos(3)})));
   let tree=render();await Promise.resolve();tree=render();const scrollTo=vi.fn();pager(tree).props.ref.current.scrollTo=scrollTo;
   layout(tree,300);tree=render();scrollTo.mockClear();
   pager(tree).props.onAccessibilityAction({nativeEvent:{actionName:'increment'}});
   expect(scrollTo).toHaveBeenLastCalledWith({x:300,animated:false});tree=render();
   expect(announced).toHaveBeenLastCalledWith('장소 사진 2, 총 3장');
   pager(tree).props.onAccessibilityAction({nativeEvent:{actionName:'decrement'}});tree=render();
   expect(pager(tree).props.accessibilityValue.now).toBe(1);reduced.mockRestore();
 });
});

it('hides pagination when decoding leaves one valid image, then keeps the fallback frame after all failures', () => {
  const render = () => hooks.render(() => expand(PlaceImageGallery({images: imageTestPhotos(3)})));
  let tree = render();
  for (let count = 3; count > 0; count--) {
    expect(pager(tree).props.accessibilityValue.max).toBe(count);
    expect(indicators(tree)).toHaveLength(count > 1 ? count : 0);
    photo(tree)!.props.onError(); tree = render();
  }
  expect(indicators(tree)).toHaveLength(0);
  expect(elements(tree, node => node.props.accessibilityLabel === '대표 이미지 없음')).toHaveLength(1);
});

it('retains decoded slides on reverse swipes and uses the post only when no photo survives', () => {
  let images=imageTestPhotos(3), revision='1';
  const render=()=>hooks.render(()=>expand(PlaceImageGallery({images,revision,fallbackUri:'https://post.example.test/thumb.jpg'})));
  const slides=(tree:unknown)=>elements(tree,node=>node.type==='image' && node.props.active !== false);
  let tree=render();
  expect(slides(tree)).toHaveLength(3);
  expect(slides(tree).every(node=>node.props.fallbackUri==null)).toBe(true);
  photo(tree)!.props.onLoad();tree=render();move(tree,'increment');tree=render();
  photo(tree)!.props.onLoad();tree=render();move(tree,'increment');tree=render();
  photo(tree)!.props.onLoad();tree=render();
  expect(slides(tree).map(node=>node.props.source?.uri)).toEqual(images.map(image=>image.url));
  move(tree,'decrement');tree=render();move(tree,'decrement');tree=render();
  expect(photo(tree)!.props.source.uri).toBe(images[0]!.url);
  expect(slides(tree).every(node=>node.props.fallbackUri==null)).toBe(true);
  for(let n=0;n<3;n++){photo(tree)!.props.onError();tree=render();}
  expect(slides(tree)[0]!.props.fallbackUri).toBe('https://post.example.test/thumb.jpg');
  revision='2';tree=render();expect(slides(tree)).toHaveLength(3);
  expect(slides(tree).every(node=>node.props.fallbackUri==null)).toBe(true);
});

it('retains loaded identities across publication and clears them on removal or deactivation', () => {
  const all = imageTestPhotos(3), first = all[0]!;
  let images = all, revision = '1', active = true;
  const onDecodeFailure = vi.fn();
  const render = () => hooks.render(() => expand(PlaceImageGallery({images, revision, active, onDecodeFailure})));
  const decoded = () => hooks.slots.flatMap(slot => slot.value instanceof Set ? [...slot.value] : []);
  const tree = render();
  const firstPhoto = photo(tree)!;
  firstPhoto.props.onLoad();
  render();
  expect(decoded()).toEqual([first.id]);
  revision = '2';
  expect(photo(render())!.props.revision).toBe(firstPhoto.props.revision);
  expect(decoded()).toEqual([first.id]);
  firstPhoto.props.onError();
  expect(onDecodeFailure).not.toHaveBeenCalled();

  const removedLoad = photo(render())!.props.onLoad;
  images = all.slice(1);
  render();
  removedLoad();
  expect(decoded()).toEqual([]);
  const activePhoto = photo(render())!;
  activePhoto.props.onLoad();
  render();
  expect(decoded()).toEqual([all[1]!.id]);
  active = false;
  render();
  activePhoto.props.onLoad();
  render();
  expect(decoded()).toEqual([]);
});

it('changes the load key after a decode failure even when failure and new publication share a render', () => {
  let revision = '1';
  const image = imageTestPhotos(1)[0]!;
  const onDecodeFailure = vi.fn();
  const render = () => hooks.render(() => expand(PlaceImageGallery({images: [image], revision, onDecodeFailure})));
  const first = photo(render())!;
  first.props.onError();
  revision = '2';
  const retry = photo(render())!;
  expect(retry.props.source.uri).toBe(image.url);
  expect(retry.props.revision).not.toBe(first.props.revision);
  expect(onDecodeFailure).toHaveBeenCalledExactlyOnceWith(image.id);
  retry.props.onLoad();
  render();
  revision = '3';
  expect(photo(render())!.props.revision).toBe(retry.props.revision);
  retry.props.onError();
  expect(onDecodeFailure).toHaveBeenCalledTimes(1);
});
