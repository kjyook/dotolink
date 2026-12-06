import {createElement} from 'react';
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';
import {mountReact, type HostNode} from '../../features/app-launch/react-mount.test-support';
vi.mock('react-native', async () => {
 const {createElement, useImperativeHandle} = await import('react');
 const ScrollView = ({ref, ...props}: any) => {useImperativeHandle(ref, () => ({scrollTo(){}})); return createElement('ScrollView', props);};
 return ({
  Image: 'Image', View: 'View', Text: 'Text', ScrollView,
  StyleSheet: {create: (value: unknown) => value, absoluteFill: {position: 'absolute'}},
  AccessibilityInfo: {isReduceMotionEnabled: async () => true, addEventListener: () => ({remove(){}}), announceForAccessibility: vi.fn()},
});});
vi.mock('./loading-skeleton', () => ({SkeletonBlock: 'Skeleton', useSkeletonMotion: () => null}));
const localRequire = require('node:module').createRequire(import.meta.url);
localRequire.cache[localRequire.resolve('react-native-svg')] = {exports: {default: 'Svg', Path: 'Path', Circle: 'Circle', Defs: 'Defs', LinearGradient: 'LinearGradient', Rect: 'Rect', Stop: 'Stop'}};
import {ContentImage} from './content-image';
import {PlaceImageGallery} from '../../features/saved-place-card-detail/place-image-gallery';
import {imageTestPhotos} from '../../features/auth/place-images-test-fixtures';

