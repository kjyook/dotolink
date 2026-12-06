import { expect, test, type Route } from '@playwright/test';
import library from '../../../../packages/shared/src/saved-place-card-library-list-client/neutral-wire.fixture.json';
import courseWire from '../../../../packages/shared/src/saved-place-course/fixtures/neutral-course-wire.json';

const photoUrl = 'https://www.tiktok.com/@pinpop/video/12345';
const instagramUrl = 'https://www.instagram.com/p/ABCDE/';
const previewUrl = 'https://p16-common-sign.tiktokcdn.com/preview?signature=1';
const sourceHeader = 'x-pinpop-source-contract';
const tiktok = { platform: 'TIKTOK', url: photoUrl };
const instagram = { platform: 'INSTAGRAM', url: instagramUrl };
const [first, second, third] = library.items;
if (!first || !second || !third) throw new Error('Expected three Naver fixture cards');
const policy = {
  termsVersion: 'terms-v1',
  privacyVersion: 'privacy-v1',
  termsPath: '/legal/terms/terms-v1',
  privacyPath: '/legal/privacy/privacy-v1',
};

function json(
  route: Route,
  body: unknown,
  options: { echo?: string; status?: number; auth?: boolean } = {},
) {
  const status = options.status ?? 200;
  return route.fulfill({
    status,
    body: JSON.stringify(body),
    contentType: status < 400 ? 'application/json' : 'application/problem+json',
    headers: {
      'cache-control': options.auth ? 'no-store' : 'private, no-store, max-age=0',
      pragma: 'no-cache',
      'x-content-type-options': 'nosniff',
      ...(options.echo === undefined ? {} : { [sourceHeader]: options.echo }),
    },
  });
}

function optedIn(route: Route) {
  expect(route.request().headers()['x-pinpop-place-contract']).toBe('neutral-v2');
  expect(route.request().headers()[sourceHeader]).toBe('tiktok-v1');
}

const photo = {
  id: '70000000-0000-4000-8000-000000000002',
  ...tiktok,
  comparison: null,
  contentType: 'PHOTO',
  previewUrl,
};
const instagramPost = {
  id: '70000000-0000-4000-8000-000000000003',
  ...instagram,
  comparison: null,
};

function detail(item: (typeof library.items)[number], useTikTok: boolean) {
  return {
    schemaVersion: useTikTok ? 'saved-place-detail.tiktok.v1' : 'saved-place-detail.neutral.v2',
    origin: 'NAVER',
    sourceInformation: useTikTok
      ? { sourceUrl: instagramUrl, summary: '촬영한 장소 설명', displayTexts: [] }
      : null,
    detail: {
      card: {
        id: item.cardId,
        relationship: 'OWNED',
        storageState: 'ACTIVE',
        savedAt: item.lastSavedAt,
        lastSavedAt: item.lastSavedAt,
        updatedAt: item.lastSavedAt,
        revision: item.revision,
      },
      place: item.place,
      sources: {
        count: useTikTok ? 2 : 1,
        hasMore: false,
        items: useTikTok ? [photo, instagramPost] : [instagramPost],
      },
      enrichment: { status: 'NOT_AVAILABLE', reason: 'ENRICHMENT_ABSENT' },
      placeEnrichment: null,
      mapFirstEnrichment: null,
    },
  };
}

