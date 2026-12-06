import { expect, test, type Page, type Route } from '@playwright/test';
import type { MixedSavedPlaceCardBatchRequest } from '@pinpop/shared/saved-place-card';
import base from '../place-candidate-selection-v3/fixtures/hero-source-title.json';

const source = base.input.normalizedUrl;
const proof = base.saveProof;
const cardIds = ['10000000-0000-4000-8000-000000000210', '10000000-0000-4000-8000-000000000211', '10000000-0000-4000-8000-000000000212'];
const oldText = '기존 소개 '.repeat(40).trim();
const newText = '새 소개 '.repeat(50).trim();
const json = (route: Route, value: unknown, status = 200) => route.fulfill({ status, contentType: status === 200 ? 'application/json' : 'application/problem+json', body: JSON.stringify(value) });

async function setup(page: Page, conflictCount: number) {
  const origin = `http://127.0.0.1:${process.env.PINPOP_BROWSER_TEST_PORT ?? 34131}`;
  await page.context().addInitScript(() => Object.defineProperty(Document.prototype, 'cookie', {
    configurable: true, get: () => `__Host-pinpop_csrf=${'A'.repeat(43)}`, set: () => undefined,
  }));
  await page.context().route('**/*', route => new URL(route.request().url()).origin === origin ? route.continue() : route.abort());
  await page.route('**/api/v1/auth/**', route => {
    const path = new URL(route.request().url()).pathname;
    if (path.endsWith('/bootstrap')) return json(route, { schemaVersion: '1', provider: 'kakao', enabled: true, channelReady: true,
      policy: { termsVersion: 'terms-v1', privacyVersion: 'privacy-v1', termsPath: '/legal/terms/terms-v1', privacyPath: '/legal/privacy/privacy-v1' } });
    if (path.endsWith('/me')) return json(route, { schemaVersion: '1', state: 'authenticated', provider: 'kakao', policyAcceptanceRequired: false });
    return json(route, { type: 'https://pinpop.example/problems/auth', title: 'Authentication request failed', status: 401, code: 'AUTH_SIGNUP_CONTINUATION_INVALID', retryable: false }, 401);
  });
  // A real mixed selection reaches the comparison flow in both the legacy
  // default build and the opt-in quality build, without changing either flag.
  const legacy = structuredClone(base);
  const third = structuredClone(legacy.places[0]!);
  third.placeContextId = 'pc-3';
  const thirdName = '추가 합성 장소';
  const start = [...legacy.document.caption.text!].length + 1;
  legacy.document.caption.text += `\n${thirdName}`;
  legacy.document.caption.byteLength = new TextEncoder().encode(legacy.document.caption.text!).byteLength;
  third.placeName = { value: thirdName, evidence: { channel: 'CAPTION', quote: thirdName, startCodePoint: start, endCodePoint: start + [...thirdName].length }, warningCodes: [] };
  third.lookup.candidates = [{ ...third.lookup.candidates[0]!, candidateId: 'kc-3-1', providerPlaceId: '3101', placeName: '합성 추가 장소', placeUrl: 'https://place.map.kakao.com/3101' }];
  legacy.places.push(third);
  const searchId = '00000000-0000-4000-8000-000000000210';
  const manualId = `ms:${searchId}:kakao:3102`;
  const searchProof = `ppsp1.test.${'A'.repeat(16)}.${'B'.repeat(40)}`;
  await page.route('**/api/v2/place-searches', route => json(route, {
    schemaVersion: 'place-manual-search.v1', searchId, status: 'FOUND', searchProof,
    expiresAt: new Date(Date.now() + 300000).toISOString(),
    candidates: [{ ...third.lookup.candidates[0]!, candidateId: manualId, providerPlaceId: '3102', placeName: '합성 직접 찾은 장소', placeUrl: 'https://place.map.kakao.com/3102' }],
  }));
  const wire = { ...structuredClone(legacy), schemaVersion: 'instagram-place-candidate-resolution.v4',
    processingPolicy: 'PUBLIC_URL_SOURCE_ENTRY_ADDRESS_RECOVERY_V1', sourcePresentation: { status: 'NOT_STATED', title: null, tags: [] },
    document: { ...legacy.document, previewImageUrl: null }, recovery: { reason: 'NONE', nextAction: 'NONE' },
    places: legacy.places.map(row => ({ ...row, identityKind: 'NAMED', sourceInformation: { summary: newText, keywords: [], mentionedItems: [] },
      recovery: { reason: 'NONE', nextAction: 'NONE' }, lookup: { ...row.lookup, regionPolicyVersion: 'korean-admin-region-v2' },
      effectiveRegion: null })), };
  // Both production build profiles keep their own strict response schema.
  await page.route('**/api/v2/place-candidate-resolutions', route => json(route, structuredClone(legacy)));
  await page.route('**/api/v2/place-candidate-resolutions/quality', route => json(route, wire));
  let ids: string[] = [];
  let comparisons = 0;
  await page.route('**/api/v2/place-selection-proofs', route => {
    const request = route.request().postDataJSON();
    expect(request.selections).toHaveLength(3);
    expect(request.selections[2]).toEqual({ origin: 'MANUAL', candidateId: manualId });
    expect(request.manualSearchProofs).toEqual([searchProof]);
    ids = request.selections.map((s: { candidateId: string }) => s.candidateId);
    return json(route, { schemaVersion: 'place-selection-proof.v1', saveProof: proof, expiresAt: new Date(Date.now() + 300000).toISOString(), selectedCandidateIds: ids });
  });
  await page.route('**/api/v2/saved-place-cards/source-information-comparisons', route => {
    comparisons++;
    expect(route.request().postDataJSON().selectedCandidateIds).toEqual(ids);
    return json(route, { schemaVersion: 'saved-place-source-information-comparison.v1', items: ids.map((candidateId, i) => ({
      candidateId, expectedCardId: i < conflictCount ? cardIds[i] : null, expectedRevision: i < conflictCount ? 2 : null,
      action: i < conflictCount ? 'CHOOSE' : 'NEW', existingInformation: i < conflictCount ? { sourceUrl: 'https://www.instagram.com/p/OldPost/', summary: oldText, displayTexts: ['기존 키워드'] } : null,
      incomingInformation: i === 2 ? null : { sourceUrl: source, summary: newText, displayTexts: ['새 키워드'] },
    })) });
  });
  const saves: MixedSavedPlaceCardBatchRequest[] = [];
  let finish!: () => void;
  const saved = new Promise<void>(resolve => { finish = resolve; });
  await page.route('**/api/v2/saved-place-cards/batch', async route => {
    saves.push(route.request().postDataJSON());
    await saved;
    await json(route, { schemaVersion: 'saved-place-card-batch.v1', items: ids.map((_, selectionIndex) => ({ selectionIndex, cardId: cardIds[selectionIndex], outcome: 'SOURCE_ATTACHED', revision: 3 })) });
  });
  await page.goto('/');
  await page.getByRole('button', { name: '정보 추출', exact: true }).click();
  await page.getByRole('textbox', { name: 'Instagram URL' }).fill(source);
  await page.getByRole('button', { name: '추출하기', exact: true }).click();
  await expect(page).toHaveURL('/place-candidate-selection');
  for (const name of ['성수 테스트 카페', '홍대 테스트 식당']) {
    const button = page.getByRole('button', { name: `${name} 후보 선택`, exact: true })
      .or(page.getByRole('button', { name: `${name} 후보 선택 해제`, exact: true }));
    await expect(button).toBeVisible();
    if (await button.getAttribute('aria-pressed') === 'false') await button.click();
    await expect(button).toHaveAttribute('aria-pressed', 'true');
  }
  await page.getByRole('listitem', { name: '추가 합성 장소 후보 그룹', exact: true }).getByRole('button', { name: '직접 찾기', exact: true }).click();
  await page.getByRole('option', { name: /합성 직접 찾은 장소/ }).click();
  await page.getByRole('button', { name: '이 장소 선택하기', exact: true }).click();
  await page.getByRole('button', { name: '이 장소로 바꾸기', exact: true }).click();
  await page.getByRole('button', { name: /3곳 저장하기/ }).click();
  return { saves, finish, comparisons: () => comparisons };
}
for (const width of [320, 390, 480]) test(`side-by-side comparison and final save at ${width}px`, async ({ page }, info) => {
  await page.setViewportSize({ width, height: 844 });
  const flow = await setup(page, 1);
  const dialog = page.getByRole('dialog', { name: '게시글 정보 선택' });
  await expect(dialog).toBeVisible();
  await expect(dialog.getByRole('button', { name: '선택한 정보로 저장', exact: true })).toBeDisabled();
  await expect(dialog.getByRole('button', { name: '모두 새 정보로 저장' })).toHaveCount(0);
  await expect(dialog.getByText(oldText, { exact: true })).toBeAttached();
  await expect(dialog.getByText(newText, { exact: true })).toBeAttached();
  const cards = await dialog.locator('article').evaluateAll(nodes => nodes.map(n => { const b = n.getBoundingClientRect(); return { x: b.x, width: b.width, right: b.right }; }));
  expect(cards[0]!.width).toBeCloseTo(cards[1]!.width, 0); expect(cards[0]!.right).toBeLessThan(cards[1]!.x);
  expect(cards[1]!.right).toBeLessThanOrEqual(width);
  await dialog.getByRole('link', { name: '새 게시글 보기' }).scrollIntoViewIfNeeded();
  expect((await dialog.getByRole('link', { name: '새 게시글 보기' }).boundingBox())!.height).toBeGreaterThanOrEqual(44);
  await expect(dialog.getByRole('button', { name: '선택한 정보로 저장', exact: true })).toBeInViewport();
  await page.screenshot({ path: info.outputPath(`compare-${width}.png`) });
  await dialog.getByRole('radio', { name: '새 게시글 속 정보 선택' }).click();
  await dialog.getByRole('button', { name: '선택한 정보로 저장', exact: true }).click();
  await expect.poll(() => flow.saves.length).toBe(1);
  expect(flow.saves[0]!.selections.map(s => s.origin === 'KAKAO_VERIFIED' ? s.sourceInformationChoice.decision : null)).toEqual(['USE_INCOMING', 'AUTO', 'AUTO']);
  await expect(page).toHaveURL('/place-candidate-selection');
  flow.finish();
  await expect(page).not.toHaveURL('/place-candidate-selection');
});

