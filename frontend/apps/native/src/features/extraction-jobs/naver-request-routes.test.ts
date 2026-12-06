import {hybridFixtureJob as job, hybridFixtureWire} from './hybrid-job.test-fixtures';
import {it, expect, vi} from 'vitest';
import {NativeExtractionJobRequester} from './extraction-job-request';
import {naverFixtureEpoch as epoch, naverFixtureSelection, naverFixtureProof} from './naver-job.test-fixtures';
const jobId=job.jobId, token='pp_at_v1.'+'A'.repeat(43);
const notice = {jobId, profile: 'NAVER_V1', dataEpoch: epoch, notificationRevision: 2, kind: 'READY', createdAt: job.createdAt, occurredAt: job.completedAt, expiresAt: job.expiresAt, unread: true};
function response(value: unknown) {return new Response(value === null ? null : JSON.stringify(hybridFixtureWire(value)), {status: value === null ? 204 : 200, headers: {'Content-Type': 'application/json', 'PinPop-Server-Time': '2026-10-01T00:02:00Z'}});}
it.each([false, true])('uses v3 status/result/notification/retry/dismiss routes independently of quality (%s)', async qualityEnabled => {
  const values = [job, {schemaVersion: 'extraction-job-list.v2', profile: 'NAVER_V1', dataEpoch: epoch, items: [job], nextCursor: null}, {schemaVersion: 'extraction-job-progress.v2', profile: 'NAVER_V1', dataEpoch: epoch, job, stage: 'COMPLETE'}, naverFixtureSelection, {schemaVersion: 'native-extraction-notification-list.v2', profile: 'NAVER_V1', dataEpoch: epoch, items: [notice], nextCursor: null}, {schemaVersion: 'native-extraction-notification-summary.v2', profile: 'NAVER_V1', dataEpoch: epoch, processingCount: 0, readyCount: 1, attentionCount: 0, unreadCount: 1, highlight: notice}, {schemaVersion: 'native-notification-resolution.v2', profile: 'NAVER_V1', dataEpoch: epoch, jobId}, null, job, null];
  const fetcher = vi.fn<typeof fetch>().mockImplementation(async () => response(values.shift()));
  const capabilityFetch = vi.fn<typeof fetch>().mockImplementation(async () => new Response(null, {status: 404}));
  const r = new NativeExtractionJobRequester({apiOrigin: 'https://api.pinpop.example', fetch: fetcher as typeof fetch,
    capabilityFetch: capabilityFetch as typeof fetch, placeProfile: 'NAVER_V1', qualityEnabled});
  expect(await r.get(token, jobId)).toMatchObject({kind: 'success', value: job});
  expect(await r.list(token, {limit: 20})).toMatchObject({kind: 'success', value: {items: [job]}});
  expect(await r.progress(token, jobId)).toMatchObject({kind: 'success', value: {job, stage: 'COMPLETE'}});
  expect(await r.result(token, jobId)).toMatchObject({kind: 'success', value: {schemaVersion: 'extraction-job-selection.v5', jobId, resultRevision: 1, dataEpoch: epoch, saveProof: naverFixtureProof}});
  expect(await r.notifications(token)).toMatchObject({kind: 'success', value: {items: [notice]}});
  expect(await r.notificationSummary(token)).toMatchObject({kind: 'success', value: {highlight: notice}});
  expect(await r.resolveNotification(token, 'opaque-resume-locator')).toMatchObject({kind: 'success', value: {jobId, dataEpoch: epoch}});
  expect(await r.markNotificationRead(token, jobId, 2)).toMatchObject({kind: 'success', value: null});
  expect(await r.retry(token, jobId, {clientRequestId: jobId, deviceRegistrationId: null})).toMatchObject({kind: 'success', value: job});
  expect(await r.dismiss(token, jobId)).toMatchObject({kind: 'success', value: null});
  expect(fetcher.mock.calls.map(([target]) => new URL(String(target)).pathname)).toEqual([`/api/v3/extraction-jobs/${jobId}`, '/api/v3/extraction-jobs', `/api/v3/extraction-jobs/${jobId}`, `/api/v3/extraction-jobs/${jobId}/result`, '/api/v3/native-notifications/extractions', '/api/v3/native-notifications/extractions/summary', '/api/v3/native-notifications/resolutions', `/api/v3/native-notifications/extractions/${jobId}/read`, `/api/v3/extraction-jobs/${jobId}/retries`, `/api/v3/extraction-jobs/${jobId}/dismissal`]);
  expect(fetcher).toHaveBeenCalledTimes(10);
  expect(capabilityFetch).toHaveBeenCalledOnce();
  expect(new Headers(fetcher.mock.calls[8]![1]?.headers).has('X-PinPop-Source-Contract')).toBe(false);
  for (const [, init] of fetcher.mock.calls) expect(init!.headers).toMatchObject({'X-PinPop-Place-Contract': 'neutral-v2', 'X-PinPop-Extraction-Completion': 'hybrid-v1'});
});

