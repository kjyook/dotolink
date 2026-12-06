// Test-only transport. Never imported by the application entry or product modules.
import libraryWire from '../../../../../../packages/shared/src/saved-place-card-library-list-client/neutral-wire.fixture.json';
import courseWire from '../../../../../../packages/shared/src/saved-place-course/fixtures/neutral-course-wire.json';
import detailWire from '../../auth/naver-direct-synthetic.fixture.json';
import { savedPlaceCourseWeekDates } from '@pinpop/shared/saved-place-course';
import { nativeCourseToday, nativeCourseWeekStart, nativeCourseShiftDate, NativeCourseController } from '../course-controller';
import { AuthenticatedNativeCourseScheduleRequester } from '../../auth/course-schedule-request/request';
import { AuthenticatedNativePreferenceRequester } from '../../auth/recommendation-preference-request/request';
import { AuthenticatedNativeRecommendationRequester } from '../../auth/recommendation-request/request';
import { AuthenticatedNativeSavedPlaceLibraryRequester } from '../../auth/saved-place-library-list-request';
export const syntheticToken = 'pp_at_v1.' + 'A'.repeat(43);
export const syntheticOrigin = 'https://api.pinpop.test';
const clone = <T,>(value: T): T => JSON.parse(JSON.stringify(value));
const id = (n: number) => '19500000-0000-4000-8000-' + String(n).padStart(12, '0');
export function createScheduleTransport(legacy = false) {
  const epoch = courseWire.detail.dataEpoch;
  const cafe = libraryWire.items.find(item => item.libraryCategory === 'CAFE')!;
  const items = Array.from({ length: 42 }, (_, i) => {
    const category = i < 40 ? 'CAFE' : 'FOOD', name = (i < 40 ? '카페 ' : '맛집 ') + String(i + 1).padStart(2, '0');
    return { ...clone(cafe), cardId: id(i + 1), displayName: name, category: { displayLabel: category === 'CAFE' ? '카페,디저트>카페' : '음식점>맛집', name: category === 'CAFE' ? '카페,디저트>카페' : '음식점>맛집', groupCode: null, groupName: null }, lastSavedAt: new Date(Date.UTC(2026, 9, 15, 0, 42 - i)).toISOString().replace('Z', '000Z'), libraryCategory: category, displayCategoryLabel: category === 'CAFE' ? '카페' : '맛집',
      place: { ...clone(cafe.place!), cardId: id(i + 1), placeId: id(i + 101), identityScheme: 'OWNER_PRIVATE_V1', providerCategoryRaw: category === 'CAFE' ? '카페,디저트>카페' : '음식점>맛집', category: { name: category === 'CAFE' ? '카페,디저트>카페' : '음식점>맛집', groupCode: null, groupName: null }, dataEpoch: epoch, name, mapAction: { ...cafe.place!.mapAction!, url: 'https://map.naver.com/p/search/' + encodeURIComponent(name + ' ' + cafe.place!.roadAddress) }, libraryCategory: category, displayCategoryLabel: category === 'CAFE' ? '카페' : '맛집' } };
  });
  const today = nativeCourseToday(Date.now());
  const store = { preference: legacy ? '햇살이 들고 조용한 카페를 좋아해요.' : '', recommendation: legacy ? 'EMPTY' : 'READY', owner: 1,
    course: null as any, schedules: [] as any[], requests: [] as { path: string; method: string; body?: any }[], key: 0, detailFailure: false };
  const response = (url: string, value: unknown, status = 200) => { const body = JSON.stringify(value), r = new Response(body, { status, headers: { 'Content-Type': 'application/json', 'Content-Length': String(new TextEncoder().encode(body).length), 'Cache-Control': url.includes('/recommendation') ? 'no-store' : 'private, no-store, max-age=0', Pragma: 'no-cache', 'X-Content-Type-Options': 'nosniff' } }); Object.defineProperty(r, 'url', { value: url }); return r; };
  const transport: typeof fetch = async (target, init) => {
    const u = new URL(String(target)), path = u.pathname, method = init?.method ?? 'GET', body = init?.body ? JSON.parse(String(init.body)) : undefined;
    store.requests.push({ path, method, body });
    if (path === '/api/v1/recommendation-preferences') { if (method === 'PUT') store.preference = body.preferenceText; return response(u.href, { preferenceText: store.preference }); }
    if (path.startsWith('/api/v1/recommendations/')) return response(u.href, { status: store.recommendation, scope: path.endsWith('my-places') ? 'MY_PLACES' : 'ALL_PLACES', mode: 'COURSE', ...(store.recommendation === 'READY' ? { method: 'AI' } : {}), items: store.recommendation === 'READY' ? items.slice(0, 3).map(item => ({ placeId: item.place.placeId, cardId: item.cardId, placeName: item.displayName, address: item.address.displayLabel, reason: '선택한 취향과 어울리는 카페예요.' })) : [] });
    if (path === '/api/v2/saved-place-library') {
      const category = u.searchParams.get('category') ?? 'ALL', q = u.searchParams.get('q') ?? '', cursor = u.searchParams.get('cursor');
      const filtered = items.filter(item => (category === 'ALL' || item.libraryCategory === category) && item.displayName.includes(q));
      const offset = cursor ? 20 : 0, page = filtered.slice(offset, offset + 20);
      return response(u.href, { ...clone(libraryWire), dataEpoch: epoch, query: { ...libraryWire.query, category, weekStart: nativeCourseWeekStart(today), weekEndExclusive: nativeCourseShiftDate(nativeCourseWeekStart(today), 7) },
        library: { activeTotal: items.length }, counts: { total: filtered.length, pending: filtered.length, thisWeek: 0, visited: 0 }, items: page, page: { limit: 20, nextCursor: offset + 20 < filtered.length ? 'pplq1.test.next.signature' : null } });
    }
    if (path.startsWith('/api/v2/saved-place-cards/') || path.startsWith('/api/v2/saved-place-card-details/')) {
      if (store.detailFailure) throw new Error('Synthetic network failure');
      const item = items.find(item => item.cardId === path.split('/').at(-1))!;
      const detail = clone(detailWire.detail); detail.detail.card.id = item.cardId; detail.detail.place = { ...item.place } as typeof detail.detail.place;
      return response(u.href, detail);
    }
    const detail = () => store.course && { ...store.course, linkedScheduleCount: store.schedules.length };
    if (path.endsWith('/calendar')) return response(u.href, { schemaVersion: 'saved-place-course.neutral.v2', dataEpoch: epoch, timeZone: 'Asia/Seoul', weekStart: u.searchParams.get('weekStart'), days: savedPlaceCourseWeekDates(u.searchParams.get('weekStart')!).map(date => ({ date, scheduleCount: store.schedules.filter(row => row.plannedForDate === date).length })) });
    if (method === 'GET') {
      if (path === '/api/v1/saved-place-courses') return response(u.href, { ...courseWire.courses, items: store.course ? [{ ...courseWire.courses.items[0], courseId: store.course.courseId, name: store.course.name, stopCount: store.course.stops.length, linkedScheduleCount: store.schedules.length }] : [], page: { limit: 20, nextCursor: null } });
      if (path === '/api/v1/saved-place-schedules') return response(u.href, { ...courseWire.schedules, plannedForDate: u.searchParams.get('plannedForDate'), items: store.schedules.filter(s => s.plannedForDate === u.searchParams.get('plannedForDate')).map(s => ({ ...s, course: detail() })), page: { limit: 20, nextCursor: null } });
      if (path.startsWith('/api/v1/saved-place-schedules/')) { const schedule = { ...store.schedules.find(s => s.scheduleId === path.split('/').at(-1)), course: detail() }; return response(u.href, u.searchParams.get('projection') === 'day-itinerary-v1' ? {schemaVersion: 'pinpop-day-itinerary-detail.v1', kind: 'REUSABLE', schedule, timetable: null} : schedule); }
      return response(u.href, detail());
    }
    if (path === '/api/v1/saved-place-courses') {
      store.course = { ...clone(courseWire.detail), name: body.name, stops: body.cardIds.map((cardId: string, ordinal: number) => ({ cardId, ordinal, availability: 'ACTIVE', place: { ...items.find(item => item.cardId === cardId)!.place, thumbnail: null } })), linkedScheduleCount: 0 };
      return response(u.href, courseWire.receipts[0], 201);
    }
    if (path === '/api/v1/saved-place-schedules') {
      const schedule = { ...clone(courseWire.schedule), plannedForDate: body.plannedForDate, startTime: body.startTime, course: detail() }; store.schedules.push(schedule);
      return response(u.href, courseWire.receipts[1], 201);
    }
    throw new Error('Unexpected synthetic request: ' + method + ' ' + path);
  };
  const dependencies = { apiOrigin: syntheticOrigin, fetch: transport, placeProfile: 'NAVER_V1' as const };
  const courses = new AuthenticatedNativeCourseScheduleRequester(dependencies), preference = new AuthenticatedNativePreferenceRequester(dependencies), recommendation = new AuthenticatedNativeRecommendationRequester(dependencies), library = new AuthenticatedNativeSavedPlaceLibraryRequester(dependencies);
  const controller = new NativeCourseController({ ownerGeneration: () => store.owner, principalEpoch: () => store.owner, recommendationPlaceContract: () => 'neutral-v2', now: Date.now, key: async () => id(1000 + ++store.key),
    preference: (request, signal, dispatched) => preference.request(syntheticToken, request, signal, dispatched), recommend: (request, signal) => recommendation.request(syntheticToken, request, signal),
    read: (request, signal) => courses.read(syntheticToken, request, signal), mutate: (request, signal, dispatched) => courses.mutate(syntheticToken, request, signal, dispatched),
    library: async (query, signal) => { const result = await library.requestList(syntheticToken, query, signal); return result.kind === 'auth-problem' ? { kind: 'transport', outcomeUnknown: false } : result; } });
  return { store, items, controller, transport, dependencies, dataEpoch: epoch };
}
