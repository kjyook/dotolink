import { createServer } from 'node:http';
import { readFileSync } from 'node:fs';
import {
  naverFixtureEpoch as epoch,
  naverFixtureJob as ready,
  naverFixtureProof as proof,
  naverFixtureSelection as result,
} from '../../../native/src/features/extraction-jobs/naver-job.test-fixtures.ts';

const port = Number(process.argv[2]);
const access = 'pp_at_v1.AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA';
const otherAccess = 'pp_at_v1.BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB';
const csrf = 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA';
const jobs = '/api/v3/extraction-jobs';
const initialClock = 'Tue, 15 Sep 2026 00:01:00 GMT';
const url = result.result.source.normalizedUrl;
const original = result.result.places[0].lookup.candidates[0];
const manualAddress = '서울 마포구 백범로 20';
const manual = {
  ...original,
  placeId: '592e3147-99a1-5b88-bf1b-0fd02df7bdfe',
  candidateId: 'manual-observation',
  sourceEntryId: null,
  name: '직접 찾은 카페',
  roadAddress: manualAddress,
  mapAction: {
    ...original.mapAction,
    url: 'https://map.naver.com/p/search/' + encodeURIComponent('직접 찾은 카페 ' + manualAddress),
  },
};
const queued = {
  ...ready,
  status: 'QUEUED',
  revision: 1,
  notificationRevision: 1,
  completedAt: null,
  candidateCount: null,
};
const card = '7204484c-3ef2-41c2-9ee0-f68f14fd0261';
const libraryPath = '/api/v2/saved-place-library';
const detailPath = `/api/v2/saved-place-card-details/${card}`;
const archiveCursor = 'pplq1.fixture.cGFnZTI.c2ln';
const libraryFixture = JSON.parse(
  readFileSync(
    new URL(
      '../../../../packages/shared/src/saved-place-card-library-list-client/neutral-wire.fixture.json',
      import.meta.url,
    ),
    'utf8',
  ),
);
let mode = 'normal';
let accepted = null;
let saved = false;
let traffic = [];

function json(response, status, body, type = 'application/json') {
  response.writeHead(status, {
    'Content-Type': type,
    'Cache-Control': 'private, no-store',
    Date: mode === 'deadline' ? 'Tue, 15 Sep 2026 00:15:00 GMT' : initialClock,
  });
  response.end(JSON.stringify(body));
}
function authProblem(response, code, retryable) {
  return json(
    response,
    401,
    {
      type: 'https://pinpop.example/problems/auth',
      title: 'Authentication request failed',
      status: 401,
      code,
      retryable,
    },
    'application/problem+json',
  );
}
function resultProblem(response, status, code) {
  return json(
    response,
    status,
    {
      type: 'https://pinpop.example/problems/extraction-job',
      title: 'Extraction job request failed',
      status,
      code,
      retryable: false,
    },
    'application/problem+json',
  );
}

function archiveJson(response, status, body) {
  const bytes = Buffer.from(JSON.stringify(body));
  response.writeHead(status, {
    'Content-Type': status === 200 ? 'application/json' : 'application/problem+json',
    'Content-Length': bytes.length,
    'Cache-Control': 'private, no-store, max-age=0',
    Pragma: 'no-cache',
    'X-Content-Type-Options': 'nosniff',
  });
  response.end(bytes);
}

function archiveProblem(response, status, code) {
  return archiveJson(response, status, {
    type: 'https://pinpop.example/problems/saved-place-card-query',
    title: 'Saved place card query failed',
    status,
    code,
    retryable: false,
  });
}

function archiveRow(cardId, placeId, name, libraryCategory = original.libraryCategory) {
  const seed = libraryFixture.items[2];
  const address = original.roadAddress ?? original.lotAddress;
  const categoryName = original.providerCategoryRaw;
  const displayCategoryLabel =
    categoryName?.split('>').at(-1).trim() ?? (libraryCategory === 'CAFE' ? '카페' : '기타');
  return {
    ...seed,
    cardId,
    displayName: name,
    address: {
      kind: 'NAVER',
      displayLabel: address,
      road: original.roadAddress,
      lot: original.lotAddress,
    },
    category: { displayLabel: categoryName, name: categoryName, groupCode: null, groupName: null },
    libraryCategory,
    displayCategoryLabel,
    place: {
      ...seed.place,
      cardId,
      placeId,
      dataEpoch: epoch,
      name,
      roadAddress: original.roadAddress,
      lotAddress: original.lotAddress,
      providerCategoryRaw: categoryName,
      category: { name: categoryName, groupCode: null, groupName: null },
      libraryCategory,
      displayCategoryLabel,
      mapAction: {
        ...original.mapAction,
        url: 'https://map.naver.com/p/search/' + encodeURIComponent(`${name} ${address}`),
      },
    },
  };
}

