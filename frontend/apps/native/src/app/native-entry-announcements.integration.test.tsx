import { createElement, Fragment } from 'react';
import ts from 'typescript';
import { useMapModalPresentation } from '../features/map/use-map-modal-presentation';
const { createServer } = require('node:http') as { createServer: (handler: (request: any, response: any) => void) => any };
type Server = any;
const { createRequire } = require('node:module') as { createRequire: (path: string) => any };
import { afterAll, afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
const native = vi.hoisted(() => ({
  platform: 'ios', deferSlides: false, state: 'active', listeners: new Set<(state: string) => void>(), focus: vi.fn(), announce: vi.fn(),
  interactions: [] as (() => void)[], width: 390, height: 844, fontScale: 1,
}));
vi.mock('react', async original => {
  const actual = await original<typeof import('react')>();
  const { announcementTestRuntime: r } = await import('../features/announcements/announcement-test-runtime');
  return { ...actual, useState: r.useState.bind(r), useRef: r.useRef.bind(r), useMemo: r.useMemo.bind(r),
    useCallback: (fn: any, deps: any) => r.useMemo(() => fn, deps),
    useEffect: r.useEffect.bind(r), useLayoutEffect: r.useEffect.bind(r),
    useSyncExternalStore: (subscribe: any, get: any) => { r.useEffect(() => subscribe(() => { r.dirty = true; }), [subscribe]); return get(); } };
});
vi.mock('react-native', async () => {
  const { createElement } = await import('react');
  const flatten = (value: any): any => Array.isArray(value) ? Object.assign({}, ...value.map(flatten)) : value ?? {};
  return {
    View: 'view', Text: 'text', Image: 'image', Modal: 'modal', Pressable: 'pressable', ScrollView: 'scroll',
    FlatList: (props: any) => createElement('flat-list', props,
      props.data.map((item: any, index: number) => !native.deferSlides && Math.abs(index - (props.accessibilityValue.now - 1)) <= 1
        ? createElement('slide', { key: item.id }, props.renderItem({ item, index })) : null)),
    Platform: { get OS() { return native.platform; } }, useWindowDimensions: () => ({ ...native, scale: 1 }),
    StyleSheet: { create: (value: any) => value, flatten, absoluteFill: { position: 'absolute', inset: 0 } },
    AppState: { get currentState() { return native.state; }, addEventListener: (_: string, fn: any) => {
      native.listeners.add(fn); return { remove: () => native.listeners.delete(fn) }; } },
    AccessibilityInfo: { setAccessibilityFocus: native.focus, announceForAccessibility: native.announce,
      isReduceMotionEnabled: async () => true, addEventListener: () => ({ remove() {} }) },
    InteractionManager: { runAfterInteractions: (fn: () => void) => { native.interactions.push(fn); return { cancel() {} }; } },
    findNodeHandle: (view: any) => view === null ? null : 42,
  };
});
vi.mock('react-native-safe-area-context', () => ({ useSafeAreaInsets: () => ({ top: 44, bottom: 24, left: 0, right: 0 }) }));
vi.mock('../features/announcements/feature', () => ({ NativeAnnouncementsFeature: 'manual-announcements', nativeAnnouncementsEnabled: () => true }));
vi.mock('../features/announcements/announcements-button', () => ({ AnnouncementsButton: 'announcements-button' }));
vi.mock('../features/auth', () => ({ useNativeAuth: () => ({}) }));
vi.mock('../features/notification-education/education-video', () => ({ EducationVideo: 'video' }));
vi.mock('../../modules/pinpop-share-ingestion', () => ({ getOnboardingSheetConfigurationView: () => null }));
vi.mock('../components/ui', async () => ({
  Text: (await import('../components/ui/text')).Text,
  PillAction: (props: any) => createElement('pressable', { ...props, children: props.label }),
}));
import { announcementTestRuntime as renderer } from '../features/announcements/announcement-test-runtime';
import { elements, renderedText, type TestElement } from '../features/auth/place-images-lifecycle-test-support';
import { AnnouncementConfirmationStore, ANNOUNCEMENT_CONFIRMATIONS_KEY } from '../features/announcements/confirmation-store';
import { createAutomaticAnnouncementSession, type AutomaticAnnouncementSession } from '../features/announcements/automatic-session';
import { mountNotificationEducationStorage } from '../features/notification-education/platform';
import { createNotificationEducationStore, NOTIFICATION_EDUCATION_KEY } from '../features/notification-education/education-store';
import * as educationPresentation from '../features/notification-education/notification-education';
import { NativeSupportRequester } from '../features/auth/support-request';
import { NativeEntryAnnouncements, type NativeEntryAnnouncementsProps } from './native-entry-announcements';
import { createAnnouncementEntryCoordinator } from './announcement-entry-coordinator';
import { routeNativeAuthReturn, INITIAL_POST_LOGIN_TUTORIAL_ROUTING_STATE } from './post-login-tutorial-routing';
import { acceptNotificationEducationLogin } from './post-login-notification-education';
import { publicationKey } from '../features/announcements/publication';

const assetRequire = createRequire(import.meta.url);
const previousPng = assetRequire.extensions['.png'];
const previousTsx = assetRequire.extensions['.tsx'];
const svgPath = assetRequire.resolve('react-native-svg');
const previousSvg = assetRequire.cache[svgPath];
assetRequire.extensions['.png'] = (module: any, path: string) => { module.exports = { uri: path }; };
assetRequire.cache[svgPath] = { exports: { SvgXml: (props: any) => createElement('vector', props) } } as any;
assetRequire.extensions['.tsx'] = () => { throw new Error('Unexpected uncached Native CJS component'); };
const educationPath = assetRequire.resolve('../features/notification-education/notification-education.tsx');
const previousEducation = assetRequire.cache[educationPath];
assetRequire.cache[educationPath] = { exports: educationPresentation } as any;
const date = '2026-10-29T00:00:00.000Z';
const notices = [3, 2, 1].map(n => ({ id: `72000000-0000-4000-8000-${String(n).padStart(12, '0')}`,
  title: `새로운 소식 ${n}`, category: 'UPDATE', pinned: false, publishedAt: date, updatedAt: date }));
const servers: Server[] = [], sessions: AutomaticAnnouncementSession[] = [], stops: (() => void)[] = [];
const flush = async () => { for (let n = 0; n < 12; n++) await new Promise<void>(resolve => setImmediate(resolve)); };
const node = (tree: unknown, id: string) => elements(tree, n => n.props.testID === id)[0]!;
const modal = (tree: unknown) => elements(tree, n => n.type === 'modal' && elements(n, c => c.props.testID === 'notification-education-modal').length > 0)[0]!;
const action = (tree: unknown, label: string) => elements(tree, n => n.type === 'pressable' && n.props.accessibilityLabel === label)[0]!;
async function fixture(options: { marker?: string | null; supported?: boolean; count?: number; journal?: string | null; deferHistory?: boolean; deferFirstDetail?: boolean } = {}) {
  const disk = new Map<string, string>();
  if (options.marker) disk.set(NOTIFICATION_EDUCATION_KEY, options.marker);
  if (options.journal) disk.set(ANNOUNCEMENT_CONFIRMATIONS_KEY, options.journal);
  let resolveHistory!: (value: string | null) => void;
  const historyRead = options.deferHistory ? new Promise<string | null>(resolve => { resolveHistory = resolve; }) : null;
  const storage = { getItem: vi.fn(async (key: string) => key === NOTIFICATION_EDUCATION_KEY && historyRead ? historyRead : disk.get(key) ?? null),
    setItem: vi.fn(async (key: string, value: string) => { disk.set(key, value); }) };
  const education = createNotificationEducationStore(storage); void education.initialize();
  const store = new AnnouncementConfirmationStore(storage);
  const session = createAutomaticAnnouncementSession(store); sessions.push(session);
  stops.push(session.mountStorage(), mountNotificationEducationStorage(education));
  const http: { url: string; authorization?: string; cookie?: string; method?: string }[] = [];
  const items = Array.from({ length: options.count ?? 3 }, (_, index) => ({ ...notices[0]!, id: `72000000-0000-4000-8000-${String((options.count ?? 3) - index).padStart(12, '0')}`, title: `새로운 소식 ${(options.count ?? 3) - index}` }));
  let detailMode: 'ok' | 'error' | 'not-found' | 'mismatch' = 'ok';
  const pendingFirstDetails: any[] = [];
  let firstWithdrawn = false;
  const notFound = (response: any) => {
    if (response.destroyed) return;
    response.statusCode = 404; response.end(JSON.stringify({ schemaVersion: 1, code: 'NOT_FOUND', field: null }));
  };
  const server = createServer((request, response) => {
    http.push({ url: request.url!, method: request.method, authorization: request.headers.authorization, cookie: request.headers.cookie });
    response.setHeader('Content-Type', 'application/json'); response.setHeader('Cache-Control', 'no-store'); response.setHeader('Referrer-Policy', 'no-referrer');
    if (request.url?.startsWith('/api/v1/announcements?')) response.end(JSON.stringify({ schemaVersion: 1, items, nextCursor: null }));
    else {
      if (options.deferFirstDetail && request.url?.endsWith(items[0]!.id)) {
        if (firstWithdrawn) notFound(response); else pendingFirstDetails.push(response);
        return;
      }
      if (detailMode === 'error') { response.end(JSON.stringify({ schemaVersion: 9 })); return; }
      const item = detailMode === 'not-found' ? undefined : items.find(n => request.url?.endsWith(n.id));
      if (!item) { response.statusCode = 404; response.end(JSON.stringify({ schemaVersion: 1, code: 'NOT_FOUND', field: null })); }
      else response.end(JSON.stringify({ schemaVersion: 1, ...item, ...(detailMode === 'mismatch' ? { publishedAt: '2026-10-30T00:00:00.000Z' } : {}), body: '읽기 좋은 공지 본문입니다.\n\n새로운 기능을 확인해 보세요.' }));
    }
  });
  await new Promise<void>((resolve, reject) => { server.once('error', reject); server.listen(0, '127.0.0.1', resolve); }); servers.push(server);
  const origin = `http://127.0.0.1:${(server.address() as { port: number }).port}`;
  const requester = new NativeSupportRequester({ apiOrigin: origin, fetch });
  let owner = 7;
  let props: NativeEntryAnnouncementsProps = { session, entries: createAnnouncementEntryCoordinator(), acceptedLogin: 0,
    available: true, ownsOwner: () => owner === props.education.owner, returnFocusRef: { current: {} as any },
    port: { request: async (request, signal) => {
      const response = await requester.request(null, request, signal);
      return response.kind === 'auth' ? { kind: 'auth-required' } : response;
    } }, onVisibilityChange: vi.fn(), flowKey: 'first-login',
    education: { store: education, owner, signedOut: false, authenticated: true, sessionReady: true,
      supported: options.supported ?? true, mapAvailable: true, returnFocusRef: { current: {} as any },
      registration: { status: 'not-determined', deviceRegistrationId: null, bindingReady: true, enable: vi.fn(), disable: vi.fn() },
      permissions: { readPushPermission: vi.fn(async () => 'authorized' as const), openSettings: vi.fn(async () => {}) } } };
  let readAvailability: (() => boolean) | null = null;
  let renderOverlay: (() => any) | null = null;
  const renderRoot = () => createElement(Fragment, null,
    createElement(NativeEntryAnnouncements, { ...props, available: props.available && (readAvailability?.() ?? true) }), renderOverlay?.());
  const render = (patch: Partial<NativeEntryAnnouncementsProps> = {}) => {
    props = { ...props, ...patch };
    let tree = renderer.render(renderRoot);
    const measurement = node(tree, 'notification-education-measurement');
    if (measurement) {
      const measurable = elements(measurement, n => typeof n.props.onLayout === 'function')[0];
      measurable?.props.onLayout({ nativeEvent: { layout: { height: 500 } } });
      tree = renderer.render(renderRoot);
    }
    return tree;
  };
  const accepted = () => {
    const decision = routeNativeAuthReturn(INITIAL_POST_LOGIN_TUTORIAL_ROUTING_STATE, { target: 'map', presentationGeneration: null });
    expect(acceptNotificationEducationLogin(decision, false, education)).toBe(true);
    props = { ...props, acceptedLogin: props.acceptedLogin + 1 };
  };
  const writes = () => storage.setItem.mock.calls.filter(([key]) => key === ANNOUNCEMENT_CONFIRMATIONS_KEY);
  await flush();
  return { render, accepted, writes, session, store, education, disk, http, storage, resolveHistory,
    republishFirst() { items[0] = { ...items[0]!, publishedAt: '2026-10-30T00:00:00.000Z', title: '다음에 발행된 새 공지' }; },
    withdrawFirstDetail() { firstWithdrawn = true; pendingFirstDetails.splice(0).forEach(notFound); },
    bindMap(read: () => boolean, overlay: () => any) { readAvailability = read; renderOverlay = overlay; },
    props: () => props, detailMode: (value: typeof detailMode) => { detailMode = value; }, owner: (value: number) => { owner = value; },
    foreground(value: string) { native.state = value; native.listeners.forEach(fn => fn(value)); } };
}
afterAll(() => {
  if (previousPng) assetRequire.extensions['.png'] = previousPng; else delete assetRequire.extensions['.png'];
  if (previousTsx) assetRequire.extensions['.tsx'] = previousTsx; else delete assetRequire.extensions['.tsx'];
  if (previousSvg) assetRequire.cache[svgPath] = previousSvg; else delete assetRequire.cache[svgPath];
  if (previousEducation) assetRequire.cache[educationPath] = previousEducation; else delete assetRequire.cache[educationPath];
});
beforeEach(() => { renderer.reset(); native.platform = 'ios'; native.deferSlides = false; native.state = 'active'; native.interactions = []; native.focus.mockClear(); native.announce.mockClear(); });
afterEach(async () => { renderer.reset(); stops.splice(0).forEach(stop => stop()); sessions.splice(0).forEach(session => session.dispose());
  await Promise.all(servers.splice(0).map(server => new Promise<void>(resolve => { server.closeAllConnections(); server.close(() => resolve()); }))); });

describe('production root + education + carousel + journal + public loopback wire', () => {
  it('keeps visible pager aligned and confirms the whole remaining batch when a preceding prefetched publication is withdrawn', async () => {
    const f = await fixture({ marker: 'consumed', count: 4, deferFirstDetail: true });
    let tree = f.render();
    await vi.waitFor(() => expect(f.http.some(request => request.url.endsWith('000000000004'))).toBe(true));
    tree = f.render();
    node(tree, 'announcement-carousel').props.onAccessibilityAction({ nativeEvent: { actionName: 'increment' } });
    tree = f.render();
    await vi.waitFor(() => expect(f.session.controller.currentDetail()?.id.endsWith('000000000003')).toBe(true));
    tree = f.render();
    const selected = f.session.controller.snapshot().items[1]!;
    const scroll = vi.spyOn(node(tree, 'announcement-carousel').props.ref.current, 'scrollToOffset');
    scroll.mockClear();
    f.withdrawFirstDetail();
    await vi.waitFor(() => expect(f.session.controller.snapshot().items).toHaveLength(3));
    tree = f.render();
    expect(f.session.controller.snapshot().index).toBe(0);
    expect(f.session.controller.snapshot().items[0]).toEqual(selected);
    expect(scroll).toHaveBeenLastCalledWith({ offset: 0, animated: false });
    expect(node(tree, 'announcement-carousel').props.accessibilityValue.now).toBe(1);
    expect(renderedText(node(tree, 'announcement-title'))).toBe(selected.title);
    expect(f.writes()).toHaveLength(0);
    const batch = f.session.controller.snapshot().items.map(({ id, publishedAt }) => ({ id, publishedAt }));
    node(tree, 'announcement-confirm').props.onPress(); await flush(); f.render();
    expect(f.writes()).toHaveLength(1);
    expect(JSON.parse(f.writes()[0]![1]).confirmed).toEqual(expect.arrayContaining(batch));
    expect(JSON.parse(f.writes()[0]![1]).confirmed).toHaveLength(batch.length);
    expect(f.session.controller.snapshot().phase).toBe('closed');
  });
  it.each([false, true])('orders first login and history (deferred=%s), waits for actual dismiss, confirms all, does not reopen after restart, and leaves later publication unread', async deferHistory => {
    const f = await fixture({ deferHistory });
    f.accepted(); let tree = f.render();
    expect(f.http).toHaveLength(0);
    if (deferHistory) { f.resolveHistory(null); await flush(); tree = f.render(); }
    expect(modal(tree).props.visible).toBe(true);
    expect(renderedText(modal(tree))).toContain('더 빠르게 저장해보세요');
    modal(tree).props.onRequestClose(); tree = f.render();
    modal(tree).props.onDismiss(); tree = f.render(); await flush(); tree = f.render();
    expect(renderedText(modal(tree))).toContain('바로 알려드릴게요');
    action(tree, '알림 켜기').props.onPress(); tree = f.render();
    expect(f.education.getSnapshot().marker).toBe('pending');
    expect(modal(tree).props.visible).toBe(true); expect(f.http).toHaveLength(0);
    const education = { ...f.props().education, registration: { ...f.props().education.registration, status: 'enabled' as const } };
    tree = f.render({ education }); await flush(); tree = f.render();
    expect(modal(tree).props.visible).toBe(false); expect(f.http).toHaveLength(0);
    expect(f.education.getSnapshot().marker).toBe('consumed');
    modal(tree).props.onDismiss(); tree = f.render(); await flush(); tree = f.render();
    expect(node(tree, 'announcement-modal')).toBeTruthy(); expect(f.session.controller.snapshot().items).toHaveLength(3);
    expect(f.http.every(request => request.method === 'GET' && request.authorization === undefined && request.cookie === undefined)).toBe(true);
    expect(f.http[0]!.url).toBe('/api/v1/announcements?pageSize=20');
    const carousel = node(tree, 'announcement-carousel'); carousel.props.onAccessibilityAction({ nativeEvent: { actionName: 'increment' } });
    tree = f.render(); await flush(); tree = f.render(); expect(f.writes()).toHaveLength(0);
    const batch = f.session.controller.snapshot().items;
    node(tree, 'announcement-confirm').props.onPress(); await flush(); tree = f.render();
    expect(f.writes()).toHaveLength(1); expect(batch.every(item => f.store.has(item))).toBe(true);
    expect(f.session.controller.snapshot()).toMatchObject({ phase: 'closed', visible: false, items: [] });
    const oldHTTP = f.http.length;
    f.foreground('background'); f.render(); f.foreground('active'); f.render(); await flush();
    expect(f.http).toHaveLength(oldHTTP); expect(f.writes()).toHaveLength(1);
    f.accepted(); tree = f.render(); await flush(); tree = f.render();
    expect(f.session.controller.snapshot()).toMatchObject({ phase: 'closed', visible: false });
    renderer.reset(); f.session.dispose();
    const restartStore = new AnnouncementConfirmationStore(f.storage);
    const restart = createAutomaticAnnouncementSession(restartStore); sessions.push(restart);
    tree = f.render({ session: restart, entries: createAnnouncementEntryCoordinator(), acceptedLogin: 0 }); await flush(); tree = f.render();
    expect(restart.controller.snapshot()).toMatchObject({ phase: 'closed', visible: false });
    expect(batch.every(item => restartStore.has(item))).toBe(true);
    f.republishFirst(); f.accepted(); tree = f.render(); await flush(); tree = f.render();
    expect(restart.controller.snapshot().items).toHaveLength(1);
    expect(restartStore.has(restart.controller.snapshot().items[0]!)).toBe(false);
    node(tree, 'announcement-close').props.onPress(); f.render();
    expect(f.writes()).toHaveLength(1);
    expect(f.props().education.registration.enable).toHaveBeenCalledOnce();
  });
  it('restores first-install education before checking an empty announcement list', async () => {
    const f = await fixture({ count: 0 });
    const education = f.props().education;
    let tree = f.render({ available: false, education: { ...education, mapAvailable: false } });
    expect(modal(tree)?.props.visible).not.toBe(true);
    expect(f.education.getSnapshot().marker).toBe('unseen');
    expect(f.http).toHaveLength(0);

    tree = f.render({ available: true, education });
    expect(modal(tree).props.visible).toBe(true);
    expect(f.education.getSnapshot().marker).toBe('pending');
    modal(tree).props.onRequestClose();
    tree = f.render();
    modal(tree).props.onDismiss();
    tree = f.render();
    expect(renderedText(modal(tree))).toContain('바로 알려드릴게요');
    modal(tree).props.onRequestClose();
    tree = f.render();
    expect(f.education.getSnapshot().marker).toBe('consumed');
    expect(f.http).toHaveLength(0);
    modal(tree).props.onDismiss();
    f.render();
    await vi.waitFor(() => {
      expect(f.http).toHaveLength(1);
      expect(f.session.controller.snapshot()).toMatchObject({ phase: 'closed', visible: false, items: [] });
    });
    tree = f.render();
    expect(f.http[0]).toMatchObject({ url: '/api/v1/announcements?pageSize=20', method: 'GET' });
    expect(node(tree, 'announcement-modal')).toBeUndefined();
    expect(f.writes()).toHaveLength(0);
  });
  it.each([false, true])('lets unsupported education yield without consuming its marker (supported=%s)', async supported => {
    const f = await fixture({ marker: supported ? 'consumed' : 'pending', supported });
    f.render(); await vi.waitFor(() => expect(f.session.controller.currentDetail()).not.toBeNull()); const tree = f.render();
    expect(node(tree, 'announcement-confirm').props.disabled).toBe(false);
    expect(f.props().education.registration.enable).not.toHaveBeenCalled();
    expect(f.props().education.permissions.readPushPermission).not.toHaveBeenCalled();
    expect(f.education.getSnapshot().marker).toBe(supported ? 'consumed' : 'pending');
  });
  it('blocks pending/unreadable history and all higher-priority interruptions, then resumes the same selection', async () => {
    const f = await fixture({ marker: 'consumed' });
    let tree = f.render({ available: false }); await flush(); expect(f.http).toHaveLength(0);
    tree = f.render({ available: true }); await flush(); tree = f.render();
    node(tree, 'announcement-carousel').props.onAccessibilityAction({ nativeEvent: { actionName: 'increment' } });
    tree = f.render(); const selected = f.session.controller.snapshot().items[1];
    for (const priority of ['priority work', 'closing transition']) {
      f.render({ available: false }); expect(f.session.controller.snapshot().visible, priority).toBe(false);
      tree = f.render({ available: true }); await flush(); tree = f.render();
      expect(f.session.controller.snapshot().items[f.session.controller.snapshot().index]).toBe(selected);
    }
    const captured = node(tree, 'announcement-confirm');
    f.foreground('background'); captured.props.onPress(); expect(f.writes()).toHaveLength(0);
    f.render(); f.foreground('active'); tree = f.render(); await flush(); tree = f.render();
    expect(f.session.controller.snapshot().index).toBe(1);
    const focusCount = native.focus.mock.calls.length;
    f.owner(9); captured.props.onPress(); expect(f.writes()).toHaveLength(0);
    f.render({ education: { ...f.props().education, owner: 9 } });
    native.interactions.splice(0).forEach(task => task()); expect(native.focus).toHaveBeenCalledTimes(focusCount);
  });
  it('blocks malformed education and journal reads, then recovers on a real foreground event without acknowledging', async () => {
    const f = await fixture({ marker: 'broken', journal: '{bad' });
    f.accepted(); f.render(); await flush(); f.render(); expect(f.http).toHaveLength(0);
    f.disk.set(NOTIFICATION_EDUCATION_KEY, 'consumed');
    f.disk.set(ANNOUNCEMENT_CONFIRMATIONS_KEY, JSON.stringify({ schemaVersion: 1, confirmed: [] }));
    f.foreground('background'); f.render(); f.foreground('active'); f.render();
    await vi.waitFor(() => { f.render(); expect(f.session.controller.currentDetail()).not.toBeNull(); });
    expect(f.writes()).toHaveLength(0); expect(f.session.controller.snapshot().items).toHaveLength(3);
  });
  it('keeps old callbacks and an accepted late installation write from advancing a new owner', async () => {
    const f = await fixture({ marker: 'consumed' });
    f.render(); await vi.waitFor(() => expect(f.session.controller.currentDetail()).not.toBeNull());
    let tree = f.render(); const oldConfirm = node(tree, 'announcement-confirm'), oldClose = node(tree, 'announcement-close');
    let finish!: () => void;
    f.storage.setItem.mockImplementationOnce(async (key, value) => {
      await new Promise<void>(resolve => { finish = resolve; }); f.disk.set(key, value);
    });
    oldConfirm.props.onPress(); await flush(); tree = f.render();
    expect(node(tree, 'announcement-confirm').props.accessibilityState.busy).toBe(true);
    f.owner(9); tree = f.render({ education: { ...f.props().education, owner: 9 } });
    await vi.waitFor(() => expect(f.session.controller.currentDetail()).not.toBeNull()); tree = f.render();
    const nextItems = f.session.controller.snapshot().items;
    oldConfirm.props.onPress(); oldClose.props.onPress();
    finish(); await flush(); tree = f.render();
    expect(f.session.controller.snapshot().items).toBe(nextItems);
    expect(f.session.controller.snapshot().index).toBe(0);
    expect(f.store.snapshot().confirmed).toHaveLength(3);
    expect(f.writes()).toHaveLength(1);
    f.owner(10); f.render({ education: { ...f.props().education, owner: 10, signedOut: true, authenticated: false } });
    expect(f.session.controller.snapshot().visible).toBe(false); expect(f.store.snapshot().confirmed).toHaveLength(3);
  });
  it.each(['back', 'escape'] as const)('closes on %s without confirmation and never reopens on foreground', async method => {
    const f = await fixture({ marker: 'consumed' }); f.render();
    await vi.waitFor(() => expect(f.session.controller.currentDetail()).not.toBeNull()); const tree = f.render();
    if (method === 'back') elements(tree, n => n.type === 'modal' && elements(n, c => c.props.testID === 'announcement-modal').length > 0)[0]!.props.onRequestClose();
    else node(tree, 'announcement-modal').props.onAccessibilityEscape();
    f.render(); const requests = f.http.length; f.foreground('background'); f.render(); f.foreground('active'); f.render(); await flush();
    expect(f.http).toHaveLength(requests); expect(f.writes()).toHaveLength(0);
    expect(f.session.controller.snapshot().phase).toBe('closed');
  });
  it.each([1, 8, 500])('uses bounded passive indicators and full adjustable count for %s items', async count => {
    // Large catalogs are W1's wire/pagination responsibility; here the production
    // component consumes its full N while rendering a bounded body neighborhood.
    const f = await fixture({ marker: 'consumed', count: Math.min(count, 8) }); f.render();
    await vi.waitFor(() => expect(f.session.controller.currentDetail()).not.toBeNull());
    if (count === 500) {
      const snapshot = f.session.controller.snapshot();
      // Keep valid publication metadata; the visual assertion does not dispatch a new catalog.
      const items = Array.from({ length: 500 }, (_, index) => ({ ...snapshot.items[0]!, id: `73000000-0000-4000-8000-${String(500-index).padStart(12, '0')}` }));
      const { AnnouncementCarousel } = await import('../features/announcements/announcement-carousel');
      renderer.reset();
      const tree = renderer.render(() => createElement(AnnouncementCarousel, { snapshot: { ...snapshot, items, index: 250 }, visible: true, reducedMotion: true,
        canAct: () => true, onSelect: vi.fn(), onConfirm: vi.fn(), onClose: vi.fn(), onRetry: vi.fn(), onModalDismissed: vi.fn() }));
      expect(node(tree, 'announcement-carousel').props.accessibilityValue).toEqual({ min: 1, max: 500, now: 251 });
      expect(elements(tree, n => /^announcement-indicator-/.test(n.props.testID ?? ''))).toHaveLength(7);
    } else {
      const tree = f.render(); const pager = node(tree, 'announcement-carousel');
      expect(pager.props.scrollEnabled).toBe(count > 1);
      expect(Boolean(node(tree, 'announcement-indicators'))).toBe(count > 1);
      if (count > 1) expect(node(tree, 'announcement-indicators').props).toMatchObject({ pointerEvents: 'none', accessibilityElementsHidden: true });
      expect(elements(tree, n => n.type === 'pressable' && /^announcement-indicator-/.test(n.props.testID ?? ''))).toHaveLength(0);
    }
    expect(f.writes()).toHaveLength(0);
  });

  it('disables confirmation on body failure and stays on the same notice after a rejected journal write', async () => {
    const f = await fixture({ marker: 'consumed' }); f.detailMode('error'); f.render();
    await vi.waitFor(() => expect(Object.keys(f.session.controller.snapshot().contentErrors).length).toBeGreaterThan(0));
    let tree = f.render(); expect(node(tree, 'announcement-confirm').props.disabled).toBe(true);
    node(tree, 'announcement-confirm').props.onPress(); expect(f.writes()).toHaveLength(0);
    f.detailMode('ok'); action(tree, '공지 내용 다시 불러오기').props.onPress();
    await vi.waitFor(() => expect(f.session.controller.currentDetail()).not.toBeNull()); tree = f.render();
    const selected = f.session.controller.snapshot().items[0];
    f.storage.setItem.mockRejectedValueOnce(new Error('storage full'));
    node(tree, 'announcement-confirm').props.onPress(); await flush(); tree = f.render();
    expect(renderedText(tree)).toContain('확인 기록을 저장하지 못했어요');
    expect(f.session.controller.snapshot().items[0]).toBe(selected);
    expect(f.store.snapshot().confirmed).toHaveLength(0);
    node(tree, 'announcement-confirm').props.onPress(); await flush(); tree = f.render();
    expect(f.store.has(selected!)).toBe(true); expect(f.store.snapshot().confirmed).toHaveLength(3); expect(f.session.controller.snapshot().phase).toBe('closed');
  });
  it.each(['not-found', 'mismatch'] as const)('never confirms a %s detail through the production UI', async mode => {
    const f = await fixture({ marker: 'consumed' }); f.detailMode(mode); f.render();
    await vi.waitFor(() => expect(f.session.controller.snapshot().phase).toBe('closed')); f.render();
    expect(f.writes()).toHaveLength(0); expect(f.store.snapshot().confirmed).toHaveLength(0);
  });
  it('fences detached UI callbacks, discards on real unmount and admits a new first login after cold entry use', async () => {
    const f = await fixture({ marker: 'consumed' }); f.render();
    await vi.waitFor(() => expect(f.session.controller.currentDetail()).not.toBeNull());
    const tree = f.render(), old = node(tree, 'announcement-confirm');
    renderer.reset(); await flush(); old.props.onPress();
    expect(f.writes()).toHaveLength(0); expect(f.session.controller.snapshot().phase).toBe('closed');
    const before = f.http.length; f.render(); await flush(); f.render(); expect(f.http).toHaveLength(before);
    f.accepted(); f.render(); await vi.waitFor(() => expect(f.session.controller.currentDetail()).not.toBeNull());
    expect(f.session.controller.snapshot().visible).toBe(true); expect(f.writes()).toHaveLength(0);
  });

});

it.each(['open', 'closing'] as const)('education focus restore does not steal focus from a %s automatic modal', async phase => {
  const f = await fixture(); f.accepted(); let tree = f.render();
  modal(tree).props.onRequestClose(); tree = f.render(); modal(tree).props.onDismiss(); tree = f.render(); await flush(); tree = f.render();
  action(tree, '알림 켜기').props.onPress(); tree = f.render();
  tree = f.render({ education: { ...f.props().education, registration: { ...f.props().education.registration, status: 'enabled' as const } } });
  await flush(); tree = f.render(); modal(tree).props.onDismiss(); tree = f.render();
  await vi.waitFor(() => expect(f.session.controller.currentDetail()).not.toBeNull()); tree = f.render();
  const announcementModal = elements(tree, n => n.type === 'modal' && elements(n, c => c.props.testID === 'announcement-modal').length > 0)[0]!;
  expect(announcementModal.props.visible).toBe(true); announcementModal.props.onShow();
  const focusCallsAfterAnnouncementShow = native.focus.mock.calls.length;
  expect(focusCallsAfterAnnouncementShow).toBeGreaterThan(0);
  expect(native.interactions.length).toBeGreaterThan(0);
  if (phase === 'closing') { node(tree, 'announcement-close').props.onPress(); tree = f.render(); }
  native.interactions.splice(0).forEach(task => task());
  expect(native.focus.mock.calls.length).toBe(focusCallsAfterAnnouncementShow);
  if (phase === 'closing') {
    announcementModal.props.onDismiss(); native.interactions.splice(0).forEach(task => task());
    expect(native.focus.mock.calls.length).toBe(focusCallsAfterAnnouncementShow + 1);
  }
});
it('a coalesced first accepted login retries unreadable announcement storage without another snapshot', async () => {
  const f = await fixture({ marker: 'consumed', journal: '{bad' });
  f.render(); await flush(); f.render();
  expect(f.store.snapshot().phase).toBe('read-error');
  const entry = f.session.currentContext().entry;
  const before = f.storage.getItem.mock.calls.filter(([key]) => key === ANNOUNCEMENT_CONFIRMATIONS_KEY).length;
  f.disk.set(ANNOUNCEMENT_CONFIRMATIONS_KEY, JSON.stringify({ schemaVersion: 1, confirmed: [] }));
  f.accepted(); f.render(); await flush(); f.render();
  expect(f.session.currentContext().entry).toBe(entry);
  expect(f.storage.getItem.mock.calls.filter(([key]) => key === ANNOUNCEMENT_CONFIRMATIONS_KEY).length).toBe(before + 1);
  expect(f.store.snapshot().phase).toBe('ready');
});

it('retries a login received across a real Primary unmount without reviving the abandoned entry', async () => {
  const f = await fixture({ marker: 'consumed', journal: '{bad' }); f.render(); await flush(); f.render();
  const abandoned = f.session.currentContext().entry;
  renderer.reset(); await flush();
  f.disk.set(ANNOUNCEMENT_CONFIRMATIONS_KEY, JSON.stringify({ schemaVersion: 1, confirmed: [] }));
  f.accepted(); f.render();
  await vi.waitFor(() => { f.render(); expect(f.session.controller.currentDetail()).not.toBeNull(); });
  expect(f.session.currentContext().entry).not.toBe(abandoned); expect(f.writes()).toHaveLength(0);
});

it('focuses a delayed virtualized selection on layout only once and ignores the old owner onShow', async () => {
  const f = await fixture({ marker: 'consumed' }); f.render();
  await vi.waitFor(() => expect(f.session.controller.currentDetail()).not.toBeNull()); let tree = f.render();
  const popup = () => elements(tree, n => n.type === 'modal' && elements(n, c => c.props.testID === 'announcement-modal').length > 0)[0]!;
  const oldPopup = popup(); oldPopup.props.onShow(); const previous = native.focus.mock.calls.length;
  const headingRef = elements(tree, n => n.props.accessibilityRole === 'header')[0]!.props.ref;
  native.deferSlides = true; headingRef.current = null;
  node(tree, 'announcement-carousel').props.onAccessibilityAction({ nativeEvent: { actionName: 'increment' } });
  tree = f.render(); await flush(); tree = f.render(); expect(native.focus).toHaveBeenCalledTimes(previous);
  native.deferSlides = false; tree = f.render();
  const selectedHeading = elements(tree, n => n.props.accessibilityRole === 'header' && n.props.ref)[0]!;
  selectedHeading.props.onLayout({ nativeEvent: { layout: { width: 270, height: 30 } } });
  selectedHeading.props.onLayout({ nativeEvent: { layout: { width: 270, height: 30 } } });
  expect(native.focus).toHaveBeenCalledTimes(previous + 1);
  f.owner(9); tree = f.render({ education: { ...f.props().education, owner: 9 } });
  await vi.waitFor(() => expect(f.session.controller.currentDetail()).not.toBeNull()); tree = f.render();
  const beforeNewShow = native.focus.mock.calls.length;
  oldPopup.props.onShow(); expect(native.focus).toHaveBeenCalledTimes(beforeNewShow);
  popup().props.onShow(); expect(native.focus).toHaveBeenCalledTimes(beforeNewShow + 1);
});

it('reads the selected title, category, publication date, body and position in order after paging', async () => {
  const f = await fixture({ marker: 'consumed' }); f.render();
  await vi.waitFor(() => expect(f.session.controller.currentDetail()).not.toBeNull()); let tree = f.render();
  for (let index = 0; index < 2; index++) {
    if (index) { node(tree, 'announcement-carousel').props.onAccessibilityAction({ nativeEvent: { actionName: 'increment' } });
      tree = f.render(); await vi.waitFor(() => expect(f.session.controller.currentDetail()).not.toBeNull()); tree = f.render(); }
    const current = f.session.controller.snapshot().items[index]!;
    const heading = elements(tree, n => n.props.accessibilityRole === 'header' && n.props.ref)[0]!;
    expect(heading.props.accessibilityLabel).toBe(`${current.title}. 업데이트. 발행일 2026-10-29.`);
    expect(node(tree, 'announcement-metadata').props).toMatchObject({ accessibilityElementsHidden: true, importantForAccessibility: 'no-hide-descendants' });
    expect(node(tree, 'announcement-body').props.accessibilityLabel).toMatch(new RegExp(`공지 ${index + 1}, 총 3개$`));
    expect(f.writes()).toHaveLength(0);
  }
});
it.each(['back', 'confirm-last'] as const)('restores Android focus after %s without expecting an iOS onDismiss callback', async close => {
  native.platform = 'android';
  const f = await fixture({ marker: 'pending', supported: false, count: 1 }); f.render();
  await vi.waitFor(() => expect(f.session.controller.currentDetail()).not.toBeNull()); let tree = f.render();
  const popup = elements(tree, n => n.type === 'modal' && elements(n, c => c.props.testID === 'announcement-modal').length > 0)[0]!;
  popup.props.onShow(); const count = native.focus.mock.calls.length; expect(count).toBeGreaterThan(0);
  if (close === 'back') popup.props.onRequestClose(); else node(tree, 'announcement-confirm').props.onPress();
  await flush(); tree = f.render();
  // Android never calls Modal.onDismiss. Committed removal schedules guarded focus.
  expect(f.session.isPresentationBusy()).toBe(false);
  native.interactions.splice(0).forEach(task => task());
  expect(native.focus).toHaveBeenCalledTimes(count + 1);
  expect(f.writes()).toHaveLength(close === 'back' ? 0 : 1);
  expect(f.education.getSnapshot().marker).toBe('pending');
  expect(f.props().education.registration.enable).not.toHaveBeenCalled();
});

it('remounts every onboarding replay when announcements are disabled', async () => {
  const f = await fixture(); f.accepted(); let tree = f.render({ session: null });
  modal(tree).props.onRequestClose(); tree = f.render(); modal(tree).props.onDismiss(); tree = f.render(); await flush(); tree = f.render();
  modal(tree).props.onRequestClose(); tree = f.render(); modal(tree).props.onDismiss(); tree = f.render();
  expect(f.education.getSnapshot().marker).toBe('consumed');
  for (const flowKey of ['replay-1', 'replay-2']) {
    const replay = createNotificationEducationStore({ getItem: async () => 'pending', setItem: async () => {} }); await replay.initialize();
    tree = f.render({ flowKey, education: { ...f.props().education, store: replay } });
    expect(modal(tree).props.visible).toBe(true); expect(renderedText(modal(tree))).toContain('더 빠르게 저장해보세요');
    modal(tree).props.onRequestClose(); tree = f.render(); modal(tree).props.onDismiss(); tree = f.render(); await flush(); tree = f.render();
    modal(tree).props.onRequestClose(); tree = f.render(); modal(tree).props.onDismiss(); tree = f.render();
    expect(replay.getSnapshot().marker).toBe('consumed');
  }
  expect(f.http).toHaveLength(0); expect(f.writes()).toHaveLength(0);
});

it('waits for the actual App map observer, retains an existing map modal through iOS dismiss, then uses the loopback API', async () => {
  const appText = (require('node:fs') as { readFileSync(path: string, encoding: string): string }).readFileSync('frontend/apps/native/App.tsx', 'utf8');
  const app = ts.createSourceFile('App.tsx', appText, ts.ScriptTarget.Latest, true, ts.ScriptKind.TSX);
  const initializer = (name: string) => {
    let expression = ''; const visit = (node: ts.Node) => { if (ts.isVariableDeclaration(node) && node.name.getText() === name && node.initializer) expression = node.initializer.getText(); ts.forEachChild(node, visit); }; visit(app); return expression;
  };
  const f = await fixture({ marker: 'consumed' });
  let owner = 7, map: { owner: number; busy: boolean } | null = null, mapVisible = true;
  const context = { current: { owner, mounted: true, currentOwner: () => owner } };
  const observe = new Function('useMemo', 'auth', 'communicationContext', 'setMapPresentation',
    ts.transpileModule('return ' + initializer('mapPresentationObserver') + ';', { compilerOptions: { target: ts.ScriptTarget.ES2022 } }).outputText)(
      (factory: () => unknown) => factory(), { notificationPrincipalEpoch: 7 }, context,
      (update: (previous: typeof map) => typeof map) => { map = update(map); renderer.dirty = true; });
  const isReady = new Function('mapPresentation', 'auth', 'return (' + initializer('automaticMapReady') + ');');
  const MapDialog = () => {
    const presentation = useMapModalPresentation(mapVisible, observe);
    return createElement('map-dialog', { visible: mapVisible, ...presentation });
  };
  f.bindMap(() => isReady(map, { notificationPrincipalEpoch: 7 }), () => createElement(MapDialog));
  let tree = f.render(); await flush(); tree = f.render();
  expect(f.http).toHaveLength(0); expect(f.session.controller.snapshot().phase).toBe('waiting');
  expect(f.session.currentContext().available).toBe(false);
  mapVisible = false; tree = f.render(); await flush(); tree = f.render();
  expect(f.http).toHaveLength(0); // iOS's native closing resource still owns the screen.
  elements(tree, n => n.type === 'map-dialog')[0]!.props.onDismiss(); tree = f.render();
  await vi.waitFor(() => expect(f.session.controller.currentDetail()).not.toBeNull()); tree = f.render();
  expect(f.session.controller.snapshot().visible).toBe(true); expect(f.writes()).toHaveLength(0);
  const previous = map; owner = 9; context.current.owner = 9; observe(true);
  expect(map).toBe(previous); // The stale owner cannot replace a current map observation.
});
