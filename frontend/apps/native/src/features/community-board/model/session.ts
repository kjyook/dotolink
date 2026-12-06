import {
  COMMUNITY_LIMITS,
  type CommunityAttachablePlace,
  type CommunityBest,
  type CommunityBlock,
  type CommunityComment,
  type CommunityPost,
  type CommunityReaction,
  type CommunityReactions,
  type CommunityReportReason,
  type CommunityTopic,
  type CommunityUnshareableReason,
} from '@pinpop/shared/community-board';
import { CommunityClient, type CommunityFailure, type CommunityPort, type CommunityTarget } from './client';
import { NOTICE, blockedNotice, errorCopy } from './copy';
import { commentBodyProblem, postBodyProblem } from './format';

/** Village building index of 마을회관 (fixture order). */
export const COMMUNITY_BUILDING_INDEX = 0;
/** R9: how long a "준비 중" signal keeps 마을회관 glow-only and SHARE on the notice (the server's readiness recheck period). */
export const COMMUNITY_UNAVAILABLE_TTL_MS = 60_000;

export type CommunityPageId = 'home' | 'compose' | 'blocks' | `post:${string}`;
export type LoadPhase = 'loading' | 'ready' | 'error';

export type HomeState = Readonly<{
  phase: LoadPhase;
  topic: CommunityTopic | null;
  best: CommunityBest['items'];
  feed: readonly CommunityPost[];
  serverTime: string;
  nextCursor: string | null;
  loadingMore: boolean;
}>;
export type PostState = Readonly<{
  phase: LoadPhase;
  post: CommunityPost | null;
  serverTime: string;
  comments: readonly CommunityComment[];
  commentsCursor: string | null;
  commentsPhase: LoadPhase;
}>;
/** A place in the composer: from the attachable list, or a read-only attached place while editing. */
export type ComposePlace = Readonly<{
  cardId: string | null;
  name: string;
  categoryLabel: string | null;
  regionLabel: string | null;
  shareable: boolean;
  reason: CommunityUnshareableReason | null;
}>;
export type ComposeState = Readonly<{
  mode: 'create' | 'edit';
  /** `share` returns to the saved-place detail after posting. */
  origin: 'board' | 'share';
  postId: string | null;
  revision: number;
  topic: CommunityTopic;
  body: string;
  places: readonly ComposePlace[];
  submitting: boolean;
  error: string | null;
}>;
export type AttachState = Readonly<{
  open: boolean;
  /** Cards ticked in the sheet, added together by "n곳 담기". */
  selected: readonly CommunityAttachablePlace[];
  phase: LoadPhase;
  items: readonly CommunityAttachablePlace[];
  nextCursor: string | null;
}>;
/** My comment being edited in the detail's comment bar. */
export type CommentEdit = Readonly<{ postId: string; commentId: string; revision: number; body: string }>;
/** The C11/D1 report sheet target: a post, or a comment on the shown post. */
export type ReportTarget = Readonly<{ kind: 'POST'; postId: string } | { kind: 'COMMENT'; postId: string; commentId: string }>;
export type BlocksState = Readonly<{ phase: LoadPhase; items: readonly CommunityBlock[]; nextCursor: string | null; loadingMore: boolean }>;
/** Values the saved-place detail already shows; opening the S1 sheet never calls the network. */
export type ShareCard = Readonly<{ cardId: string; name: string; categoryLabel: string | null; regionLabel: string | null }>;

export type CommunitySnapshot = Readonly<{
  sheet: boolean;
  sheetSeen: boolean;
  pages: readonly CommunityPageId[];
  /**
   * A "준비 중" signal (closed gate, no community routes): open pages show "준비 중", and for 60 seconds the building only
   * glows and SHARE shows the notice. The first tap after that clears it and asks the server again.
   */
  unavailable: boolean;
  home: HomeState;
  posts: Readonly<Record<string, PostState>>;
  images: Readonly<Record<string, string | 'missing'>>;
  pending: Readonly<Record<string, true>>;
  compose: ComposeState | null;
  attach: AttachState;
  share: ShareCard | null;
  notice: Notice | null;
  commentEdit: CommentEdit | null;
  /** Bumped when the comment bar should start over (sent, edit started or cancelled). */
  commentInput: number;
  report: ReportTarget | null;
  blocks: BlocksState;
}>;

/** Dark board toast (Figma): an icon, a line, an optional second line and an optional action. */
export type Notice = Readonly<{
  message: string;
  detail?: string;
  icon: 'check' | 'clock' | 'alert' | 'flag' | 'slash';
  action?: Readonly<{ label: string; target: 'archive' } | { label: string; target: 'post'; postId: string }>;
  revision: number;
}>;