function archiveList(response, query, other) {
  const savedRow = archiveRow(card, original.placeId, original.name);
  const paginated = mode === 'archive-page' || mode === 'archive-page-epoch';
  const rows = other
    ? []
    : paginated
      ? Array.from({ length: 21 }, (_, index) => {
          const number = String(index + 1).padStart(2, '0');
          return archiveRow(
            `${card.slice(0, -2)}${number}`,
            `${original.placeId.slice(0, -2)}${number}`,
            `페이지 카페 ${number}`,
            'CAFE',
          );
        })
      : saved
        ? [savedRow]
        : [];
  const filters = {
    category: query.get('category') ?? 'ALL',
    execution: query.get('execution') ?? 'ALL',
    sort: query.get('sort') ?? 'RECENT',
    favoriteOnly: query.get('favoriteOnly') === 'true',
  };
  const search = query.get('q');
  const items = rows.filter(
    (row) =>
      (filters.category === 'ALL' || row.libraryCategory === filters.category) &&
      (filters.execution === 'ALL' || row.executionStatus === filters.execution) &&
      (!filters.favoriteOnly || row.favorite) &&
      (search === null || row.displayName.includes(search)),
  );
  const cursor = query.get('cursor');
  if (cursor !== null && cursor !== archiveCursor)
    return archiveProblem(response, 400, 'PLACE_CARD_CURSOR_INVALID');
  const limit = Number(query.get('limit') ?? 20);
  const page = items.slice(cursor ? limit : 0, cursor ? limit * 2 : limit);
  const currentEpoch =
    mode === 'archive-page-epoch' && cursor ? '10000000-0000-4000-8000-000000000099' : epoch;
  return archiveJson(response, 200, {
    ...libraryFixture,
    dataEpoch: currentEpoch,
    query: { ...libraryFixture.query, ...filters },
    library: { activeTotal: rows.length },
    counts: { total: items.length, pending: items.length, thisWeek: 0, visited: 0 },
    items: page.map((item) => ({ ...item, place: { ...item.place, dataEpoch: currentEpoch } })),
    page: { limit, nextCursor: !cursor && items.length > limit ? archiveCursor : null },
  });
}

function archiveDetail(response) {
  const { place, lastSavedAt } = archiveRow(card, original.placeId, original.name);
  return archiveJson(response, 200, {
    schemaVersion: 'saved-place-detail.neutral.v2',
    origin: 'NAVER',
    sourceInformation: null,
    detail: {
      card: {
        id: card,
        relationship: 'OWNED',
        storageState: 'ACTIVE',
        savedAt: lastSavedAt,
        lastSavedAt,
        updatedAt: lastSavedAt,
        revision: place.revision,
      },
      place,
      sources: {
        count: 1,
        hasMore: false,
        items: [
          {
            id: '70000000-0000-4000-8000-000000000001',
            platform: 'INSTAGRAM',
            url,
            comparison: null,
          },
        ],
      },
      enrichment: { status: 'NOT_AVAILABLE', reason: 'ENRICHMENT_ABSENT' },
      placeEnrichment: null,
      mapFirstEnrichment: null,
    },
  });
}
async function body(request) {
  const chunks = [];
  let size = 0;
  for await (const chunk of request) {
    size += chunk.length;
    if (size > 512 * 1_024) throw new Error('Fixture body too large');
    chunks.push(chunk);
  }
  return size === 0 ? null : JSON.parse(Buffer.concat(chunks).toString('utf8'));
}