it('freezes absent completion for a historical create and requires hybrid response for a new create', async () => {
  const {naverFixtureJob} = await import('./naver-job.test-fixtures');
  const fetcher = vi.fn<typeof fetch>().mockResolvedValueOnce(new Response(JSON.stringify(naverFixtureJob), {headers: {'Content-Type':'application/json','PinPop-Server-Time':'2026-10-01T00:02:00Z'}}))
    .mockResolvedValueOnce(new Response(JSON.stringify(naverFixtureJob), {headers: {'Content-Type':'application/json','PinPop-Server-Time':'2026-10-01T00:02:00Z'}}))
    .mockResolvedValueOnce(response(job));
  const r = new NativeExtractionJobRequester({apiOrigin:'https://api.pinpop.example',fetch:fetcher as typeof fetch,placeProfile:'NAVER_V1'});
  const input = {url:'https://www.instagram.com/p/Abcde/',clientRequestId:jobId,deviceRegistrationId:null};
  expect(await r.create(token,{...input,completionMode:'MANUAL'})).toMatchObject({kind:'success',value:{schemaVersion:'extraction-job.v2'}});
  expect(await r.create(token,input)).toEqual({kind:'invalid-response'});
  expect(fetcher).toHaveBeenCalledTimes(2); // No automatic downgrade/resend.
  expect(await r.create(token,input)).toMatchObject({kind:'success',value:{schemaVersion:'extraction-job.v3'}});
  expect(new Headers(fetcher.mock.calls[0]![1]!.headers).has('X-PinPop-Extraction-Completion')).toBe(false);
  expect(new Headers(fetcher.mock.calls[1]![1]!.headers).get('X-PinPop-Extraction-Completion')).toBe('hybrid-v1');
  expect(fetcher.mock.calls.map(([,init])=>JSON.parse(String(init!.body)))).toEqual([input,input,input]);
});

it('advertises device capability only for the frozen hybrid journal and leaves the JSON body unchanged', async()=>{
  const device={schemaVersion:'native-notification-device.v1',deviceRegistrationId:jobId,clientGeneration:8};
  const fetcher=vi.fn<typeof fetch>().mockImplementation(async()=>response(device));
  const r=new NativeExtractionJobRequester({apiOrigin:'https://api.pinpop.example',fetch:fetcher as typeof fetch,placeProfile:'NAVER_V1'});
  const input={installationGeneration:jobId,clientGeneration:8,platform:'IOS' as const,token:'abcd',environment:'PRODUCTION' as const,bundleId:'com.example.test',permission:'AUTHORIZED' as const};
  for (const completionMode of ['MANUAL','HYBRID'] as const) expect(await r.putNotificationDevice(token,jobId,{...input,completionMode})).toMatchObject({kind:'success'});
  expect(new Headers(fetcher.mock.calls[0]![1]!.headers).has('X-PinPop-Extraction-Completion')).toBe(false);
  expect(new Headers(fetcher.mock.calls[1]![1]!.headers).get('X-PinPop-Extraction-Completion')).toBe('hybrid-v1');
  expect(fetcher.mock.calls.map(([,init])=>JSON.parse(String(init!.body)))).toEqual([input,input]);
});
