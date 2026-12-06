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
import { countOf, expandWith, shownStrings, untranslated, type ExpandRules } from '../english-mode.test-support';
import { translateText } from '../../../components/ui/localization';
import { englishCopy } from '../copy.en';
import type { CommunityPort, CommunityWireRequest, CommunityWireResponse } from '../model/client';
import { CommunitySession } from '../model/session';
import { CardThumbs } from './card-thumbs';
import { CommunityComposePage } from './compose-page';
import { CommunityHomePage } from './home-page';
import { CommunityPostPage } from './post-page';

const POST = '0f8fad5b-d9cb-469f-a165-70867728950e';
const AT = '2026-11-19T01:02:03.123456Z';
// 닉네임·장소 이름·글·댓글·provider 카테고리·동네 이름이 UI 문구와 같은 값이다. `설정 닫기`는 공통 패턴에 맞고,
// `놀거리`는 게시판 주제 문구, `성수`는 공통 사전의 문구다. 카테고리와 동네 이름으로 오면 콘텐츠다.
const author = { displayName: '저장됨', avatar: null, isMe: false };
const place = { position: 0, available: true, name: '설정 닫기', categoryLabel: '놀거리', regionLabel: '성수', thumbnailAvailable: false, savedByMe: false };
const post = { postId: POST, topic: 'FOOD', body: '닫기\n다시 시도', bodyTruncated: false, author, places: [place],
  reactions: { like: { count: 3, mine: false }, wantToGo: { count: 1, mine: false } }, commentCount: 1, createdAt: AT, editedAt: null, revision: 1, review: null };
const comment = { commentId: '1b9d6bcd-bbfd-4b2d-9b5d-ab8dfbbd4bed', body: '불러오는 중', author: { displayName: '취소', avatar: null, isMe: false }, createdAt: AT, editedAt: null, revision: 1, review: null };
const CONTENT = ['저장됨', '설정 닫기', '놀거리 · 성수', '닫기', '다시 시도', '불러오는 중', '취소'];

const json = (status: number, body: unknown): CommunityWireResponse => ({ kind: 'response', status, bytes: new TextEncoder().encode(JSON.stringify(body)) });
const v1 = (body: Record<string, unknown>) => ({ schemaVersion: 'community-board.v1', serverTime: AT, ...body });
const flush = () => new Promise((resolve) => setTimeout(resolve, 0));

/** 준비한 응답을 차례로 돌려주는 port로 게시판을 열고 글 하나를 연다. */
async function openBoard() {
  const requests: CommunityWireRequest[] = [];
  const script: Record<string, CommunityWireResponse[]> = {
    'GET /best': [json(200, v1({ weekKey: '2026-11-16', items: [{ rank: 1, post }] }))],
    'GET /posts': [json(200, v1({ items: [post], nextCursor: null }))],
    'GET /posts/': [json(200, v1({ post }))],
    [`GET /posts/${POST}/comments`]: [json(200, v1({ items: [comment], nextCursor: null }))],
  };
  let ids = 0;
  const port: CommunityPort = {
    request: async (request) => {
      requests.push(request);
      const line = `${request.method} ${request.path}`;
      const key = Object.keys(script).sort((a, b) => b.length - a.length).find((prefix) => line.startsWith(prefix));
      return (key ? script[key]!.shift() : undefined) ?? { kind: 'transport', outcomeUnknown: false };
    },
    newId: async () => `00000000-0000-4000-8000-${String(++ids).padStart(12, '0')}`,
    currentEpoch: () => 1,
  };
  const session = new CommunitySession(port, 1, { enabled: true });
  session.buildingPress(0); session.openFromSheet(); await flush();
  session.openPost(POST); await flush();
  return { session, requests };
}

const rules: ExpandRules = {
  skip: ['Icon', 'Avatar', 'PlaceThumb', 'CardThumb', 'Spinner', 'FeedSkeleton', 'CommentBar', 'ReportSheet'],
  replace: new Map<unknown, (props: never) => unknown>([
    ['flat-list', (props: { ListHeaderComponent?: unknown; data?: readonly unknown[]; renderItem: (info: { item: unknown; index: number }) => unknown; ListEmptyComponent?: unknown }) => [
      props.ListHeaderComponent,
      ...(props.data?.length ? props.data.map((item, index) => props.renderItem({ item, index })) : [props.ListEmptyComponent]),
    ]],
    // 사진 조회를 감싸는 provider다. 글자는 children이 그린다.
    [CardThumbs, (props: { children?: unknown }) => props.children],
    // 닫혀 있는 시트와 확인 창은 화면에 없다.
    ['modal', (props: { visible?: boolean; children?: unknown }) => (props.visible ? props.children : null)],
  ]),
};
const shown = (tree: unknown) => shownStrings(expandWith(tree, rules), { textHosts: ['text'] });
const both = (render: () => unknown) => {
  const korean = shown(render());
  installEnglishMode([englishCopy]);
  const english = shown(render());
  restoreKoreanMode();
  return { korean, english };
};
const expectContentKept = ({ korean, english }: ReturnType<typeof both>, values: readonly string[]) => {
  for (const value of values) {
    expect(countOf(korean, value), value).toBeGreaterThan(0);
    expect(countOf(english, value), value).toBe(countOf(korean, value));
  }
  for (const translated of ['Saved', 'Close 설정', 'Things to do · Seongsu', 'Things to do · 성수', '놀거리 · Seongsu', 'Try again', 'Close', 'Loading', 'Cancel']) expect(english, translated).not.toContain(translated);
};

afterEach(() => restoreKoreanMode());

