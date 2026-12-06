import { afterEach, describe, expect, it, vi } from 'vitest';

vi.mock('../auth', () => ({
  AuthenticatedNativeSavedPlaceCardRequestAborted: class extends Error {},
}));

import { installEnglishMode, restoreKoreanMode } from '../../app/english-mode.test-support';
import { NativeAuthApi } from '../auth/auth-api';
import { englishCopy as authEnglishCopy } from '../auth/copy.en';
import { NativeSupportRequester } from '../auth/support-request';
import { englishCopy as extractionEnglishCopy } from '../extraction-jobs/copy.en';
import { NativeExtractionJobRequester } from '../extraction-jobs/extraction-job-request';
import { englishCopy as supportEnglishCopy } from '../support/copy.en';
import { englishCopy } from './copy.en';
import { createNativePlaceResolutionDevFixtureV3 } from './dev-fixtures';
import { createPlaceCandidateSelectionPresentation } from './resolution-model';
import { NativeSavedPlaceSaveController } from './saved-place-save-controller';
import { createPlaceCandidateSelectionState } from './selection-state';

const ORIGIN = 'https://api.pinpop.test';
const ACCESS = `pp_at_v1.${'A'.repeat(43)}`;
const REQUEST_ID = '19500000-0000-4000-8000-000000000002';
const SUPPORT_KEY = 'support-v1.1792627200000.abcdef00-0000-4000-8000-000000000002';
// 문의 내용은 사용자가 쓴 콘텐츠다. UI 문구와 같은 값이어도 그대로 보내야 한다.
const SUPPORT_BODY = JSON.stringify({
  schemaVersion: 1,
  category: 'BUG',
  title: '닫기',
  body: '카페 저장됨 설정 닫기',
  diagnostics: null,
});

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

  // 로그인: 인증 bootstrap
  await new NativeAuthApi({ apiOrigin: ORIGIN, fetch }).bootstrap().catch(() => undefined);
  // 추출 접수
  await new NativeExtractionJobRequester({ apiOrigin: ORIGIN, fetch }).create(ACCESS, {
    url: 'https://www.instagram.com/p/ABC123/',
    clientRequestId: REQUEST_ID,
    deviceRegistrationId: null,
  });
  // 문의 접수
  await new NativeSupportRequester({ apiOrigin: ORIGIN, fetch }).request(
    ACCESS,
    { kind: 'create-ticket', body: SUPPORT_BODY, key: SUPPORT_KEY },
    new AbortController().signal,
  );
  // 장소 저장
  const saved: unknown[] = [];
  const response = createNativePlaceResolutionDevFixtureV3('ready', true);
  const selections = createPlaceCandidateSelectionState(
    createPlaceCandidateSelectionPresentation(response, {}).view.rows,
  );
  const controller = new NativeSavedPlaceSaveController({
    createIdempotencyKey: () => REQUEST_ID,
    currentPrincipalEpoch: () => 1,
    now: () => 1_000,
    request: vi.fn(async (...input: unknown[]) => {
      saved.push(input.filter((value) => !(value instanceof AbortSignal)));
      return {
        kind: 'success' as const,
        body: { schemaVersion: 'saved-place-card-batch.v1', items: [] },
      };
    }) as never,
  });
  controller.start(response, createPlaceCandidateSelectionPresentation(response, selections).commitment);
  await vi.waitFor(() => expect(saved).toHaveLength(1));

  return { sent, saved };
}

afterEach(() => restoreKoreanMode());

describe('entry and save requests across display languages', () => {
  it('sends byte-identical requests in Korean and English', async () => {
    const korean = await sendRepresentativeRequests();
    installEnglishMode([authEnglishCopy, extractionEnglishCopy, supportEnglishCopy, englishCopy]);
    const english = await sendRepresentativeRequests();

    expect(korean.sent.map(({ method, url }) => `${method} ${new URL(url).pathname}`)).toEqual([
      'GET /api/v1/auth/bootstrap',
      'POST /api/v1/extraction-jobs',
      'POST /api/v1/support/tickets',
    ]);
    expect(english.sent).toEqual(korean.sent);
    expect(JSON.stringify(english.sent)).toBe(JSON.stringify(korean.sent));
    expect(JSON.stringify(english.saved)).toBe(JSON.stringify(korean.saved));
    expect(JSON.stringify(korean.saved)).toContain('selectedCandidateIds');
    // 요청에 실린 한국어 콘텐츠는 번역되지 않는다.
    expect(english.sent[2]!.body).toBe(SUPPORT_BODY);
  });
});
