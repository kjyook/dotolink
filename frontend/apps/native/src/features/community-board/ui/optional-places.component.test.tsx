import { afterEach, describe, expect, it, vi } from 'vitest';

// 화면 모듈이 `require`로 읽는 글꼴과 그림은 Node가 읽을 수 없어서 미리 값만 넣어 둔다.
vi.hoisted(() => {
  const { createRequire } = require('node:module') as {
    createRequire(path: string): { resolve(id: string): string; cache: Record<string, unknown> };
  };
  const assets = createRequire(import.meta.url);
  for (const asset of ['fonts/Jua-Regular.ttf', 'app-launch/squirrel.png', 'community-board/board-hero.jpg']) {
    assets.cache[assets.resolve(`../../../../assets/${asset}`)] = { exports: 1 };
  }
});

vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useState: (initial: unknown) => [typeof initial === 'function' ? (initial as () => unknown)() : initial, () => undefined],
  useEffect: () => undefined,
  useRef: (initial: unknown) => ({ current: initial }),
  useContext: (context: { _currentValue: unknown }) => context._currentValue,
}));
vi.mock('react-native', () => ({
  ActivityIndicator: 'activity', FlatList: 'flat-list', KeyboardAvoidingView: 'keyboard', Modal: 'modal', Platform: { OS: 'ios' },
  Pressable: 'pressable', ScrollView: 'scroll', StyleSheet: { create: (styles: unknown) => styles, absoluteFill: {}, hairlineWidth: 1 },
  Text: 'native-text', TextInput: 'input', View: 'view',
}));
vi.mock('expo-image', () => ({ Image: 'image' }));
vi.mock('expo-font', () => ({ useFonts: () => [true, null] }));
vi.mock('react-native-svg', () => ({
  default: 'svg', Circle: 'circle', Defs: 'defs', Line: 'line', LinearGradient: 'gradient', Path: 'path', Polyline: 'polyline', Rect: 'rect', Stop: 'stop',
}));
vi.mock('react-native-safe-area-context', () => ({ useSafeAreaInsets: () => ({ top: 47, bottom: 34, left: 0, right: 0 }) }));
vi.mock('../../../components/ui', () => ({ Text: 'text' }));
vi.mock('../../my-home', () => ({ useNativeMyHomeRankingAvatar: () => null }));
vi.mock('../../auth', () => ({ SavedPlaceImagesQuery: 'images-query' }));
vi.mock('../../../components/ui/content-image', () => ({ ContentImage: 'content-image' }));
vi.mock('../../../components/layout/page-navigation', () => ({ usePageBack: () => () => undefined }));

import { installEnglishMode, restoreKoreanMode } from '../../../app/english-mode.test-support';
import { expandWith, shownStrings, type ExpandRules } from '../english-mode.test-support';
import { englishCopy } from '../copy.en';
import type { CommunityPort, CommunityWireResponse } from '../model/client';
import { CommunitySession } from '../model/session';
import { CardThumbs } from './card-thumbs';
import { PlaceThumb } from './parts';
import { CommunityComposePage } from './compose-page';
import { CommunityHomePage } from './home-page';
import { CommunityPostPage } from './post-page';

const AT = '2026-11-19T01:02:03.123456Z';
const WITH_PLACE = '0f8fad5b-d9cb-469f-a165-70867728950e';
const NO_PLACE = '3f2504e0-4f89-41d3-9a0c-0305e82c3301';
const CARD = '7c9e6679-7425-40de-944b-e07fc1f90ae7';
const author = { displayName: '느긋한 수달 #2041', avatar: null, isMe: true };
const place = { position: 0, available: true, name: '느린 오후', categoryLabel: '양식', regionLabel: '마포구 망원동', thumbnailAvailable: false, savedByMe: false };
const post = (postId: string, places: unknown[], body: string) => ({
  postId, topic: places.length ? 'FOOD' : 'FREE', body, bodyTruncated: false, author, places,
  reactions: { like: { count: 2, mine: false }, wantToGo: { count: 0, mine: false } }, commentCount: 0, createdAt: AT, editedAt: null, revision: 1, review: null,
});
const withPlace = post(WITH_PLACE, [place], '파스타집 찾았어요');
const noPlace = post(NO_PLACE, [], '동네 산책 같이 해요');
const json = (status: number, body: unknown): CommunityWireResponse => ({ kind: 'response', status, bytes: new TextEncoder().encode(JSON.stringify(body)) });
const v1 = (body: Record<string, unknown>) => ({ schemaVersion: 'community-board.v1', serverTime: AT, ...body });
const flush = () => new Promise((resolve) => setTimeout(resolve, 0));

/** Opens the board with BEST #1 carrying a place and #2 without one (a defensive case: the server ranks only stories with places). */
async function openBoard() {
  const script: Record<string, CommunityWireResponse[]> = {
    'GET /best': [json(200, v1({ weekKey: '2026-11-16', items: [{ rank: 1, post: withPlace }, { rank: 2, post: noPlace }] }))],
    'GET /posts': [json(200, v1({ items: [noPlace, withPlace], nextCursor: null }))],
    [`GET /posts/${NO_PLACE}/comments`]: [json(200, v1({ items: [], nextCursor: null }))],
    'GET /posts/': [json(200, v1({ post: noPlace }))],
    'GET /attachable-places': [json(200, v1({ items: [{ cardId: CARD, name: '느린 오후', categoryLabel: '양식', regionLabel: null,
      thumbnailAvailable: false, shareable: true, reason: null }], nextCursor: null }))],
  };
  const port: CommunityPort = {
    request: async (request) => {
      const line = `${request.method} ${request.path}`;
      const key = Object.keys(script).sort((a, b) => b.length - a.length).find((prefix) => line.startsWith(prefix));
      return (key ? script[key]!.shift() : undefined) ?? { kind: 'transport', outcomeUnknown: false };
    },
    newId: async () => '00000000-0000-4000-8000-000000000001',
    currentEpoch: () => 1,
  };
  const session = new CommunitySession(port, 1, { enabled: true });
  session.buildingPress(0); session.openFromSheet(); await flush();
  return session;
}

