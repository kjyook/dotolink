import { expect, it } from 'vitest';
import { utf8 } from '../place-images/validation';
import { deferredEnrichmentIntentQueryBody, enrichmentIntentQueryBody, parseDeferredEnrichmentIntentQuery,
  parseDeferredEnrichmentIntentStatus, parseEnrichmentIntentQuery, parseEnrichmentIntentStatus } from './index';
const card='30000000-0000-4000-8000-000000000001';
const accepted='2026-11-10T00:00:00Z', evaluated='2026-11-11T06:00:00Z';
const legacy={cardId:card,generation:'1',state:'WAITING',jobState:null,textStatus:null,imageStatus:null,
  reason:'BACKLOG_FULL',expiresAt:null,nextCheckAt:evaluated,retryAfter:null,canRetry:false,evaluatedAt:evaluated};
const deferred={...legacy,waitState:'DEFERRED_CAPACITY',firstAcceptedAt:accepted,jobAdmittedAt:null,
  executionStartedAt:null,executionDeadline:null,terminalAt:null};
const bytes=(value:unknown)=>utf8(JSON.stringify(value));
it('accepts nullable and historical finite v1 expiry without widening exact keys or states',()=>{
  expect(parseEnrichmentIntentStatus(legacy).expiresAt).toBeNull();
  expect(parseEnrichmentIntentStatus({...legacy,expiresAt:'2026-11-11T00:00:00Z'}).expiresAt).not.toBeNull();
  expect(()=>parseEnrichmentIntentStatus({...legacy,state:'DEFERRED_CAPACITY'})).toThrow();
  expect(()=>parseEnrichmentIntentStatus(deferred)).toThrow();
  expect(()=>parseEnrichmentIntentStatus({...legacy,reason:'JOB_UNKNOWN',canRetry:true})).toThrow();
  expect(()=>parseEnrichmentIntentStatus({...legacy,generation:'0',state:'NOT_REQUESTED'})).toThrow();
});
it('opts in explicitly while retaining the default v1 envelope',()=>{
  expect(JSON.parse(enrichmentIntentQueryBody([card]))).toEqual({cardIds:[card]});
  expect(JSON.parse(deferredEnrichmentIntentQueryBody([card]))).toEqual({cardIds:[card],projection:'deferred-v2'});
  expect(parseDeferredEnrichmentIntentQuery(bytes({schemaVersion:'enrichment-intents.v2',items:[deferred]}),[card])[0]?.waitState).toBe('DEFERRED_CAPACITY');
  expect(parseEnrichmentIntentQuery(bytes({schemaVersion:'enrichment-intent-status.v1',items:[legacy]}),[card])).toHaveLength(1);
  expect(()=>parseDeferredEnrichmentIntentQuery(bytes({schemaVersion:'enrichment-intent-status.v1',items:[deferred]}),[card])).toThrow();
});
it('retains 30-hour DB waiting with no invented execution deadline',()=>{
  expect(parseDeferredEnrichmentIntentStatus(deferred).executionDeadline).toBeNull();
  for(const mutation of [{executionDeadline:evaluated},{executionStartedAt:accepted},{waitState:'NONE'},
    {jobAdmittedAt:accepted},{terminalAt:evaluated},{firstAcceptedAt:null},{firstAcceptedAt:'2026-11-12T00:00:00Z'},
    {canRetry:true},{ownerId:card}])expect(()=>parseDeferredEnrichmentIntentStatus({...deferred,...mutation})).toThrow();
});
it('validates the pinned execution pair and permits joining a job already running before this intent',()=>{
  const running={...deferred,state:'ADMITTED',jobState:'RUNNING',textStatus:'PROCESSING',imageStatus:'PENDING',
    reason:null,waitState:'NONE',firstAcceptedAt:'2026-11-10T00:01:00Z',jobAdmittedAt:accepted,
    executionStartedAt:accepted,executionDeadline:'2026-11-10T00:20:00Z'};
  expect(parseDeferredEnrichmentIntentStatus(running).executionDeadline).toBe('2026-11-10T00:20:00Z');
  for(const mutation of [{executionDeadline:'2026-11-10T00:21:00Z'},{jobAdmittedAt:null},
    {jobAdmittedAt:'2026-11-10T00:02:00Z'},{terminalAt:evaluated}])expect(()=>parseDeferredEnrichmentIntentStatus({...running,...mutation})).toThrow();
});
it('rejects a legacy terminal timestamp before its known job admission without guessing execution time',()=>{
  const terminal={...deferred,state:'SATISFIED',jobState:'SUCCEEDED',textStatus:'READY',imageStatus:'READY',reason:null,
    waitState:'NONE',firstAcceptedAt:accepted,jobAdmittedAt:accepted,terminalAt:'2026-11-10T00:02:00Z'};
  expect(parseDeferredEnrichmentIntentStatus(terminal).executionStartedAt).toBeNull();
  expect(()=>parseDeferredEnrichmentIntentStatus({...terminal,terminalAt:'2026-11-09T23:59:59Z'})).toThrow();
});

// Exact predecessor source (1fe5c8b5b), intentionally separate from the compatible reader.
import {parseEnrichmentIntentStatus as oldV50Status} from './v50-parser.fixture';
it('demonstrates why the unreleased V50 client must be replaced before durable producer activation',()=>{
  expect(()=>oldV50Status(legacy)).toThrow();
  expect(oldV50Status({...legacy,expiresAt:'2026-11-11T00:00:00Z'}).state).toBe('WAITING');
  expect(parseEnrichmentIntentStatus(legacy).state).toBe('WAITING');
});