export type CommunitySessionOptions = Readonly<{
  /** `EXPO_PUBLIC_PINPOP_COMMUNITY_ENABLED === '1'` and the My Home client flag. */
  enabled: boolean;
  /** A place was saved: refresh the library and My Home. */
  onPlaceSaved?: () => void;
  /** Toast action "보관함 보기". */
  onOpenArchive?: () => void;
  /** Clock for the "준비 중" TTL (tests); defaults to `Date.now`. */
  now?: () => number;
}>;

const EMPTY_HOME: HomeState = { phase: 'loading', topic: null, best: [], feed: [], serverTime: '', nextCursor: null, loadingMore: false };
const INITIAL: CommunitySnapshot = {
  sheet: false, sheetSeen: false, pages: [], unavailable: false, home: EMPTY_HOME, posts: {}, images: {}, pending: {},
  compose: null, attach: { open: false, selected: [], phase: 'loading', items: [], nextCursor: null }, share: null, notice: null,
  commentEdit: null, commentInput: 0, report: null, blocks: { phase: 'loading', items: [], nextCursor: null, loadingMore: false },
};
const IMAGE_CACHE = 40;
const IMAGE_CACHE_CHARS = 12 * 1024 * 1024;

/**
 * One owner epoch of the neighborhood board: building sheet, page stack, feed, detail, composer and the saved-place share
 * flow. Logout or an owner change disposes it, discarding drafts and late replies.
 */
export class CommunitySession {
  readonly client: CommunityClient;
  private value: CommunitySnapshot = INITIAL;
  private readonly listeners = new Set<() => void>();
  private readonly abort = new AbortController();
  private disposed = false;
  private homeGeneration = 0;
  /** requestIds whose outcome is unknown, reused by the user's retry of the same action. */
  private readonly unknownIds = new Map<string, string>();
  private readonly imageOrder: string[] = [];
  /** When the last "준비 중" signal arrived. */
  private unavailableAt = 0;