const server = createServer(async (request, response) => {
  try {
    const path = request.url;
    const { method, headers } = request;
    if (path === '/__fixture') {
      if (method === 'PUT') {
        mode = (await body(request)).mode;
        accepted = null;
        saved = false;
        traffic = [];
      }
      if (method === 'PATCH') mode = (await body(request)).mode;
      return json(response, 200, traffic);
    }
    if (path === '/api/v1/auth/bootstrap?channel=web')
      return json(response, 200, {
        schemaVersion: '1',
        provider: 'kakao',
        enabled: true,
        channelReady: true,
        policy: {
          termsVersion: '2026-08-01',
          privacyVersion: '2026-08-01',
          termsPath: '/legal/terms/2026-08-01',
          privacyPath: '/legal/privacy/2026-08-01',
        },
      });
    if (path === '/api/v1/auth/signup-continuations/current')
      return authProblem(response, 'AUTH_SIGNUP_CONTINUATION_INVALID', false);
    const other = headers.cookie?.includes(`__Host-pinpop_access=${otherAccess}`);
    if (path === '/api/v1/auth/me')
      return headers.cookie?.includes(`__Host-pinpop_access=${access}`) || other
        ? json(response, 200, {
            schemaVersion: '1',
            state: 'authenticated',
            provider: 'kakao',
            policyAcceptanceRequired: false,
          })
        : authProblem(response, 'AUTH_ACCESS_MISSING', true);
    const target = new URL(path ?? '/', 'http://127.0.0.1');
    if (target.pathname === libraryPath || target.pathname === detailPath) {
      const primary = headers.cookie?.includes(`__Host-pinpop_access=${access}`);
      const contract = headers['x-pinpop-place-contract'] ?? null;
      const valid =
        method === 'GET' &&
        (primary || other) &&
        contract === 'neutral-v2' &&
        headers.authorization === undefined &&
        headers['x-pinpop-csrf'] === undefined &&
        headers.referer === undefined;
      const sourceContract = headers['x-pinpop-source-contract'] ?? null;
      traffic.push({ path, method, contract, sourceContract, valid });
      if (!primary && !other) return authProblem(response, 'AUTH_ACCESS_MISSING', true);
      if (contract !== 'neutral-v2')
        return archiveProblem(response, 409, 'PLACE_CONTRACT_REQUIRED');
      if (!valid) return archiveProblem(response, 400, 'PLACE_CARD_QUERY_INVALID');
      if (target.pathname === libraryPath) return archiveList(response, target.searchParams, other);
      if (other || !saved) return archiveProblem(response, 404, 'PLACE_CARD_NOT_FOUND');
      if (mode === 'archive-expired')
        return archiveProblem(response, 410, 'PLACE_DATA_EPOCH_EXPIRED');
      if (mode === 'archive-denied')
        return archiveProblem(response, 503, 'PLACE_CAPABILITY_UNAVAILABLE');
      return archiveDetail(response);
    }
    if (path?.startsWith('/api/v2/saved-place') || path?.startsWith('/api/v1/saved-place')) {
      traffic.push({
        path,
        method,
        contract: headers['x-pinpop-place-contract'] ?? null,
        valid: false,
      });
      return archiveProblem(response, 404, 'PLACE_CARD_NOT_FOUND');
    }
    if (!path?.startsWith('/api/v3/')) return json(response, 404, {});
    const input = await body(request);
    const valid =
      (headers.cookie?.includes(`__Host-pinpop_access=${access}`) || other) &&
      headers.authorization === undefined &&
      headers['x-pinpop-place-contract'] === 'neutral-v2' &&
      headers['x-pinpop-extraction-completion'] === undefined &&
      headers.referer === undefined &&
      (method !== 'POST' ||
        (headers['x-pinpop-csrf'] === csrf &&
          headers.cookie.includes(`__Host-pinpop_csrf=${csrf}`) &&
          headers.origin === 'http://127.0.0.1:34371'));
    traffic.push({ path, method, input, valid });
    if (!valid) return resultProblem(response, 400, 'REQUEST_INVALID');
    if (other && path !== `${jobs}?limit=10`) return resultProblem(response, 404, 'NOT_FOUND');
    if (path === jobs && method === 'POST') {
      if (mode === 'contract-denied')
        return resultProblem(response, 409, 'PLACE_CONTRACT_REQUIRED');
      if (
        input.url !== url ||
        input.deviceRegistrationId !== null ||
        Object.keys(input).length !== 3 ||
        !input.clientRequestId
      )
        return resultProblem(response, 400, 'REQUEST_INVALID');
      if (accepted && input.clientRequestId !== accepted)
        return resultProblem(response, 409, 'IDEMPOTENCY_CONFLICT');
      const first = accepted === null;
      accepted = input.clientRequestId;
      return json(response, 202, mode === 'lost' && first ? {} : queued);
    }
    if (path === `${jobs}?limit=10`)
      return json(response, 200, {
        schemaVersion: 'extraction-job-list.v2',
        profile: 'NAVER_V1',
        dataEpoch: epoch,
        items: accepted && !other ? [ready] : [],
        nextCursor: null,
      });
    if (path === `${jobs}/${ready.jobId}`) {
      if (mode === 'late') await new Promise((resolve) => setTimeout(resolve, 900));
      return json(response, 200, mode === 'deadline' ? queued : ready);
    }
    if (path === `${jobs}/${ready.jobId}/result`) {
      if (mode === 'expired') return resultProblem(response, 410, 'RESULT_EXPIRED');
      if (mode === 'epoch-expired') return resultProblem(response, 410, 'PLACE_DATA_EPOCH_EXPIRED');
      const payload =
        mode === 'wrong-epoch'
          ? JSON.parse(
              JSON.stringify(result).replaceAll(epoch, '10000000-0000-4000-8000-000000000002'),
            )
          : result;
      return json(response, 200, payload);
    }
    if (path === '/api/v3/place-address-searches')
      return json(response, 200, {
        schemaVersion: 'place-address-search.v2',
        profile: 'NAVER_V1',
        dataEpoch: epoch,
        searchId: ready.jobId,
        status: 'FOUND',
        locations: [
          {
            locationId: `${ready.jobId}:address:1`,
            address: manualAddress,
            latitude: '37.550000000000000',
            longitude: '126.950000000000000',
          },
        ],
      });
    if (path === '/api/v3/place-searches')
      return json(response, 200, {
        schemaVersion: 'manual-place-search.v2',
        profile: 'NAVER_V1',
        dataEpoch: epoch,
        searchId: ready.jobId,
        status: 'FOUND',
        candidates: [manual],
        searchProof: proof,
        expiresAt: result.result.saveProofExpiresAt,
      });
    if (path === '/api/v3/place-selection-proofs')
      return json(response, 200, {
        saveProof: proof,
        selectedCandidateIds: input.selections.map((row) => row.candidateId),
        expiresAt: result.result.saveProofExpiresAt,
      });
    if (path === '/api/v3/saved-place-cards/source-information-comparisons')
      return json(response, 200, {
        schemaVersion: 'saved-place-source-information-comparison.v3',
        dataEpoch: epoch,
        items: input.selectedCandidateIds.map((candidateId) => ({
          candidateId,
          placeId: candidateId === manual.candidateId ? manual.placeId : original.placeId,
          identityScheme: 'NAVER_LOCAL_PUBLIC_V1',
          action: 'NEW',
          expectedCardId: null,
          expectedRevision: null,
          existingInformation: null,
          incomingInformation: null,
        })),
      });
    if (path === '/api/v3/saved-place-cards/batch') {
      if (mode === 'save-epoch-expired')
        return json(
          response,
          410,
          {
            type: 'https://pinpop.example/problems/saved-place-card',
            title: 'Saved place card request failed',
            status: 410,
            code: 'PLACE_DATA_EPOCH_EXPIRED',
            retryable: false,
          },
          'application/problem+json',
        );
      if (mode === 'save-lost' && traffic.filter((item) => item.path === path).length === 1)
        return json(response, 200, {});
      saved = input.selections.some((item) => item.candidateId === original.candidateId);
      return json(response, 200, {
        schemaVersion: 'saved-place-card-batch.v4',
        dataEpoch: epoch,
        items: input.selections.map(({ candidateId }, selectionIndex) => ({
          selectionIndex,
          cardId: card,
          outcome: 'CREATED',
          revision: 1,
          placeId: candidateId === manual.candidateId ? manual.placeId : original.placeId,
          identityScheme: 'NAVER_LOCAL_PUBLIC_V1',
        })),
      });
    }
    return json(response, 404, {});
  } catch {
    if (!response.headersSent) json(response, 500, {});
    else response.destroy();
  }
});
server.listen(port, '127.0.0.1');