test('all-new replaces earlier KEEP at the last comparison without another confirmation', async ({ page }) => {
  const flow = await setup(page, 2);
  const dialog = page.getByRole('dialog', { name: '게시글 정보 선택' });
  await dialog.getByRole('radio', { name: '기존 게시글 속 정보 선택' }).click();
  await dialog.getByRole('button', { name: '적용하고 다음', exact: true }).click();
  expect(flow.saves).toHaveLength(0);
  await expect(dialog.getByText('정보 선택 2 / 2')).toBeVisible();
  await expect(dialog.getByText('충돌 2곳을 모두 새 정보로 저장해요', { exact: false })).toBeVisible();
  await expect(dialog.getByRole('button', { name: '선택한 정보로 저장' })).toBeDisabled();
  await dialog.getByRole('button', { name: '모두 새 정보로 저장', exact: true }).click();
  await expect.poll(() => flow.saves.length).toBe(1);
  expect(flow.saves[0]!.selections.map(s => s.origin === 'KAKAO_VERIFIED' ? s.sourceInformationChoice.decision : null)).toEqual(['USE_INCOMING', 'USE_INCOMING', 'AUTO']);
  flow.finish(); await expect(page).not.toHaveURL('/place-candidate-selection');
});

test('Escape restores the result and focus with no save; opening again discards the previous choice', async ({ page }) => {
  const flow = await setup(page, 2);
  const dialog = page.getByRole('dialog', { name: '게시글 정보 선택' });
  await dialog.getByRole('radio', { name: '기존 게시글 속 정보 선택' }).click();
  await page.keyboard.press('Escape');
  await expect(dialog).toBeHidden(); expect(flow.saves).toHaveLength(0);
  const save = page.getByRole('button', { name: /3곳 저장하기/ });
  await expect(save).toBeFocused(); await save.click();
  await expect(dialog).toBeVisible(); await expect(dialog.getByRole('radio').first()).toHaveAttribute('aria-checked', 'false');
  expect(flow.comparisons()).toBe(2); flow.finish();
});