let host: ReturnType<typeof mountReact>;
beforeEach(() => {host = mountReact();});
afterEach(() => host.unmount());
const image = (uri: string) => host.all().find(n => n.type === 'Image' && (n.props.source as {uri: string}).uri === uri)!;
const event = (node: HostNode, name: 'onLoad' | 'onError') => host.flush(() => (node.props[name] as () => void)());
const visible = (uri: string) => (image(uri)?.props.style as Array<{opacity?: number}>)?.some(style => style?.opacity === 1) ?? false;
const named = (label: string) => host.all().some(n => n.type === 'View' && n.props.accessibilityLabel === label);
const loading = () => host.all().some(n => n.props.testID === 'content-image-loading');
const empty = () => host.all().some(n => n.props.testID === 'content-image-unavailable');
describe('production image lifecycle with real React reconciliation', () => {
  it('keeps the archive image skeleton through metadata, bytes and decode without mounting a post thumbnail', () => {
    const render = (uri: string | null, pending: boolean) => host.render(createElement(ContentImage, {
      uri, pending, fallbackUri: 'source', fallbackMode: 'on-error',
    }));
    render(null, true);
    expect(loading()).toBe(true); expect(image('source')).toBeUndefined(); expect(empty()).toBe(false);
    render('place', false);
    expect(loading()).toBe(true); expect(image('source')).toBeUndefined();
    event(image('place'), 'onLoad');
    expect(visible('place')).toBe(true); expect(image('source')).toBeUndefined(); expect(loading()).toBe(false);
  });
  it('allows an archive thumbnail after confirmed absence or a photo decode failure', () => {
    host.render(createElement(ContentImage, {uri: null, pending: false, fallbackUri: 'source', fallbackMode: 'on-error'}));
    event(image('source'), 'onLoad'); expect(visible('source')).toBe(true);
    host.render(createElement(ContentImage, {uri: 'place', fallbackUri: 'source', fallbackMode: 'on-error'}));
    expect(image('source')).toBeUndefined(); expect(loading()).toBe(true);
    event(image('place'), 'onError'); expect(visible('source')).toBe(true);
  });
  it('keeps a loaded source while the published place photo loads, then swaps after decode', () => {
    const render = (uri: string | null) => host.render(createElement(ContentImage, {uri, fallbackUri: 'source'}));
    render(null); expect(loading()).toBe(true); expect(empty()).toBe(false);
    event(image('source'), 'onLoad'); expect(visible('source')).toBe(true); expect(named('게시글 썸네일')).toBe(true);
    render('place'); expect(visible('source')).toBe(true); expect(visible('place')).toBe(false); expect(loading()).toBe(false);
    event(image('place'), 'onLoad'); expect(visible('place')).toBe(true); expect(image('source')).toBeUndefined(); expect(named('장소 사진')).toBe(true);
    expect(image('place').props.source).toEqual({uri: 'place'});
  });
  it('retains source on photo failure and uses a slashed icon only when all sources fail or are absent', () => {
    const failed = vi.fn();
    host.render(createElement(ContentImage, {uri: 'place', fallbackUri: 'source', onError: failed}));
    event(image('source'), 'onLoad'); event(image('place'), 'onError');
    expect(visible('source')).toBe(true); expect(failed).toHaveBeenCalledOnce(); expect(empty()).toBe(false);
    event(image('source'), 'onError'); expect(empty()).toBe(true); expect(loading()).toBe(false);
    expect(host.all().some(n => n.type === 'Path' && String(n.props.d).includes('M3 3l18 18'))).toBe(true);
    host.render(createElement(ContentImage, {uri: null})); expect(named('대표 이미지 없음')).toBe(true);
  });
  it('fences stale events, retries a changed URI/revision, and stops work while inactive', () => {
    const failed = vi.fn();
    const render = (uri: string, active = true, revision = '1') => host.render(createElement(ContentImage, {uri, active, revision, onError: failed}));
    render('a'); const old = {...image('a'), props: {...image('a').props}};
    render('b'); event(old, 'onLoad'); event(old, 'onError'); expect(loading()).toBe(true); expect(failed).not.toHaveBeenCalled();
    event(image('b'), 'onError'); expect(empty()).toBe(true);
    render('b', true, '2'); expect(loading()).toBe(true);
    const pending = {...image('b'), props: {...image('b').props}};
    render('b', false, '2'); event(pending, 'onError'); expect(loading()).toBe(false); expect(image('b')).toBeUndefined(); expect(failed).toHaveBeenCalledTimes(1);
    render('b', true, '2'); event(image('b'), 'onLoad'); expect(visible('b')).toBe(true);
    host.unmount(); event(pending, 'onError'); expect(failed).toHaveBeenCalledTimes(1);
  });
  it('shows the source only before photo metadata arrives or after every photo fails', () => {
    const photos = imageTestPhotos(2); const failure = vi.fn();
    const render = (ready: boolean) => host.render(createElement(PlaceImageGallery, {images: ready ? photos : [], fallbackUri: 'source', revision: '1', onDecodeFailure: failure}));
    render(false); event(image('source'), 'onLoad'); expect(visible('source')).toBe(true);
    expect(host.all().find(n => n.type === 'ScrollView')!.props.accessibilityValue).toBeUndefined();
    render(true); expect(visible('source')).toBe(false);
    event(image(photos[0]!.url), 'onError');
    event(image(photos[1]!.url), 'onError');
    expect(failure.mock.calls.map(c => c[0])).toEqual(photos.map(p => p.id));
    expect(visible('source')).toBe(true); expect(named('게시글 썸네일')).toBe(true);
    expect(host.all().find(n => n.type === 'ScrollView')!.props.accessibilityValue).toBeUndefined();
    expect(host.all().some(n => n.props.testID === 'place-image-indicators')).toBe(false);
  });
  it('keeps three decoded place photos mounted through forward and reverse swipes without the post thumbnail', () => {
    const photos = imageTestPhotos(3);
    host.render(createElement(PlaceImageGallery, {images: photos, fallbackUri: 'source', revision: '1'}));
    const layout = host.all().find(n => n.type === 'View' && (n.props.style as any[])?.some?.(s => s?.aspectRatio))!;
    host.flush(() => (layout.props.onLayout as any)({nativeEvent: {layout: {width: 300}}}));
    event(image(photos[1]!.url), 'onLoad');
    expect(image('source')).toBeUndefined();
    event(image(photos[0]!.url), 'onLoad');
    const first = image(photos[0]!.url);
    const swipe = (x: number) => host.flush(() => (host.all().find(n => n.type === 'ScrollView')!.props.onMomentumScrollEnd as any)({nativeEvent: {contentOffset: {x}}}));
    swipe(300); event(image(photos[2]!.url), 'onLoad');
    const third = image(photos[2]!.url);
    swipe(600); swipe(300); swipe(0);
    expect(image(photos[0]!.url)).toBe(first);
    expect(image(photos[2]!.url)).toBe(third);
    for (const photo of photos) expect(visible(photo.url)).toBe(true);
    expect(image('source')).toBeUndefined();
    expect(host.all().filter(n => n.props.testID?.toString().match(/^place-image-indicator-\d$/))).toHaveLength(3);
  });
});

it('renders a retry placeholder for unknown metadata instead of no-photo or source fallback', () => {
 host.render(createElement(ContentImage,{uri:null,fallbackUri:'https://source.example.test/post.jpg',pending:false,fallbackAllowed:false}));
 expect(host.all().some(n=>n.props.testID==='content-image-retry')).toBe(true);
 expect(host.all().some(n=>n.props.testID==='content-image-unavailable')).toBe(false);
 expect(host.all().some(n=>n.type==='Image')).toBe(false);
 expect(host.all().some(n=>n.props.accessibilityLabel==='이미지를 확인하지 못했어요. 새로고침해 주세요.')).toBe(true);
});
