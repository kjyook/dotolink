import { afterEach, describe, expect, it, vi } from 'vitest';

import { installEnglishMode, restoreKoreanMode } from '../../app/english-mode.test-support';
import { englishCopy as archiveEnglishCopy } from '../archive/copy.en';
import { NativeNaverBookmarkImportRequester } from '../auth/naver-bookmark-import-request';
import { NativeMapSearchVisitRequester } from '../auth/map-search-visit-request';
import { AuthenticatedNativeSavedPlaceCardDetailRequester } from '../auth/saved-place-card-detail-request';
import { AuthenticatedNativeSavedPlaceLibraryRequester } from '../auth/saved-place-library-list-request';
import { AuthenticatedNativeSavedPlaceWalkingRouteRequester } from '../auth/saved-place-walking-route-request';
import { englishCopy as importEnglishCopy } from '../naver-bookmark-import/copy.en';
import { englishCopy as detailEnglishCopy } from '../saved-place-card-detail/copy.en';
import { englishCopy } from './copy.en';

const ORIGIN = 'https://api.pinpop.test';
const ACCESS = `pp_at_v1.${'A'.repeat(43)}`;
const CARD = '19500000-0000-4000-8000-000000000001';

interface SentRequest {
  readonly url: string;
  readonly method: string | undefined;
  readonly headers: readonly (readonly [string, string])[];
  readonly body: unknown;
}

/** `fetch`가 받은 요청에서 method·path·header·body만 남긴다. */
function recordingFetch(sent: SentRequest[]) {
  return vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    sent.push({
      url: String(input),
      method: init?.method,
      headers: [...new Headers(init?.headers).entries()].sort(([left], [right]) => left.localeCompare(right)),
      body: init?.body ?? null,
    });
    return new Response(JSON.stringify({ schemaVersion: 1 }), {
      status: 500,
      headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' },
    });
  }) as unknown as typeof fetch;
}

async function sendRepresentativeRequests() {
  const sent: SentRequest[] = [];
  const fetch = recordingFetch(sent);
  const signal = new AbortController().signal;
  const settle = (request: Promise<unknown>) => request.catch(() => undefined);

  // 보관함: 장소 키워드와 찜 상태
  const library = new AuthenticatedNativeSavedPlaceLibraryRequester({ apiOrigin: ORIGIN, fetch });
  await settle(library.requestKeywords(ACCESS, CARD));
  await settle(library.requestFavoriteState(ACCESS, CARD));
  // 장소 상세
  await settle(
    new AuthenticatedNativeSavedPlaceCardDetailRequester({ apiOrigin: ORIGIN, fetch }).request(
      ACCESS,
      `/api/v2/saved-place-cards/${CARD}`,
      CARD,
    ),
  );
  // 지도 검색. 검색어는 사용자가 입력한 콘텐츠라서 UI 문구와 같아도 그대로 보낸다.
  await settle(new NativeMapSearchVisitRequester({ apiOrigin: ORIGIN, fetch }).search(ACCESS, '카페 닫기', signal));
  // 도보 길찾기
  await settle(
    new AuthenticatedNativeSavedPlaceWalkingRouteRequester({ apiOrigin: ORIGIN, fetch }).request(
      ACCESS,
      CARD,
      { longitude: 126.978, latitude: 37.5665 },
      signal,
    ),
  );
  // 네이버 저장 목록 가져오기
  await settle(
    new NativeNaverBookmarkImportRequester({ apiOrigin: ORIGIN, fetch }).preview(
      ACCESS,
      'https://naver.me/AbCdEf12',
      signal,
    ),
  );
  return sent;
}

afterEach(() => restoreKoreanMode());

describe('library, detail and map requests across display languages', () => {
  it('sends byte-identical requests in Korean and English', async () => {
    const korean = await sendRepresentativeRequests();
    installEnglishMode([archiveEnglishCopy, detailEnglishCopy, importEnglishCopy, englishCopy]);
    const english = await sendRepresentativeRequests();

    expect(korean.length).toBeGreaterThanOrEqual(6);
    expect(new Set(korean.map(({ url }) => new URL(url).pathname)).size).toBeGreaterThanOrEqual(6);
    expect(decodeURIComponent(JSON.stringify(english))).toContain('카페 닫기');
    expect(english).toEqual(korean);
    expect(JSON.stringify(english)).toBe(JSON.stringify(korean));
  });
});
