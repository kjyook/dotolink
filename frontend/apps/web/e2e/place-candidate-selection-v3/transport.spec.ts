import { expect, test } from '@playwright/test';

const submittedUrl = 'https://www.instagram.com/p/DemoPlace0X/';
const csrf = 'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA';
const access = 'pp_at_v1.AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA';

test('round-trips one strict v3 request through the relative same-origin v2 namespace', async ({
  page, context,
}) => {
  await context.addCookies([
    {
      name: '__Host-pinpop_access', value: access, url: 'https://127.0.0.1:34141',
      sameSite: 'Strict', secure: true,
    },
    {
      name: '__Host-pinpop_csrf', value: csrf, url: 'https://127.0.0.1:34141',
      sameSite: 'Strict', secure: true,
    },
  ]);
  await context.route('**/*', route => new URL(route.request().url()).origin === 'http://127.0.0.1:34141' ? route.continue() : route.abort());
  const resolutionRequests: Array<{
    readonly headers: Record<string, string>;
    readonly method: string;
    readonly postData: string | null;
    readonly url: string;
  }> = [];
  page.on('request', (request) => {
    if (request.url().includes('place-candidate-resolutions')) {
      resolutionRequests.push({
        headers: request.headers(),
        method: request.method(),
        postData: request.postData(),
        url: request.url(),
      });
    }
  });

  await page.goto('/');
  await page.getByRole('button', { name: '정보 추출' }).click();
  await page.getByRole('textbox', { name: 'Instagram URL' }).fill(submittedUrl);
  await page.getByRole('button', { name: '추출하기' }).click();

  await expect(page).toHaveURL('/place-candidate-selection');
  await expect(page.getByRole('heading', { name: '정보 추출 결과' })).toBeVisible();
  await expect(page.getByText('장소 후보 결과를 만들지 못했어요.')).toBeVisible();
  await page.waitForTimeout(250);

  expect(resolutionRequests).toHaveLength(1);
  expect(resolutionRequests[0]).toMatchObject({
    method: 'POST',
    postData: JSON.stringify({ url: submittedUrl }),
    url: `${new URL(page.url()).origin}/api/v2/place-candidate-resolutions`,
  });
  expect(resolutionRequests[0]?.headers.accept).toBe('application/json, application/problem+json');
  expect(resolutionRequests[0]?.headers['content-type']).toBe('application/json');
  expect(resolutionRequests[0]?.headers.authorization).toBeUndefined();
  expect(resolutionRequests[0]?.headers.cookie).toContain(`__Host-pinpop_access=${access}`);
  expect(resolutionRequests[0]?.headers.cookie).toContain(`__Host-pinpop_csrf=${csrf}`);
  expect(resolutionRequests[0]?.headers['x-pinpop-csrf']).toBe(csrf);
  expect(resolutionRequests[0]?.url).not.toContain('/api/v1/');
  expect(resolutionRequests[0]?.url).not.toContain('/api/place-candidate-resolutions');
});