type Node = { type: unknown; props: Record<string, unknown> };
const rules: ExpandRules = {
  skip: ['Icon', 'Avatar', 'CardThumb', 'Spinner', 'FeedSkeleton', 'CommentBar', 'ReportSheet'],
  replace: new Map<unknown, (props: never) => unknown>([
    ['flat-list', (props: { ListHeaderComponent?: unknown; data?: readonly unknown[]; renderItem: (info: { item: unknown; index: number }) => unknown; ListEmptyComponent?: unknown }) => [
      props.ListHeaderComponent,
      ...(props.data?.length ? props.data.map((item, index) => props.renderItem({ item, index })) : [props.ListEmptyComponent]),
    ]],
    [CardThumbs, (props: { children?: unknown }) => props.children],
    ['modal', (props: { visible?: boolean; children?: unknown }) => (props.visible ? props.children : null)],
  ]),
};
/** Every expanded node whose testID matches, and every place thumbnail (PlaceThumb) below it. */
function find(tree: unknown, testID: string | RegExp): Node[] {
  const found: Node[] = [];
  const visit = (node: unknown): void => {
    if (Array.isArray(node)) return node.forEach(visit);
    if (!node || typeof node !== 'object' || !('props' in node)) return;
    const { props } = node as Node;
    const id = props.testID;
    if (typeof id === 'string' && (typeof testID === 'string' ? id === testID : testID.test(id))) found.push(node as Node);
    Object.values(props).forEach(visit);
  };
  visit(tree);
  return found;
}
const placeThumbs = (tree: unknown) => find(tree, 'place-thumb');
const thumbRules: ExpandRules = { ...rules, replace: new Map([...rules.replace!, [PlaceThumb, () => ({ type: 'view', props: { testID: 'place-thumb' } })]]) };
const strings = (tree: unknown) => shownStrings(tree, { textHosts: ['text'] });

afterEach(() => restoreKoreanMode());

describe('stories without places (R10)', () => {
  it('draws the feed card and BEST #2 without a place', async () => {
    const session = await openBoard();
    const tree = expandWith(CommunityHomePage({ session, snapshot: session.snapshot(), epoch: 1, onBack: () => undefined, bottomInset: 0 }), thumbRules);
    const [card] = find(tree, `community-post-${NO_PLACE}`);
    expect(card).toBeDefined();
    expect(placeThumbs(card)).toHaveLength(0);
    expect(strings(card)).toContain('동네 산책 같이 해요');
    expect(strings(card)).not.toContain('느린 오후');
    expect(placeThumbs(find(tree, `community-post-${WITH_PLACE}`)[0])).toHaveLength(1);
    // BEST #2 without a place shows its topic instead of a photo.
    expect(find(tree, 'community-best-second-topic')).toHaveLength(1);
  });

  it('shows only the body on the detail of a story without places', async () => {
    const session = await openBoard();
    session.openPost(NO_PLACE);
    await flush();
    const tree = expandWith(CommunityPostPage({ session, snapshot: session.snapshot(), postId: NO_PLACE, epoch: 1, onBack: () => undefined }), thumbRules);
    expect(strings(tree)).toContain('동네 산책 같이 해요');
    expect(find(tree, /^community-(save-|place-missing)/)).toHaveLength(0);
    expect(placeThumbs(tree)).toHaveLength(0);
  });

  it('labels the composer for optional places in Korean and English', async () => {
    const session = await openBoard();
    session.startCompose();
    const render = () => strings(expandWith(CommunityComposePage({ session, snapshot: session.snapshot(), epoch: 1 }), rules));
    const korean = render();
    expect(korean).toEqual(expect.arrayContaining(['공유할 장소(선택)', '보관함에서 장소 담기', '이웃에게 들려주고 싶은 이야기를 적어 주세요.\n첫 줄은 카드에서 굵게 보여요.']));
    expect(korean).not.toContain('보관함에서 장소 더 담기');
    expect(korean.some(value => value.includes('이 장소의'))).toBe(false);
    installEnglishMode([englishCopy]);
    expect(render()).toEqual(expect.arrayContaining(['Places to share (optional)', 'Add places from Saved',
      'Write what you want to tell your neighbors.\nThe first line shows in bold on the card.']));
  });

  it('says "더 담기" once a place is attached and hides the place section when editing a story without places', async () => {
    const session = await openBoard();
    session.startCompose();
    await session.openAttach();
    session.togglePick(session.snapshot().attach.items[0]!);
    session.confirmPicks();
    const attached = strings(expandWith(CommunityComposePage({ session, snapshot: session.snapshot(), epoch: 1 }), rules));
    expect(attached).toEqual(expect.arrayContaining(['공유할 장소(선택)', '보관함에서 장소 더 담기', '느린 오후']));
    session.back();
    session.startEdit(noPlace as never);
    const edit = strings(expandWith(CommunityComposePage({ session, snapshot: session.snapshot(), epoch: 1 }), rules));
    expect(edit.filter(value => value.startsWith('공유할 장소'))).toEqual([]);
    expect(edit.some(value => value.startsWith('장소는 바꿀 수 없어요'))).toBe(false);
    expect(edit.some(value => value.startsWith('보관함에서'))).toBe(false);
  });
});