describe('neighborhood board in English mode', () => {
  it('shows the board home in English and keeps nicknames, post text and place names as written', async () => {
    const { session } = await openBoard();
    session.back();
    const home = both(() => CommunityHomePage({ session, snapshot: session.snapshot(), epoch: 1, onBack: () => undefined, bottomInset: 0 }));

    expect(untranslated(home.english, CONTENT)).toEqual([]);
    expect(home.english).toEqual(expect.arrayContaining([
      'Neighborhood board', 'Stories of places your squirrel neighbors visited', 'Back to village', 'Board menu', 'Write', 'All', 'Food', 'Cafe', 'Things to do', 'Free talk',
      "This week's BEST places", 'No. 1 this week', 'No. 1 this week, 닫기', 'New stories', 'Food story, 닫기', '3 likes, 1 comment', 'Want to go: 1', 'Want to go',
    ]));
    // 글의 첫 줄(`닫기`)은 카드 제목으로, 나머지는 본문으로 보인다.
    for (const value of ['저장됨', '설정 닫기', '놀거리 · 성수', '닫기', '다시 시도']) {
      expect(countOf(home.korean, value), value).toBeGreaterThan(0);
      expect(countOf(home.english, value), value).toBe(countOf(home.korean, value));
    }
    for (const translated of ['Saved', 'Close 설정', 'Things to do · Seongsu', 'Things to do · 성수', '놀거리 · Seongsu', 'Close', 'Try again']) expect(home.english, translated).not.toContain(translated);
  });

  it('shows a post and its comments in English and keeps what people wrote', async () => {
    const { session } = await openBoard();
    const page = both(() => CommunityPostPage({ session, snapshot: session.snapshot(), postId: POST, epoch: 1, onBack: () => undefined }));

    expect(untranslated(page.english, CONTENT)).toEqual([]);
    expect(page.english).toEqual(expect.arrayContaining([
      'Neighborhood board', 'Back', "Neighbor's post menu", 'Add to Saved', 'Like 3', 'Want to go 1', 'Comments 1',
      '취소, Just now, 불러오는 중', 'Report or block menu for the comment',
    ]));
    expectContentKept(page, ['저장됨', '설정 닫기', '놀거리 · 성수', '닫기', '다시 시도', '불러오는 중', '취소']);
  });

  it('sends the same read, comment and reaction requests in Korean and English', async () => {
    const act = async () => {
      const { session, requests } = await openBoard();
      // 댓글과 글은 사용자가 쓴 값이다. 공통 사전에 있는 문구와 같아도 그대로 보낸다.
      await session.submitComment(POST, '저장됨');
      await session.react(session.snapshot().posts[POST]!.post!, 'LIKE');
      await flush();
      return requests.map((request) => JSON.parse(JSON.stringify(request, (_key, value) => (value instanceof Uint8Array ? new TextDecoder().decode(value) : value))));
    };
    const korean = await act();
    installEnglishMode([englishCopy]);
    const english = await act();

    expect(korean.length).toBeGreaterThan(4);
    expect(JSON.stringify(english)).toBe(JSON.stringify(korean));
  });

  it('shows the write page in English and keeps the attached place as written', async () => {
    const { session } = await openBoard();
    session.startEdit(session.snapshot().posts[POST]!.post!);
    const page = both(() => CommunityComposePage({ session, snapshot: session.snapshot(), epoch: 1 }));

    expect(untranslated(page.english, CONTENT)).toEqual([]);
    expect(page.english).toEqual(expect.arrayContaining([
      'Edit place story', 'Close', 'Save', 'What kind of story is it?', 'Food', 'Cafe', 'Things to do', 'Free talk', 'Places to share',
      "Places can't be changed. To change them, delete this and post again.", 'Story text. The first line shows in bold on the card',
      'Write what you want to tell your neighbors.\nThe first line shows in bold on the card.',
    ]));
    for (const value of ['설정 닫기', '놀거리 · 성수']) {
      expect(countOf(page.korean, value), value).toBe(1);
      expect(countOf(page.english, value), value).toBe(1);
    }
    for (const translated of ['Close 설정', 'Things to do · Seongsu']) expect(page.english, translated).not.toContain(translated);
  });

  it('reads a post title in a card label as written, even when it looks like another phrase', async () => {
    // 글 제목이 다른 화면의 문구 틀(`…이 내 것이 됐어요`, `…을 구매할까요?`)과 같은 모양이다.
    const labels = async (title: string) => {
      const board = await openBoard();
      board.session.back();
      const snapshot = board.session.snapshot();
      const titled = { ...post, body: title };
      const withTitle = { ...snapshot, home: { ...snapshot.home, feed: [titled], best: snapshot.home.best.map((item) => ({ ...item, post: titled })) } };
      return shown(CommunityHomePage({ session: board.session, snapshot: withTitle as never, epoch: 1, onBack: () => undefined, bottomInset: 0 }));
    };
    installEnglishMode([englishCopy]);
    for (const title of ['드디어 이 집이 내 것이 됐어요', '이 케이크를 구매할까요?', '설정 닫기']) {
      const english = await labels(title);
      expect(english, title).toContain(`No. 1 this week, ${title}`);
      expect(english, title).toContain(`Food story, ${title}`);
      expect(countOf(english, title), title).toBeGreaterThan(0);
    }
  });

  it('shortens large counts the English way', () => {
    installEnglishMode([englishCopy]);

    // `formatCount`는 만 단위로 줄인 한국어 문자열을 만든다.
    expect(translateText('1.2만')).toBe('12K');
    expect(translateText('99.9만')).toBe('999K');
    expect(translateText('123.4만')).toBe('1.23M');
  });
});
