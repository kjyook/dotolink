import {it, expect, vi} from 'vitest';
vi.mock('../auth', async () => import('../auth/course-schedule-request/contract'));
import {NativeArchiveListController, type NativeArchiveListRuntimePort} from '../archive/archive-controller';
import {NativeCourseController, type NativeCoursePort} from '../execution-queue/course-controller';
import {AuthenticatedNativeSavedPlaceLibraryRequester} from '../auth/saved-place-library-list-request';
import {AuthenticatedNativeCourseScheduleRequester} from '../auth/course-schedule-request/request';
import {AuthenticatedNativeSavedPlaceMapPreviewRequester} from '../auth/saved-place-map-preview-request';
import {createNeutralMapPreviewRuntime} from '../map/neutral-map-preview-runtime';
import libraryWire from '../../../../../packages/shared/src/saved-place-card-library-list-client/neutral-wire.fixture.json';
import courseWire from '../../../../../packages/shared/src/saved-place-course/fixtures/neutral-course-wire.json';
import mapWire from '../../../../../packages/shared/src/saved-place-map-preview/neutral-wire.fixture.json';
const token = 'pp_at_v1.'+'A'.repeat(43), key = '50000000-0000-4000-8000-000000000001';
function response(value: unknown, status=200) {const body=JSON.stringify(value); return new Response(body, {status, headers: {'Content-Type': 'application/json', 'Content-Length': String(new TextEncoder().encode(body).byteLength), 'Cache-Control': 'private, no-store, max-age=0', Pragma: 'no-cache', 'X-Content-Type-Options': 'nosniff'}});}
it('feeds real neutral library reads into archive count/category filters and retains OTHER only in ALL', async () => {
  const fetcher = vi.fn<typeof fetch>().mockImplementation(async (target) => {const category = new URL(String(target)).searchParams.get('category') ?? 'ALL'; const items = libraryWire.items.filter(row => category==='ALL'||row.libraryCategory===category); return response({...libraryWire, query: {...libraryWire.query, category}, items, counts: {total:items.length,pending:items.filter(i=>i.executionStatus==='PENDING').length,thisWeek:items.filter(i=>i.executionStatus==='THIS_WEEK').length,visited:items.filter(i=>i.executionStatus==='VISITED').length}});});
  const requester = new AuthenticatedNativeSavedPlaceLibraryRequester({apiOrigin:'https://api.pinpop.example',fetch:fetcher as typeof fetch,placeProfile:'NAVER_V1'});
  const runtime: NativeArchiveListRuntimePort = {list: async (query, _, signal) => {const result=await requester.requestList(token,query,signal);return result.kind==='success'?result:{kind:'transport',outcomeUnknown:false};},keywords:vi.fn(),favorite:vi.fn(),remove:vi.fn(),recoverAuth:async()=>false,confirmSession:async()=>false,requestAuthHandoff:async()=>undefined,now:Date.now,createIdempotencyKey:async()=>key};
  const controller = new NativeArchiveListController(3,runtime);controller.setVisible(true);
  await vi.waitFor(()=>expect(controller.snapshot().phase).toBe('loaded'));
  expect(controller.snapshot().items.map(i=>i.libraryCategory)).toEqual(['OTHER','FOOD','CAFE']);expect(controller.snapshot().response?.counts.total).toBe(3);
  controller.setQuery({...controller.snapshot().query,primary:'CAFE'});await vi.waitFor(()=>expect(controller.snapshot().response?.query.category).toBe('CAFE'));
  expect(controller.snapshot().items.map(i=>i.libraryCategory)).toEqual(['CAFE']);expect(controller.snapshot().items[0]?.category.groupCode).toBeNull();
  expect(fetcher.mock.calls.every(([,init])=>new Headers(init?.headers).get('X-PinPop-Place-Contract')==='neutral-v2')).toBe(true);controller.dispose();
});
it('feeds neutral course/schedule/calendar and ordered library cards through the actual controller and saves its draft with neutral receipt', async () => {
  // The separately generated wire fixtures must represent the same DB generation in this flow.
  const epoch=courseWire.detail.dataEpoch;
  const courseLibraryWire={...libraryWire,dataEpoch:epoch,items:libraryWire.items.map(item=>({...item,place:{...item.place,dataEpoch:epoch}}))};
  const fetcher=vi.fn<typeof fetch>().mockImplementation(async (target,init)=>{const u=new URL(String(target));
    if (init?.method==='POST') return response(courseWire.receipts[u.pathname.includes('saved-place-schedules') ? 1 : 0],201);
    if (u.pathname==='/api/v2/saved-place-library') return response(courseLibraryWire);
    if (u.pathname.endsWith('/calendar')) return response(courseWire.calendar);
    if (u.pathname==='/api/v1/saved-place-courses') return response(courseWire.courses);
    if (u.pathname==='/api/v1/saved-place-schedules') return response(courseWire.schedules);
    if (u.pathname.startsWith('/api/v1/saved-place-schedules/')) return response(courseWire.schedule);
    return response(courseWire.detail);
  });
  const deps={apiOrigin:'https://api.pinpop.example',fetch:fetcher as typeof fetch,placeProfile:'NAVER_V1' as const};
  const requester=new AuthenticatedNativeCourseScheduleRequester(deps), library=new AuthenticatedNativeSavedPlaceLibraryRequester(deps);
  const port: NativeCoursePort={ownerGeneration:()=>3,now:()=>Date.parse(courseWire.schedule.plannedForDate+'T03:00:00Z'),key:async()=>key,
    read:(query,signal)=>requester.read(token,query,signal),mutate:(snapshot,signal,onDispatched)=>requester.mutate(token,snapshot,signal,onDispatched),
    library:async(query,signal)=>{const result=await library.requestList(token,query,signal);return result.kind==='success'?result:{kind:'transport',outcomeUnknown:false};}};
  const controller=new NativeCourseController(port);controller.setContext(3,true,true);await controller.refreshHome();
  await controller.loadCourse(courseWire.detail.courseId);await controller.loadSchedule(courseWire.schedule.scheduleId);
  const detail=controller.getSnapshot().courseDetails[courseWire.detail.courseId]!;
  expect(detail.schemaVersion).toBe('saved-place-course.neutral.v2');expect(detail.stops.some(s=>s.availability==='ACTIVE'&&'libraryCategory'in s.place&&s.place.libraryCategory==='OTHER')).toBe(true);
  expect(controller.getSnapshot().scheduleDetails[courseWire.schedule.scheduleId]?.schemaVersion).toBe('saved-place-course.neutral.v2');expect(controller.getSnapshot().calendar?.schemaVersion).toBe('saved-place-course.neutral.v2');
  controller.registerCourse(courseWire.detail.courseId);controller.setScheduleDate(courseWire.schedule.plannedForDate);await controller.saveSchedule();
  expect(controller.getSnapshot().operation).toMatchObject({phase:'saved',receipt:{schemaVersion:'saved-place-course.neutral.v2',action:'CREATE_SCHEDULE'}});
  const scheduled=fetcher.mock.calls.find(([target,init])=>init?.method==='POST'&&new URL(String(target)).pathname.includes('saved-place-schedules'))!;
  expect(JSON.parse(String(scheduled[1]?.body))).toMatchObject({plannedForDate:courseWire.schedule.plannedForDate,expectedCourseRevision:courseWire.detail.revision});
  controller.createCourse();await vi.waitFor(()=>expect(controller.getSnapshot().reads.library).toBe('ready'));
  const ids=controller.getSnapshot().library.map(i=>i.cardId);ids.forEach(id=>controller.togglePlace(id));controller.setCourseName('내 네이버 코스');controller.showOrder();await controller.saveCourse();
  expect(controller.getSnapshot().operation).toMatchObject({phase:'saved',receipt:{schemaVersion:'saved-place-course.neutral.v2',action:'CREATE_COURSE'}});
  const mutation=fetcher.mock.calls.find(([target,init])=>init?.method==='POST'&&new URL(String(target)).pathname==='/api/v1/saved-place-courses')!;expect(JSON.parse(String(mutation[1]?.body)).cardIds).toEqual(ids);
  expect(fetcher.mock.calls.every(([,init])=>new Headers(init?.headers).get('X-PinPop-Place-Contract')==='neutral-v2')).toBe(true);controller.dispose();
});
it('projects actual neutral map data into GeoJSON without changing the canonical pair and clears late completions', async () => {
  let release!: (response: Response)=>void;const fetcher=vi.fn<typeof fetch>().mockResolvedValueOnce(response(mapWire)).mockImplementationOnce(()=>new Promise(resolve=>{release=resolve;}));
  const requester=new AuthenticatedNativeSavedPlaceMapPreviewRequester({apiOrigin:'https://api.pinpop.example',fetch:fetcher as typeof fetch,placeProfile:'NAVER_V1'});
  let owner=3;const runtime=createNeutralMapPreviewRuntime({currentAuthenticatedPrincipalEpoch:()=>owner,request:async(request,signal)=>{const result=await requester.request(token,request,signal);return result.kind==='auth-problem'?{kind:'failure',reason:'HTTP'}:result;}});
  runtime.start(3);await vi.waitFor(()=>expect(runtime.snapshot().phase).toBe('READY'));
  const point=runtime.snapshot().collection?.geoJson.features[0]?.geometry;
  expect(point).toMatchObject({type:'Point',coordinates:[126.9,37.5]});
  runtime.foreground(3);await vi.waitFor(()=>expect(fetcher).toHaveBeenCalledTimes(2));owner=4;runtime.clear('principal-change');release(response(mapWire));await Promise.resolve();expect(runtime.snapshot().collection).toBeNull();runtime.dispose();
});