  constructor(port: CommunityPort, epoch: number, private readonly options: CommunitySessionOptions) {
    this.client = new CommunityClient(port, epoch);
  }

  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };
  snapshot = () => this.value;
  private set(patch: Partial<CommunitySnapshot>) {
    if (this.disposed) return;
    this.value = { ...this.value, ...patch };
    this.listeners.forEach(listener => listener());
  }
  private signal() {
    return this.abort.signal;
  }
  private notify(message: string, icon: Notice['icon'] = 'alert', extra: Pick<Notice, 'detail' | 'action'> = {}) {
    this.set({ notice: { message, icon, ...extra, revision: (this.value.notice?.revision ?? 0) + 1 } });
  }
  private patchPost(postId: string, patch: Partial<PostState>) {
    const current = this.value.posts[postId] ?? { phase: 'loading', post: null, serverTime: '', comments: [], commentsCursor: null, commentsPhase: 'loading' };
    this.set({ posts: { ...this.value.posts, [postId]: { ...current, ...patch } } });
  }
  private markUnavailable() {
    this.unavailableAt = (this.options.now ?? Date.now)();
    this.set({ unavailable: true, sheet: false, share: null, compose: null });
  }
  /** True while a "준비 중" signal is younger than the TTL; an expired one is cleared so the next entry asks the server. */
  private stillUnavailable(): boolean {
    if (!this.value.unavailable) return false;
    if ((this.options.now ?? Date.now)() - this.unavailableAt < COMMUNITY_UNAVAILABLE_TTL_MS) return true;
    this.set({ unavailable: false });
    return false;
  }
  /** Shared failure handling: "준비 중", unknown outcome or a closed-union message. */
  private handle(failure: CommunityFailure, unknownKey?: string, rateLimited?: Readonly<{ message: string; detail?: string }>): void {
    if (failure.kind === 'stale') return;
    if (failure.kind === 'unavailable') { this.markUnavailable(); this.notify(NOTICE.unavailable, 'clock'); return; }
    if (failure.kind === 'unknown') { this.notify(failure.outcomeUnknown ? NOTICE.unknown : NOTICE.retry); return; }
    if (unknownKey) this.unknownIds.delete(unknownKey);
    if (failure.kind === 'error' && failure.code === 'RATE_LIMITED' && rateLimited) {
      this.notify(rateLimited.message, 'clock', rateLimited.detail ? { detail: rateLimited.detail } : {});
      return;
    }
    this.notify(failure.kind === 'error' ? errorCopy(failure.code) : NOTICE.retry);
  }
  private async requestId(key: string): Promise<string> {
    const existing = this.unknownIds.get(key);
    if (existing) return existing;
    const id = await this.client.newRequestId();
    this.unknownIds.set(key, id);
    return id;
  }

  // ---- village entry ----

  /** Village building tapped. Opens the CTA sheet for 마을회관; true when it did (the scene skips its own cue). */
  buildingPress(index: number): boolean {
    if (index !== COMMUNITY_BUILDING_INDEX || !this.options.enabled) return false;
    if (this.value.pages.length > 0 || this.value.sheet || this.stillUnavailable()) return false;
    this.set({ sheet: true, sheetSeen: true });
    return true;
  }
  closeSheet(): void {
    this.set({ sheet: false });
  }
  openFromSheet(): void {
    if (!this.value.sheet) return;
    this.set({ sheet: false, pages: ['home'] });
    void this.refreshHome(true);
  }

  // ---- navigation ----

  back(): void {
    const top = this.value.pages.at(-1);
    if (top === 'compose') this.unknownIds.delete('compose:create'); // a discarded draft never lends its requestId to the next story
    const pages = this.value.pages.slice(0, -1);
    this.set({ pages, ...(top === 'compose' ? { compose: null, attach: { ...this.value.attach, open: false } } : {}) });
    if (top?.startsWith('post:') && this.value.commentEdit?.postId === top.slice('post:'.length)) this.set({ commentEdit: null });
    if (pages.at(-1) === 'home' && top !== undefined && (top.startsWith('post:') || top === 'blocks')) void this.refreshHome(false);
  }
  /** Leave every board page (the "준비 중" page, or after the board is closed). */
  leave(): void {
    this.unknownIds.delete('compose:create');
    this.set({ pages: [], compose: null, attach: { ...this.value.attach, open: false }, commentEdit: null, report: null });
  }
  dismissNotice(): void {
    this.set({ notice: null });
  }
  /** Runs the toast action ("보관함 보기", "게시글 보기"). */
  noticeAction(): void {
    const action = this.value.notice?.action;
    this.set({ notice: null });
    if (action?.target === 'archive') this.options.onOpenArchive?.();
    else if (action?.target === 'post') this.openPost(action.postId);
  }

  // ---- home ----

  async refreshHome(entry: boolean): Promise<void> {
    const generation = ++this.homeGeneration;
    const topic = this.value.home.topic;
    if (entry) this.set({ home: { ...EMPTY_HOME, topic } });
    const [best, feed] = await Promise.all([this.client.best(this.signal()), this.client.feed(topic, null, this.signal())]);
    if (this.disposed || generation !== this.homeGeneration) return;
    if (best.kind === 'unavailable' || feed.kind === 'unavailable') return this.markUnavailable();
    if (feed.kind !== 'ok') {
      if (feed.kind !== 'stale' && this.value.home.feed.length === 0) this.set({ home: { ...this.value.home, phase: 'error' } });
      return;
    }
    this.set({ home: {
      phase: 'ready', topic, best: best.kind === 'ok' ? best.value.items : this.value.home.best,
      feed: feed.value.items, serverTime: feed.value.serverTime, nextCursor: feed.value.nextCursor, loadingMore: false,
    } });
  }
  setTopic(topic: CommunityTopic | null): void {
    if (this.value.home.topic === topic) return;
    this.set({ home: { ...this.value.home, topic, phase: 'loading', feed: [], nextCursor: null } });
    void this.reloadFeed();
  }
  private async reloadFeed(): Promise<void> {
    const generation = ++this.homeGeneration;
    const topic = this.value.home.topic;
    const feed = await this.client.feed(topic, null, this.signal());
    if (this.disposed || generation !== this.homeGeneration) return;
    if (feed.kind === 'unavailable') return this.markUnavailable();
    if (feed.kind !== 'ok') return void (feed.kind !== 'stale' && this.set({ home: { ...this.value.home, phase: 'error' } }));
    this.set({ home: { ...this.value.home, phase: 'ready', feed: feed.value.items, serverTime: feed.value.serverTime, nextCursor: feed.value.nextCursor } });
  }
  async loadMore(): Promise<void> {
    const home = this.value.home;
    if (!home.nextCursor || home.loadingMore) return;
    const generation = this.homeGeneration;
    this.set({ home: { ...home, loadingMore: true } });
    const feed = await this.client.feed(home.topic, home.nextCursor, this.signal());
    if (this.disposed || generation !== this.homeGeneration) return;
    if (feed.kind === 'unavailable') return this.markUnavailable();
    const current = this.value.home;
    if (feed.kind !== 'ok') return this.set({ home: { ...current, loadingMore: false } });
    const seen = new Set(current.feed.map(post => post.postId));
    this.set({ home: { ...current, loadingMore: false, nextCursor: feed.value.nextCursor,
      feed: [...current.feed, ...feed.value.items.filter(post => !seen.has(post.postId))] } });
  }

  // ---- detail ----

  openPost(postId: string): void {
    const page: CommunityPageId = `post:${postId}`;
    if (this.value.pages.at(-1) === page) return;
    const seed = this.findPost(postId);
    this.set({ pages: [...this.value.pages, page] });
    this.patchPost(postId, { phase: seed ? 'ready' : 'loading', post: seed, serverTime: this.value.home.serverTime });
    void this.loadPost(postId);
  }
  /** `quiet` skips the not-found toast (a reload after a block already said what happened). */
  async loadPost(postId: string, quiet = false): Promise<void> {
    const [detail, comments] = await Promise.all([this.client.post(postId, this.signal()), this.client.comments(postId, null, this.signal())]);
    if (this.disposed) return;
    if (detail.kind === 'unavailable') return this.markUnavailable();
    if (detail.kind === 'error' && detail.code === 'POST_NOT_FOUND') {
      this.dropPost(postId);
      if (!quiet) this.notify(errorCopy('POST_NOT_FOUND'));
      return;
    }
    if (detail.kind !== 'ok') return void (detail.kind !== 'stale' && !this.value.posts[postId]?.post && this.patchPost(postId, { phase: 'error' }));
    this.replacePost(detail.value.post);
    this.patchPost(postId, {
      phase: 'ready', post: detail.value.post, serverTime: detail.value.serverTime,
      ...(comments.kind === 'ok'
        ? { comments: comments.value.items, commentsCursor: comments.value.nextCursor, commentsPhase: 'ready' as const }
        : { commentsPhase: comments.kind === 'stale' ? 'loading' as const : 'error' as const }),
    });
  }
  async loadMoreComments(postId: string): Promise<void> {
    const state = this.value.posts[postId];
    if (!state?.commentsCursor) return;
    const page = await this.client.comments(postId, state.commentsCursor, this.signal());
    if (page.kind !== 'ok') return;
    const current = this.value.posts[postId];
    if (!current) return;
    const seen = new Set(current.comments.map(comment => comment.commentId));
    this.patchPost(postId, { comments: [...current.comments, ...page.value.items.filter(c => !seen.has(c.commentId))], commentsCursor: page.value.nextCursor });
  }
  private findPost(postId: string): CommunityPost | null {
    return this.value.posts[postId]?.post ?? this.value.home.feed.find(post => post.postId === postId)
      ?? this.value.home.best.find(item => item.post.postId === postId)?.post ?? null;
  }
  /** Writes one post everywhere it is shown (feed, BEST, detail). */
  private replacePost(post: CommunityPost) {
    const home = this.value.home;
    this.set({ home: {
      ...home,
      feed: home.feed.map(item => (item.postId === post.postId ? post : item)),
      best: home.best.map(item => (item.post.postId === post.postId ? { ...item, post } : item)),
    } });
    if (this.value.posts[post.postId]) this.patchPost(post.postId, { post });
  }
  private dropPost(postId: string) {
    const home = this.value.home;
    const { [postId]: _removed, ...posts } = this.value.posts;
    this.set({
      pages: this.value.pages.filter(page => page !== `post:${postId}`), posts,
      home: { ...home, feed: home.feed.filter(post => post.postId !== postId), best: home.best.filter(item => item.post.postId !== postId) },
    });
  }

  // ---- reactions, save, images ----

  async react(post: CommunityPost, kind: CommunityReaction): Promise<void> {
    const key = `react:${post.postId}:${kind}`;
    if (this.value.pending[key]) return;
    const on = !(kind === 'LIKE' ? post.reactions.like.mine : post.reactions.wantToGo.mine);
    this.setPending(key, true);
    const result = await this.client.react(post.postId, kind, on, this.signal());
    this.setPending(key, false);
    if (result.kind === 'ok') return this.applyReactions(post.postId, result.value);
    this.handle(result);
  }
  private applyReactions(postId: string, reactions: CommunityReactions) {
    const post = this.findPost(postId);
    if (post) this.replacePost({ ...post, reactions });
  }
  async savePlace(post: CommunityPost, position: number): Promise<void> {
    const key = `save:${post.postId}:${position}`;
    if (this.value.pending[key]) return;
    this.setPending(key, true);
    const requestId = await this.requestId(key);
    const result = await this.client.save(post.postId, position, requestId, this.signal());
    this.setPending(key, false);
    if (result.kind !== 'ok') return this.handle(result, key);
    this.unknownIds.delete(key);
    const latest = this.findPost(post.postId) ?? post;
    this.replacePost({ ...latest, places: latest.places.map(place => (place.position === position ? { ...place, savedByMe: true } : place)) });
    this.notify(result.value.outcome === 'CREATED' ? NOTICE.saved : NOTICE.alreadySaved, 'check',
      this.options.onOpenArchive ? { action: { label: '보관함 보기', target: 'archive' } } : {});
    this.options.onPlaceSaved?.();
  }
  /** Loads one place thumbnail as a memory-only data URI; bounded cache. */
  async loadImage(postId: string, position: number): Promise<void> {
    const key = `${postId}/${position}`;
    if (key in this.value.images || this.value.pending[`image:${key}`]) return;
    this.setPending(`image:${key}`, true);
    const result = await this.client.image(postId, position, this.signal());
    this.setPending(`image:${key}`, false);
    if (result.kind === 'stale') return;
    if (result.kind === 'unknown') return; // left uncached; the next mount of this thumbnail retries
    this.imageOrder.push(key);
    const images: Record<string, string> = { ...this.value.images, [key]: result.kind === 'ok' ? result.value : 'missing' };
    // Bounded by count and by data-URI characters so a page of large photos cannot grow memory without limit.
    const size = () => this.imageOrder.reduce((total, item) => total + (images[item]?.length ?? 0), 0);
    while (this.imageOrder.length > IMAGE_CACHE || (this.imageOrder.length > 1 && size() > IMAGE_CACHE_CHARS)) delete images[this.imageOrder.shift() as string];
    this.set({ images });
  }
  private setPending(key: string, on: boolean) {
    const { [key]: _current, ...rest } = this.value.pending;
    this.set({ pending: on ? { ...rest, [key]: true } : rest });
  }

  // ---- composer ----

  startCompose(): void {
    this.set({ compose: { mode: 'create', origin: 'board', postId: null, revision: 0, topic: 'FOOD', body: '', places: [], submitting: false, error: null },
      pages: [...this.value.pages, 'compose'] });
  }
  startEdit(post: CommunityPost): void {
    this.set({
      compose: {
        mode: 'edit', origin: 'board', postId: post.postId, revision: post.revision, topic: post.topic, body: post.body, submitting: false, error: null,
        places: post.places.map(place => ({ cardId: null, name: place.name ?? '볼 수 없는 장소', categoryLabel: place.categoryLabel,
          regionLabel: place.regionLabel, shareable: true, reason: null })),
      },
      pages: [...this.value.pages, 'compose'],
    });
  }
  editCompose(patch: Partial<Pick<ComposeState, 'topic' | 'body'>>): void {
    const compose = this.value.compose;
    if (compose && !compose.submitting) this.set({ compose: { ...compose, ...patch, error: null } });
  }
  removePlace(index: number): void {
    const compose = this.value.compose;
    if (compose?.mode === 'create' && !compose.submitting) this.set({ compose: { ...compose, places: compose.places.filter((_, i) => i !== index) } });
  }
  async openAttach(): Promise<void> {
    if (this.value.compose?.mode !== 'create') return;
    this.set({ attach: { open: true, selected: [], phase: 'loading', items: [], nextCursor: null } });
    const page = await this.client.attachable(null, this.signal());
    if (page.kind === 'unavailable') return this.markUnavailable();
    this.set({ attach: page.kind === 'ok'
      ? { ...this.value.attach, phase: 'ready', items: page.value.items, nextCursor: page.value.nextCursor }
      : { ...this.value.attach, phase: 'error' } });
  }
  async loadMoreAttachable(): Promise<void> {
    const attach = this.value.attach;
    if (!attach.nextCursor) return;
    const page = await this.client.attachable(attach.nextCursor, this.signal());
    if (page.kind !== 'ok') return;
    const seen = new Set(this.value.attach.items.map(item => item.cardId));
    this.set({ attach: { ...this.value.attach, items: [...this.value.attach.items, ...page.value.items.filter(i => !seen.has(i.cardId))],
      nextCursor: page.value.nextCursor } });
  }
  closeAttach(): void {
    this.set({ attach: { ...this.value.attach, open: false } });
  }
  /** Ticks or unticks a card in the sheet; attached and ticked cards together stay within five. */
  togglePick(item: CommunityAttachablePlace): void {
    const compose = this.value.compose;
    const attach = this.value.attach;
    if (!compose || compose.mode !== 'create' || !item.shareable || compose.places.some(place => place.cardId === item.cardId)) return;
    const ticked = attach.selected.some(picked => picked.cardId === item.cardId);
    if (!ticked && compose.places.length + attach.selected.length >= COMMUNITY_LIMITS.placesPerPost) return;
    this.set({ attach: { ...attach, selected: ticked ? attach.selected.filter(picked => picked.cardId !== item.cardId) : [...attach.selected, item] } });
  }
  confirmPicks(): void {
    const compose = this.value.compose;
    const attach = this.value.attach;
    if (!compose || attach.selected.length === 0) return;
    this.set({ compose: { ...compose, places: [...compose.places, ...attach.selected.map(attachedPlace)], error: null },
      attach: { ...attach, open: false, selected: [] } });
  }
  canSubmit(): boolean {
    const compose = this.value.compose;
    if (!compose || compose.submitting || postBodyProblem(compose.body) !== null) return false;
    // R10: places are optional (0–5); an attached place that cannot be shared must be removed first.
    return compose.mode === 'edit' || compose.places.every(place => place.shareable);
  }
  async submit(): Promise<void> {
    const compose = this.value.compose;
    if (!compose || !this.canSubmit()) return;
    this.set({ compose: { ...compose, submitting: true, error: null } });
    const body = compose.body.normalize('NFC').trim();
    if (compose.mode === 'edit' && compose.postId) return this.submitEdit(compose, compose.postId, body);
    const key = 'compose:create';
    const requestId = await this.requestId(key);
    const result = await this.client.create({ requestId, topic: compose.topic, body,
      cardIds: compose.places.flatMap(place => (place.cardId ? [place.cardId] : [])) }, this.signal());
    if (result.kind === 'ok') {
      this.unknownIds.delete(key);
      const post = result.value.post;
      const pages = this.value.pages.filter(page => page !== 'compose');
      this.patchPost(post.postId, { phase: 'ready', post, serverTime: result.value.serverTime, comments: [], commentsPhase: 'ready' });
      if (compose.origin === 'share') {
        // Back on the saved-place detail; the toast opens the new story.
        this.set({ compose: null, pages });
        this.notify(NOTICE.posted, 'check', { action: { label: '게시글 보기', target: 'post', postId: post.postId } });
      } else {
        // Back on the board with the new story on top of the feed.
        const home = this.value.home;
        this.set({ compose: null, pages, home: { ...home, feed: [post, ...home.feed.filter(item => item.postId !== post.postId)] } });
        this.notify(NOTICE.postedBoard, 'check');
        void this.refreshHome(false);
      }
      return;
    }
    if (result.kind === 'error' && result.code === 'IDEMPOTENCY_KEY_REUSED') this.unknownIds.delete(key);
    this.failCompose(result, key);
  }
  private async submitEdit(compose: ComposeState, postId: string, body: string): Promise<void> {
    const result = await this.client.update(postId, { expectedRevision: compose.revision, topic: compose.topic, body }, this.signal());
    if (result.kind === 'ok') {
      this.replacePost(result.value.post);
      this.set({ compose: null, pages: this.value.pages.filter(page => page !== 'compose') });
      this.notify(NOTICE.updated, 'check');
      return;
    }
    if (result.kind === 'error' && result.code === 'REVISION_CONFLICT') {
      // Conflict-refetch: show the latest server text and revision; the author decides again.
      const latest = await this.client.post(postId, this.signal());
      const current = this.value.compose;
      if (latest.kind === 'ok' && current) {
        this.replacePost(latest.value.post);
        this.set({ compose: { ...current, submitting: false, revision: latest.value.post.revision, topic: latest.value.post.topic,
          body: latest.value.post.body, error: NOTICE.conflict } });
        this.notify(NOTICE.conflict, 'alert');
        return;
      }
    }
    this.failCompose(result);
  }
  private failCompose(failure: CommunityFailure, key?: string) {
    if (failure.kind === 'stale') return;
    if (failure.kind === 'unavailable') { this.markUnavailable(); this.notify(NOTICE.unavailable, 'clock'); return; }
    if (failure.kind === 'error' && key) this.unknownIds.delete(key);
    const message = failure.kind === 'error' ? errorCopy(failure.code) : failure.kind === 'unknown' && failure.outcomeUnknown ? NOTICE.unknown : NOTICE.retry;
    const compose = this.value.compose;
    if (compose) this.set({ compose: { ...compose, submitting: false, error: message } });
    if (failure.kind === 'error' && failure.code === 'RATE_LIMITED') this.notify(NOTICE.rateLimited, 'clock', { detail: NOTICE.rateLimitedDetail });
    else this.notify(message, 'alert');
  }
  async deletePost(postId: string): Promise<void> {
    const key = `delete:${postId}`;
    if (this.value.pending[key]) return;
    this.setPending(key, true);
    const result = await this.client.remove(postId, this.signal());
    this.setPending(key, false);
    if (result.kind === 'ok' || (result.kind === 'error' && result.code === 'POST_NOT_FOUND')) {
      this.dropPost(postId);
      this.notify(NOTICE.deleted, 'check');
      if (this.value.pages.at(-1) === 'home') void this.refreshHome(false);
      return;
    }
    this.handle(result);
  }

  // ---- comments (B8) ----

  /** Sends the comment bar: a new comment, or the edit started with `startCommentEdit`. True when the bar may clear. */
  async submitComment(postId: string, body: string): Promise<boolean> {
    const text = body.normalize('NFC').trim();
    if (commentBodyProblem(text) !== null) return false;
    const edit = this.value.commentEdit?.postId === postId ? this.value.commentEdit : null;
    const key = edit ? `comment-edit:${edit.commentId}` : `comment:${postId}`;
    if (this.value.pending[key]) return false;
    this.setPending(key, true);
    if (edit) return this.submitCommentEdit(edit, text, key);
    const requestId = await this.requestId(key);
    const result = await this.client.createComment(postId, { requestId, body: text }, this.signal());
    this.setPending(key, false);
    if (result.kind === 'ok') {
      this.unknownIds.delete(key);
      const state = this.value.posts[postId];
      if (state) this.patchPost(postId, { comments: [...state.comments.filter(c => c.commentId !== result.value.comment.commentId), result.value.comment],
        serverTime: result.value.serverTime });
      this.adjustCommentCount(postId, 1);
      this.set({ commentInput: this.value.commentInput + 1 });
      return true;
    }
    if (result.kind === 'error' && result.code === 'IDEMPOTENCY_KEY_REUSED') this.unknownIds.delete(key);
    if (result.kind === 'error' && result.code === 'POST_NOT_FOUND') this.dropPost(postId);
    this.handle(result, key, { message: NOTICE.commentRateLimited, detail: NOTICE.commentRateLimitedDetail });
    return false;
  }
  private async submitCommentEdit(edit: CommentEdit, body: string, key: string): Promise<boolean> {
    const result = await this.client.updateComment(edit.commentId, { expectedRevision: edit.revision, body }, this.signal());
    this.setPending(key, false);
    if (result.kind === 'ok') {
      this.replaceComment(edit.postId, result.value.comment);
      this.set({ commentEdit: null, commentInput: this.value.commentInput + 1 });
      this.notify(NOTICE.commentUpdated, 'check');
      return true;
    }
    if (result.kind === 'error' && (result.code === 'REVISION_CONFLICT' || result.code === 'COMMENT_NOT_FOUND')) {
      // The comment changed or disappeared elsewhere: reload the thread and let the author start again.
      this.set({ commentEdit: null, commentInput: this.value.commentInput + 1 });
      this.notify(result.code === 'REVISION_CONFLICT' ? NOTICE.commentConflict : errorCopy(result.code));
      void this.loadPost(edit.postId);
      return false;
    }
    this.handle(result);
    return false;
  }
  startCommentEdit(postId: string, comment: CommunityComment): void {
    if (!comment.author.isMe) return;
    this.set({ commentEdit: { postId, commentId: comment.commentId, revision: comment.revision, body: comment.body }, commentInput: this.value.commentInput + 1 });
  }
  cancelCommentEdit(): void {
    if (this.value.commentEdit) this.set({ commentEdit: null, commentInput: this.value.commentInput + 1 });
  }
  async deleteComment(postId: string, commentId: string): Promise<void> {
    const key = `comment-delete:${commentId}`;
    if (this.value.pending[key]) return;
    this.setPending(key, true);
    const result = await this.client.removeComment(commentId, this.signal());
    this.setPending(key, false);
    if (result.kind === 'ok' || (result.kind === 'error' && result.code === 'COMMENT_NOT_FOUND')) {
      const state = this.value.posts[postId];
      const counted = state?.comments.find(comment => comment.commentId === commentId)?.review === null;
      if (state) this.patchPost(postId, { comments: state.comments.filter(comment => comment.commentId !== commentId) });
      // Only visible comments are in the global count (R13); my comment under review is not.
      if (result.kind === 'ok' && counted) this.adjustCommentCount(postId, -1);
      if (this.value.commentEdit?.commentId === commentId) this.set({ commentEdit: null, commentInput: this.value.commentInput + 1 });
      this.notify(NOTICE.commentDeleted, 'check');
      return;
    }
    this.handle(result);
  }
  private replaceComment(postId: string, comment: CommunityComment) {
    const state = this.value.posts[postId];
    if (state) this.patchPost(postId, { comments: state.comments.map(item => (item.commentId === comment.commentId ? comment : item)) });
  }
  private adjustCommentCount(postId: string, delta: number) {
    const post = this.findPost(postId);
    if (post) this.replacePost({ ...post, commentCount: Math.max(0, post.commentCount + delta) });
  }

  // ---- report and block (C11, D1–D4) ----

  openReport(target: ReportTarget): void {
    this.set({ report: target });
  }
  closeReport(): void {
    this.set({ report: null });
  }
  /** Sends the picked reason; the sheet stays open on an unknown outcome so the same report can be sent again. */
  async submitReport(reason: CommunityReportReason): Promise<void> {
    const target = this.value.report;
    if (!target || this.value.pending.report) return;
    this.setPending('report', true);
    const result = await this.client.report(target.kind === 'COMMENT' ? { commentId: target.commentId } : { postId: target.postId }, reason, this.signal());
    this.setPending('report', false);
    if (result.kind === 'ok') {
      this.set({ report: null });
      this.notify(NOTICE.reported, 'flag');
      return;
    }
    if (result.kind === 'error' || result.kind === 'unavailable') this.set({ report: null });
    this.handle(result, undefined, { message: NOTICE.reportRateLimited });
  }
  /** Blocks the author of a post or comment; the server-filtered feed and thread are reloaded. */
  async block(postId: string, target: CommunityTarget): Promise<void> {
    if (this.value.pending.block) return;
    this.setPending('block', true);
    const result = await this.client.block(target, this.signal());
    this.setPending('block', false);
    if (result.kind !== 'ok') return this.handle(result);
    this.notify(blockedNotice(result.value.displayName), 'slash');
    this.set({ blocks: { ...this.value.blocks, phase: 'loading', items: [], nextCursor: null } });
    if ('commentId' in target) void this.loadPost(postId, true);
    else this.dropPost(postId);
    if (this.value.pages.includes('home')) void this.refreshHome(false);
  }
  openBlocks(): void {
    if (this.value.pages.at(-1) === 'blocks') return;
    this.set({ pages: [...this.value.pages, 'blocks'], blocks: { phase: 'loading', items: [], nextCursor: null, loadingMore: false } });
    void this.loadBlocks();
  }
  async loadBlocks(): Promise<void> {
    this.set({ blocks: { ...this.value.blocks, phase: 'loading' } });
    const page = await this.client.blocks(null, this.signal());
    if (page.kind === 'unavailable') return this.markUnavailable();
    if (page.kind === 'stale') return;
    this.set({ blocks: page.kind === 'ok'
      ? { phase: 'ready', items: page.value.items, nextCursor: page.value.nextCursor, loadingMore: false }
      : { ...this.value.blocks, phase: 'error' } });
  }
  async loadMoreBlocks(): Promise<void> {
    const blocks = this.value.blocks;
    if (!blocks.nextCursor || blocks.loadingMore) return;
    this.set({ blocks: { ...blocks, loadingMore: true } });
    const page = await this.client.blocks(blocks.nextCursor, this.signal());
    const current = this.value.blocks;
    if (page.kind !== 'ok') return this.set({ blocks: { ...current, loadingMore: false } });
    const seen = new Set(current.items.map(item => item.blockId));
    this.set({ blocks: { ...current, loadingMore: false, nextCursor: page.value.nextCursor,
      items: [...current.items, ...page.value.items.filter(item => !seen.has(item.blockId))] } });
  }
  async unblock(blockId: string): Promise<void> {
    const key = `unblock:${blockId}`;
    if (this.value.pending[key]) return;
    this.setPending(key, true);
    const result = await this.client.unblock(blockId, this.signal());
    this.setPending(key, false);
    if (result.kind === 'ok' || (result.kind === 'error' && result.code === 'BLOCK_NOT_FOUND')) {
      this.set({ blocks: { ...this.value.blocks, items: this.value.blocks.items.filter(item => item.blockId !== blockId) } });
      this.notify(NOTICE.unblocked, 'check');
      return;
    }
    this.handle(result);
  }

  // ---- saved-place detail share (S1) ----

  /** SHARE on a saved-place detail. Opens S1 without any request, or says "준비 중" within the TTL. */
  requestShare(card: ShareCard): void {
    if (!this.options.enabled) return;
    if (this.stillUnavailable()) return this.notify(NOTICE.unavailable, 'clock');
    this.set({ share: card });
  }
  cancelShare(): void {
    this.set({ share: null });
  }
  /** "글 쓰러 가기": resolve the card's attachability, then open the composer with it attached. */
  async confirmShare(): Promise<void> {
    const card = this.value.share;
    if (!card || this.value.pending.share) return;
    this.setPending('share', true);
    const result = await this.client.attachableCard(card.cardId, this.signal());
    this.setPending('share', false);
    // A general failure keeps the sheet so "글 쓰러 가기" can be pressed again.
    if (result.kind === 'unknown') return this.handle(result);
    this.set({ share: null });
    if (result.kind !== 'ok') return this.handle(result);
    const item = result.value.items[0];
    if (!item) return this.notify(NOTICE.retry);
    this.set({
      compose: { mode: 'create', origin: 'share', postId: null, revision: 0, topic: 'FOOD', body: '', places: [attachedPlace(item)], submitting: false, error: null },
      pages: [...this.value.pages, 'compose'],
    });
  }

  /** Owner change or logout: drop drafts and every late reply. */
  reset(): void {
    this.dispose();
  }
  dispose(): void {
    this.disposed = true;
    this.abort.abort();
    this.listeners.clear();
    this.unknownIds.clear();
  }
  get isDisposed() {
    return this.disposed;
  }
}

const attachedPlace = (item: CommunityAttachablePlace): ComposePlace => ({
  cardId: item.cardId, name: item.name, categoryLabel: item.categoryLabel, regionLabel: item.regionLabel, shareable: item.shareable, reason: item.reason,
});