test.describe('TikTok read negotiation with a Naver Web build and no admission capability', () => {
  test.skip(
    process.env.NEXT_PUBLIC_PINPOP_PLACE_PROFILE !== 'NAVER_V1',
    'Requires a Naver Web export',
  );

  test.beforeEach(async ({ page }) => {
    await page.route('**/api/v1/auth/**', (route) => {
      const pathname = new URL(route.request().url()).pathname;
      if (pathname.endsWith('/bootstrap'))
        return json(
          route,
          {
            schemaVersion: '1',
            provider: 'kakao',
            enabled: true,
            policy,
            channelReady: true,
          },
          { auth: true },
        );
      if (pathname.endsWith('/me'))
        return json(
          route,
          {
            schemaVersion: '1',
            state: 'authenticated',
            provider: 'kakao',
            policyAcceptanceRequired: false,
          },
          { auth: true },
        );
      if (pathname.endsWith('/signup-continuations/current'))
        return json(
          route,
          {
            type: 'https://pinpop.example/problems/auth',
            title: 'Authentication request failed',
            status: 401,
            code: 'AUTH_SIGNUP_CONTINUATION_INVALID',
            retryable: false,
          },
          { status: 401, auth: true },
        );
      return route.abort();
    });
    await page.route('**/api/v3/extraction-source-capabilities', (route) =>
      json(route, { schemaVersion: 'extraction-source-capabilities.v1', tiktokAdmission: false }),
    );
    await page.route(previewUrl, (route) => route.abort());
  });

  test('renders a mixed archive, a partial TikTok detail and a legacy detail; rejects an unknown echo', async ({
    page,
  }) => {
    await page.route('**/api/v2/saved-place-library?*', (route) => {
      optedIn(route);
      return json(
        route,
        {
          ...library,
          schemaVersion: 'saved-place-library.tiktok.v1',
          items: [
            {
              ...first,
              primarySource: tiktok,
              thumbnail: { kind: 'SOURCE_PREVIEW', url: previewUrl },
            },
            { ...second, primarySource: instagram },
            { ...third, primarySource: tiktok },
          ],
        },
        { echo: 'tiktok-v1' },
      );
    });
    await page.route('**/api/v2/saved-place-card-details/*', (route) => {
      optedIn(route);
      const id = new URL(route.request().url()).pathname.split('/').pop();
      if (id === first.cardId) return json(route, detail(first, true), { echo: 'tiktok-v1' });
      if (id === second.cardId) return json(route, detail(second, false));
      return json(route, detail(third, false), { echo: 'unsupported-v9' });
    });

    await page.goto('/archive');
    const tiktokCard = page.getByRole('link', { name: /다 상점/ });
    const instagramCard = page.getByRole('link', { name: /나 식당/ });
    await expect(tiktokCard.getByText('TikTok')).toBeVisible();
    await expect(instagramCard).toBeVisible();
    await expect(instagramCard.getByText('TikTok')).toHaveCount(0);
    await expect(page.getByRole('link', { name: /가 카페/ }).getByText('TikTok')).toBeVisible();
    await tiktokCard.click();
    await expect(page.getByRole('heading', { name: first.displayName })).toBeVisible();
    await expect(page.getByRole('link', { name: 'TikTok 원본 게시물 열기' })).toHaveAttribute(
      'href',
      photoUrl,
    );
    await expect(page.getByText('촬영한 장소 설명')).toBeVisible();
    await expect(page.getByText('Instagram 게시글 요약', { exact: true })).toBeVisible();
    await expect(page.getByRole('img', { name: '대표 이미지 없음' })).toBeVisible();

    await page.goto('/archive/' + second.cardId);
    await expect(page.getByRole('heading', { name: second.displayName })).toBeVisible();
    await expect(page.getByRole('link', { name: '게시글 보기' })).toHaveAttribute(
      'href',
      instagramUrl,
    );
    await expect(page.getByRole('link', { name: 'TikTok 원본 게시물 열기' })).toHaveCount(0);

    await page.goto('/archive/' + third.cardId);
    await expect(page.getByText('카드를 불러오지 못했어요')).toBeVisible();
  });

  test('restarts at the first page when the old server cursor reaches the new server', async ({
    page,
  }) => {
    const legacyCursor = 'pplq1.key.payload.signature';
    const legacyRows = Array.from({ length: 20 }, (_, index) => {
      const cardId = '30000000-0000-4000-8000-' + String(index).padStart(12, '0');
      return { ...first, cardId, place: { ...first.place, cardId } };
    });
    const requests: (string | null)[] = [];
    await page.route('**/api/v2/saved-place-library?*', (route) => {
      optedIn(route);
      const cursor = new URL(route.request().url()).searchParams.get('cursor');
      requests.push(cursor);
      if (requests.length === 1)
        return json(route, {
          ...library,
          counts: { ...library.counts, total: 21, pending: 21 },
          library: { activeTotal: 21 },
          items: legacyRows,
          page: { limit: 20, nextCursor: legacyCursor },
        });
      if (cursor === legacyCursor)
        return json(
          route,
          {
            type: 'https://pinpop.example/problems/saved-place-card-query',
            title: 'Saved place card query failed',
            status: 400,
            code: 'PLACE_CARD_CURSOR_INVALID',
            retryable: false,
          },
          { status: 400 },
        );
      return json(
        route,
        {
          ...library,
          schemaVersion: 'saved-place-library.tiktok.v1',
          items: library.items.map((item) => ({ ...item, primarySource: tiktok })),
        },
        { echo: 'tiktok-v1' },
      );
    });

    await page.goto('/archive');
    const legacyCard = page.getByRole('link', { name: /다 상점/ }).last();
    await expect(page.getByRole('link', { name: /다 상점/ })).toHaveCount(20);
    await legacyCard.scrollIntoViewIfNeeded();
    await page.locator('main').evaluate((el) => el.scrollIntoView({ block: 'end' }));
    await page.keyboard.press('End');
    await expect(page.getByRole('link', { name: /나 식당/ }).getByText('TikTok')).toBeVisible();
    await expect(page.getByRole('link', { name: /다 상점/ })).toHaveCount(1);
    expect(requests).toEqual([null, legacyCursor, null]);
  });

  test('preserves the saved course stop identity and source when a Naver archive includes TikTok', async ({
    page,
  }) => {
    const detail = {
      ...courseWire.detail,
      schemaVersion: 'saved-place-course.tiktok.v1',
      stops: courseWire.detail.stops.map((stop, ordinal) => ({
        ...stop,
        place: { ...stop.place, primarySource: ordinal === 0 ? tiktok : null },
      })),
    };
    await page.route('**/api/v1/saved-place-courses?*', (route) => {
      optedIn(route);
      return json(
        route,
        {
          ...courseWire.courses,
          schemaVersion: detail.schemaVersion,
          page: { limit: 20, nextCursor: null },
          items: courseWire.courses.items.map((item) => ({ ...item, representativeSource: null })),
        },
        { echo: 'tiktok-v1' },
      );
    });
    await page.route('**/api/v1/saved-place-courses/*', (route) => {
      optedIn(route);
      expect(new URL(route.request().url()).pathname).toBe(
        '/api/v1/saved-place-courses/' + detail.courseId,
      );
      return json(route, detail, { echo: 'tiktok-v1' });
    });
    await page.route('**/api/v1/saved-place-schedules?*', (route) => {
      optedIn(route);
      return json(
        route,
        {
          ...courseWire.schedules,
          schemaVersion: detail.schemaVersion,
          items: [],
          plannedForDate: new URL(route.request().url()).searchParams.get('plannedForDate'),
        },
        { echo: 'tiktok-v1' },
      );
    });
    await page.route('**/api/v1/saved-place-schedules/calendar?*', (route) => {
      expect(route.request().headers()[sourceHeader]).toBeUndefined();
      const weekStart = new URL(route.request().url()).searchParams.get('weekStart')!;
      return json(route, {
        schemaVersion: 'pinpop-saved-place-schedule-calendar.v1',
        timeZone: 'Asia/Seoul',
        weekStart,
        days: courseWire.calendar.days.map((day, index) => ({
          ...day,
          date: new Date(Date.parse(weekStart) + index * 86_400_000).toISOString().slice(0, 10),
        })),
      });
    });
    await page.goto('/queue');
    await page.getByRole('button', { name: '내 코스', exact: true }).click();
    await page.getByRole('button', { name: /내 코스.*4곳/ }).click();
    const tiktokStop = page.getByRole('listitem').filter({ hasText: 'TikTok' });
    await expect(tiktokStop).toHaveCount(1);
    const place = detail.stops[0]?.place;
    if (!place) throw new Error('Expected an active first course stop');
    await expect(tiktokStop).toContainText(
      'name' in place ? (place.name as string) : (place.displayName as string),
    );
    await expect(tiktokStop).toContainText('01');
  });
});
