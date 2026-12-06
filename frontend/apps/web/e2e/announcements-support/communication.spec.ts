import { expect, test } from '@playwright/test';
import { writeFileSync } from 'node:fs';
import {
  ANN_ID,
  CSRF_B,
  ID,
  confirmOperation,
  fillSupport,
  installFixture,
  openSupport,
  privateMemoryOnly,
} from './fixture';
let origin = '';
test.beforeEach(({ baseURL }) => {
  origin = baseURL!;
});
const enabled = process.env.PINPOP_TEST_ANNOUNCEMENTS_SUPPORT === 'true';

test('default-off entry points and public shell perform no feature request', async ({
  page,
  context,
}) => {
  test.skip(enabled, 'Runs against a separately built default-off export');
  const f = await installFixture(context, origin);
  await page.goto('/announcements');
  await expect(page.getByText('공지사항을 준비하고 있어요.')).toBeVisible();
  expect(f.requests).toEqual([]);
  await page.goto('/me');
  await expect(page.getByRole('button', { name: '계정 관리', exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: '문의하기', exact: true })).toHaveCount(0);
  await expect(page.getByRole('button', { name: '공지사항', exact: true })).toHaveCount(0);
  expect(f.requests.filter((request) => !request.path.startsWith('/api/v1/auth/'))).toEqual([]);
});

test.describe('explicitly enabled communication UI', () => {
  test.skip(!enabled, 'Requires an explicit true/true synthetic test build');
  test('anonymous public list/detail/Back stays outside Auth and renders text safely', async ({
    page,
    context,
  }) => {
    const f = await installFixture(context, origin);
    f.state.authenticated = false;
    await page.goto('/announcements');
    await page.getByRole('button', { name: /새 공지/ }).click();
    await expect(page.getByText('<script>합성 텍스트</script>', { exact: false })).toBeVisible();
    await expect(page.locator('nav')).toHaveCount(0);
    expect(await page.locator('script').filter({ hasText: '합성 텍스트' }).count()).toBe(0);
    await privateMemoryOnly(page, [ANN_ID, '안내 본문']);
    await page.goBack();
    await expect(page.getByRole('button', { name: /새 공지/ })).toBeVisible();
    expect(f.requests.every((request) => request.path.startsWith('/api/v1/announcements'))).toBe(
      true,
    );
    expect(f.denied).toEqual([]);
  });
  test('public notices and the operator console keep controls reachable at 320px and 200 percent text', async ({
    page,
    context,
  }, testInfo) => {
    const f = await installFixture(context, origin);
    await page.setViewportSize({ width: 320, height: 844 });
    await page.goto('/announcements');
    await page.evaluate(() => {
      document.documentElement.style.fontSize = '200%';
    });
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(
      true,
    );
    await page.getByRole('button', { name: /새 공지/ }).click();
    await expect(page.getByText('<script>합성 텍스트</script>', { exact: false })).toBeVisible();
    await page.screenshot({ path: testInfo.outputPath('announcement-320-200-text.png') });
    await page.getByRole('button', { name: '공지 목록으로', exact: true }).click();
    await page.getByRole('button', { name: '새로고침', exact: true }).click();
    await page.getByRole('link', { name: '마이페이지로', exact: true }).click();
    await expect(page.getByRole('button', { name: '계정 관리', exact: true })).toBeVisible();
    await page.goto('/ops/support');
    await page.evaluate(() => {
      document.documentElement.style.fontSize = '200%';
    });
    await page.getByRole('button', { name: /합성 문의/ }).click();
    await expect(page.getByText(f.state.body, { exact: true })).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(
      true,
    );
    await page
      .getByRole('textbox', { name: '운영팀 답변', exact: true })
      .fill('확대 상태의 답변 초안');
    await page.getByRole('button', { name: '답변 게시 확인', exact: true }).click();
    await page.getByRole('button', { name: '돌아가기', exact: true }).click();
    await page.screenshot({ path: testInfo.outputPath('operator-320-200-text.png') });
    await page.getByRole('button', { name: '운영 상세 닫기', exact: true }).click();
    await page.getByRole('button', { name: '입력을 지우고 진행', exact: true }).click();
    await expect(page.getByRole('dialog')).toHaveCount(0);
  });
  test('public malformed success is Error, explicit retry may show Empty', async ({
    page,
    context,
  }) => {
    const f = await installFixture(context, origin);
    f.state.malformedPublic = true;
    await page.goto('/announcements');
    await expect(page.getByRole('main').getByRole('alert')).toBeVisible();
    f.state.malformedPublic = false;
    f.state.emptyPublic = true;
    await page.getByRole('button', { name: '다시 시도', exact: true }).click();
    await expect(page.getByText(/아직 등록된 공지가 없어요/)).toBeVisible();
  });
  test('inquiry receipt, own history, waiting/replied detail and explicit refresh', async ({
    page,
    context,
  }, testInfo) => {
    const f = await installFixture(context, origin);
    await openSupport(page);
    await fillSupport(page);
    await expect(page.getByText(/Discord에는 문의 제목과 내용을 전달해요/)).toBeVisible();
    await expect(page.getByText(/긴 내용은 일부만 표시돼요/)).toBeVisible();
    await expect(page.getByText(/90일 보관/).first()).toBeVisible();
    await expect(page.getByText(/발송된 알림은 자동 삭제되지 않아요/)).toBeVisible();
    await page.getByText(/Discord에는 문의 제목과 내용을 전달해요/).scrollIntoViewIfNeeded();
    await page.screenshot({ path: testInfo.outputPath('discord-inquiry-disclosure.png') });
    await page.getByRole('checkbox', { name: '진단 정보 첨부 (선택)' }).check();
    await page.getByRole('button', { name: '문의 보내기', exact: true }).click();
    await expect(page.getByRole('heading', { name: '문의 접수 완료', exact: true })).toBeVisible();
    expect(f.state.diagnostics).toEqual({
      platform: 'WEB',
      appVersion: null,
      buildVersion: null,
      osMajor: null,
      screen: 'MY_PAGE',
    });
    await page.getByRole('button', { name: '내 문의 확인', exact: true }).click();
    await page.getByRole('button', { name: /합성 문의/ }).click();
    await expect(page.getByRole('heading', { name: '답변을 기다리고 있어요' })).toBeVisible();
    f.state.reply = {
      body: '확인했습니다. 수정 내용을 안내드려요.',
      publishedAt: new Date().toISOString(),
      authorLabel: '운영팀',
    };
    await page.getByRole('button', { name: '상세 새로고침', exact: true }).click();
    await expect(page.getByText(f.state.reply.body)).toBeVisible();
    await privateMemoryOnly(page, [ID, '앱의 문의 작성 테스트입니다.', f.state.reply.body]);
    expect(f.requests.filter((request) => request.method === 'POST')).toHaveLength(1);
    expect(f.requests.some((request) => request.method === 'DELETE')).toBe(false);
    const post = f.requests.find((request) => request.method === 'POST')!;
    expect(post.headers['x-pinpop-csrf']).toBe('A'.repeat(43));
    expect(post.headers.authorization).toBeUndefined();
    expect(post.headers.referer).toBeUndefined();
    await page.getByRole('button', { name: '문의 닫기', exact: true }).click();
    await expect(page.getByRole('dialog')).toHaveCount(0);
  });
  test('dirty input survives list/detail and close confirmation; keyboard and 200% text remain usable at 320px', async ({
    page,
    context,
  }) => {
    await installFixture(context, origin);
    await page.setViewportSize({ width: 320, height: 844 });
    await openSupport(page);
    await page.evaluate(() => {
      document.documentElement.style.fontSize = '200%';
    });
    await fillSupport(page, '남길 초안', '입력 보존과 키보드 확인');
    const dialog = page.getByRole('dialog');
    await expect(dialog).toBeVisible();
    await page.getByRole('combobox', { name: '문의 유형' }).focus();
    await page.keyboard.press('Tab');
    await expect(page.getByLabel(/^제목/)).toBeFocused();
    await page.keyboard.press('Tab');
    await expect(page.getByLabel(/^내용/)).toBeFocused();
    for (let i = 0; i < 12; i++) {
      await page.keyboard.press('Tab');
      expect(await page.evaluate(() => !!document.activeElement?.closest('[role="dialog"]'))).toBe(
        true,
      );
    }
    expect(
      await page.evaluate(() =>
        Array.from(document.body.children)
          .filter((el) => el instanceof HTMLElement && !el.hasAttribute('data-product-sheet-root'))
          .every((el) => el.hasAttribute('inert')),
      ),
    ).toBe(true);
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(
      true,
    );
    await page.getByRole('button', { name: '내 문의', exact: true }).click();
    await page.getByRole('button', { name: /합성 문의/ }).click();
    await page.getByRole('button', { name: '문의 작성', exact: true }).click();
    await expect(page.getByLabel(/^내용/)).toHaveValue('입력 보존과 키보드 확인');
    await page.getByRole('button', { name: '문의 닫기', exact: true }).click();
    await expect(page.getByRole('heading', { name: '작성한 내용을 지울까요?' })).toBeVisible();
    await page.getByRole('button', { name: '계속 작성하기', exact: true }).click();
    await page.keyboard.press('Escape');
    await page.getByRole('button', { name: '내용을 지우고 닫기', exact: true }).click();
    await expect(dialog).toHaveCount(0);
    await expect(page.getByRole('button', { name: '문의하기', exact: true })).toBeFocused();
    expect(await page.evaluate(() => document.body.style.overflow)).not.toBe('hidden');
  });
  test('200 percent equivalent viewport reflow keeps inquiry actions reachable at 390 physical pixels', async ({
    page,
    context,
  }, testInfo) => {
    const f = await installFixture(context, origin);
    await openSupport(page);
    await page.screenshot({ path: testInfo.outputPath('inquiry-390.png') });
    const cdp = await context.newCDPSession(page);
    // 390 physical pixels / 2 zoom => 195 layout CSS pixels. Unlike CSS zoom
    // on the root, this also halves the CSS viewport used by dvh/fixed sheets.
    await cdp.send('Emulation.setDeviceMetricsOverride', {
      width: 195,
      height: 422,
      deviceScaleFactor: 2,
      mobile: false,
    });
    expect(await page.evaluate(() => ({ width: innerWidth, dpr: devicePixelRatio }))).toEqual({
      width: 195,
      dpr: 2,
    });
    await fillSupport(page, '확대 문의', '좁은 화면에서도 접수할 수 있어요.');
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(
      true,
    );
    const metrics = await page.evaluate(() => ({
      width: innerWidth,
      height: innerHeight,
      dpr: devicePixelRatio,
    }));
    expect(metrics).toEqual({ width: 195, height: 422, dpr: 2 });
    await testInfo.attach('200-percent-viewport-metrics', {
      body: JSON.stringify(metrics),
      contentType: 'application/json',
    });
    const capture = await cdp.send('Page.captureScreenshot', {
      format: 'png',
      captureBeyondViewport: false,
    });
    writeFileSync(
      testInfo.outputPath('inquiry-200-percent-viewport.png'),
      Buffer.from(capture.data, 'base64'),
    );
    expect(await page.evaluate(() => innerWidth)).toBe(195);
    await page.getByRole('button', { name: '문의 보내기', exact: true }).click();
    await expect(page.getByRole('heading', { name: '문의 접수 완료', exact: true })).toBeVisible();
    await page.getByRole('button', { name: '내 문의 확인', exact: true }).click();
    await page.getByRole('button', { name: /확대 문의/ }).click();
    await page.getByRole('button', { name: '문의 닫기', exact: true }).click();
    await expect(page.getByRole('dialog')).toHaveCount(0);
    expect(f.requests.filter((request) => request.method === 'POST')).toHaveLength(1);
  });
  test('unknown submission preserves exact body/key through close and CSR public trip without automatic repost', async ({
    page,
    context,
  }) => {
    const f = await installFixture(context, origin);
    f.state.unknownCreates = 1;
    await openSupport(page);
    await fillSupport(page, '유실 응답 테스트', '같은 요청으로만 복구');
    await page.getByRole('button', { name: '문의 보내기', exact: true }).click();
    await expect(
      page.getByRole('button', { name: '같은 내용으로 접수 결과 확인', exact: true }),
    ).toBeVisible();
    await page.getByRole('button', { name: '문의 닫기', exact: true }).click();
    await page.getByRole('button', { name: '공지사항', exact: true }).click();
    await expect(page.getByRole('button', { name: /새 공지/ })).toBeVisible();
    await page.getByRole('link', { name: '마이페이지로', exact: true }).click();
    await page.getByRole('button', { name: '문의하기', exact: true }).click();
    await expect(page.getByLabel(/^내용/)).toHaveValue('같은 요청으로만 복구');
    expect(f.requests.filter((request) => request.method === 'POST')).toHaveLength(1);
    await page.getByRole('button', { name: '같은 내용으로 접수 결과 확인', exact: true }).click();
    await expect(page.getByRole('heading', { name: '문의 접수 완료', exact: true })).toBeVisible();
    const posts = f.requests.filter((request) => request.method === 'POST');
    expect(posts).toHaveLength(2);
    expect(posts[1]!.body).toBe(posts[0]!.body);
    expect(posts[1]!.headers['idempotency-key']).toBe(posts[0]!.headers['idempotency-key']);
    expect(f.requests.filter((request) => request.path.endsWith('/bootstrap'))).toHaveLength(1);
  });
  test('late fresh /me does not reopen a preparation that the user closed', async ({
    page,
    context,
  }) => {
    const f = await installFixture(context, origin);
    await page.goto('/me');
    await expect(page.getByRole('button', { name: '문의하기', exact: true })).toBeVisible();
    f.state.delayMe = true;
    await page.getByRole('button', { name: '문의하기', exact: true }).click();
    await expect(page.getByText('로그인 상태를 확인하고 있어요.')).toBeVisible();
    await page.getByRole('button', { name: '닫기', exact: true }).click();
    f.releaseMe();
    await page.getByRole('button', { name: '공지사항', exact: true }).click();
    await expect(page.getByRole('button', { name: /새 공지/ })).toBeVisible();
    await page.goBack();
    await expect(page.getByRole('button', { name: '문의하기', exact: true })).toBeVisible();
    await expect(page.getByRole('dialog')).toHaveCount(0);
    expect(f.requests.some((request) => request.path.startsWith('/api/v1/support/'))).toBe(false);
  });
  test('observed owner replacement erases a previous pending receipt and allows a clean successor draft', async ({
    page,
    context,
  }) => {
    const f = await installFixture(context, origin);
    f.state.delayCreate = true;
    await openSupport(page);
    await fillSupport(page, '이전 계정 제목', '이전 계정 비공개 원문');
    await page.getByRole('button', { name: '문의 보내기', exact: true }).click();
    await expect
      .poll(() => f.requests.filter((request) => request.method === 'POST').length)
      .toBe(1);
    await page.evaluate((cookie) => {
      (
        window as typeof window & { __setCommunicationCookie(next: string): void }
      ).__setCommunicationCookie('__Host-pinpop_csrf=' + cookie);
      window.dispatchEvent(new Event('focus'));
    }, CSRF_B);
    await expect(page.getByRole('dialog')).toHaveCount(0);
    await page.getByRole('button', { name: '문의하기', exact: true }).click();
    await expect(page.getByLabel(/^내용/)).toHaveValue('');
    f.releaseCreate();
    await expect(page.getByRole('heading', { name: '문의 접수 완료', exact: true })).toHaveCount(0);
    await expect(page.getByLabel(/^내용/)).toHaveValue('');
    await expect(page.getByText('이전 계정 비공개 원문', { exact: true })).toHaveCount(0);
  });
  test('normal accounts see no operator data; support.read receives read-only detail', async ({
    page,
    context,
  }) => {
    const f = await installFixture(context, origin);
    f.state.capabilities = [];
    await page.goto('/ops/support');
    await expect(page.getByText('이 계정에는 운영 권한이 없어요.')).toBeVisible();
    expect(f.requests.some((request) => request.path.includes('/ops/support/tickets'))).toBe(false);
    f.state.capabilities = ['support.read'];
    await page.getByRole('button', { name: '권한 다시 확인', exact: true }).click();
    await page.getByRole('button', { name: /합성 문의/ }).click();
    await expect(page.getByText('문의 원문은 앱에서만 확인해요.')).toBeVisible();
    await expect(page.getByRole('button', { name: '운영 확인 처리', exact: true })).toHaveCount(0);
    await expect(page.getByRole('textbox', { name: '운영팀 답변', exact: true })).toHaveCount(0);
    await expect(page.getByRole('button', { name: '알림 재전송 확인', exact: true })).toHaveCount(
      0,
    );
    expect(f.requests.filter((request) => request.method !== 'GET')).toEqual([]);
  });
  test('operator explicitly acknowledges, publishes one reply, and separately retries a failed notification', async ({
    page,
    context,
  }) => {
    const f = await installFixture(context, origin);
    await page.goto('/ops/support');
    await page.getByRole('button', { name: /합성 문의/ }).click();
    expect(f.state.reviewed).toBe(false);
    await page.getByRole('button', { name: '운영 확인 처리', exact: true }).click();
    expect(f.state.reviewed).toBe(false);
    await confirmOperation(page);
    await expect(page.getByText(/최초 확인/)).toBeVisible();
    await page.getByRole('textbox', { name: '운영팀 답변', exact: true }).fill('운영 답변 게시');
    await page.getByRole('button', { name: '답변 게시 확인', exact: true }).click();
    expect(f.state.reply).toBeNull();
    await confirmOperation(page);
    await expect(page.getByText('운영 답변 게시', { exact: true })).toBeVisible();
    await expect(page.getByRole('textbox', { name: '운영팀 답변', exact: true })).toHaveCount(0);
    expect(f.state.retryCount).toBe(0);
    await page.getByRole('button', { name: '알림 재전송 확인', exact: true }).click();
    expect(f.state.retryCount).toBe(0);
    await confirmOperation(page);
    await expect(page.getByText(/^알림 전송 완료 · 전체 7\/9회 · 수동 1\/3회$/)).toBeVisible();
    expect(f.state.retryCount).toBe(1);
    await privateMemoryOnly(page, [ID, '운영 답변 게시', f.state.body]);
    expect(f.requests.filter((request) => request.path.endsWith('/reply'))).toHaveLength(1);
    expect(f.requests.some((request) => request.method === 'DELETE')).toBe(false);
  });
  test('unknown operator reply survives close and CSR route hide, then replays only the original body/key', async ({
    page,
    context,
  }) => {
    const f = await installFixture(context, origin);
    f.state.unknownReplies = 1;
    await page.goto('/ops/support');
    await page.getByRole('button', { name: /합성 문의/ }).click();
    await page.getByRole('textbox', { name: '운영팀 답변', exact: true }).fill('결과 복구용 답변');
    await page.getByRole('button', { name: '답변 게시 확인', exact: true }).click();
    await confirmOperation(page);
    await expect(
      page.getByRole('button', { name: '같은 요청으로 결과 확인', exact: true }).last(),
    ).toBeVisible();
    await page.getByRole('button', { name: '운영 상세 닫기', exact: true }).click();
    await expect(page.getByRole('dialog')).toHaveCount(0);
    await page.getByRole('link', { name: '마이페이지로', exact: true }).click();
    await expect(page.getByRole('button', { name: '계정 관리', exact: true })).toBeVisible();
    await page.goBack();
    await expect(
      page.getByRole('button', { name: '같은 요청으로 결과 확인', exact: true }).last(),
    ).toBeVisible();
    expect(f.requests.filter((request) => request.path.endsWith('/reply'))).toHaveLength(1);
    await page.getByRole('button', { name: '같은 요청으로 결과 확인', exact: true }).last().click();
    await expect(
      page.getByRole('button', { name: '같은 요청으로 결과 확인', exact: true }),
    ).toHaveCount(0);
    const posts = f.requests.filter((request) => request.path.endsWith('/reply'));
    expect(posts).toHaveLength(2);
    expect(posts[1]!.body).toBe(posts[0]!.body);
    expect(posts[1]!.headers['idempotency-key']).toBe(posts[0]!.headers['idempotency-key']);
    expect(f.state.reviewed).toBe(false);
    expect(f.state.retryCount).toBe(0);
  });
  test('revoked capability blocks the confirmed write and clears operator data without logging out', async ({
    page,
    context,
  }) => {
    const f = await installFixture(context, origin);
    await page.goto('/ops/support');
    await page.getByRole('button', { name: /합성 문의/ }).click();
    await page
      .getByRole('textbox', { name: '운영팀 답변', exact: true })
      .fill('회수된 권한의 답변');
    await page.getByRole('button', { name: '답변 게시 확인', exact: true }).click();
    f.state.capabilities = [];
    await confirmOperation(page);
    await expect(page.getByText('이 계정에는 운영 권한이 없어요.')).toBeVisible();
    await expect(page.getByRole('dialog')).toHaveCount(0);
    expect(f.requests.some((request) => request.path.endsWith('/reply'))).toBe(false);
    expect(f.state.authenticated).toBe(true);
  });
  test('announcement draft, explicit publication/withdrawal and revision conflict retain input', async ({
    page,
    context,
  }) => {
    const f = await installFixture(context, origin);
    await page.goto('/ops/support');
    await page.getByRole('button', { name: '공지 관리', exact: true }).click();
    await page.getByRole('button', { name: '새 공지 작성', exact: true }).click();
    await page.getByLabel(/^공지 제목/).fill('새로운 공지 초안');
    await page.getByLabel(/^공지 본문/).fill('공지 초안 본문');
    await page.getByRole('button', { name: '공지 저장 확인', exact: true }).click();
    await confirmOperation(page);
    await page.getByRole('button', { name: /초안 · 공지 · 수정 1 새로운 공지 초안/ }).click();
    await expect(page.getByText('초안 · 수정 1', { exact: true })).toBeVisible();
    expect(f.state.notice.status).toBe('DRAFT');
    await page.getByRole('button', { name: '공지 발행 확인', exact: true }).click();
    await confirmOperation(page);
    await page.getByRole('button', { name: /게시 중 · 공지 · 수정 2 새로운 공지 초안/ }).click();
    await expect(page.getByText('게시 중 · 수정 2', { exact: true })).toBeVisible();
    await page.getByLabel(/^공지 제목/).fill('충돌 후 보존할 수정안');
    f.state.conflict = true;
    await page.getByRole('button', { name: '공지 저장 확인', exact: true }).click();
    await confirmOperation(page);
    await expect(page.getByLabel(/^공지 제목/)).toHaveValue('충돌 후 보존할 수정안');
    await expect(page.getByRole('button', { name: '공지 저장 확인', exact: true })).toBeDisabled();
    await page.getByRole('button', { name: '최신본 다시 불러오기', exact: true }).click();
    await page.getByRole('button', { name: '입력을 지우고 진행', exact: true }).click();
    await expect(page.getByLabel(/^공지 제목/)).toHaveValue('다른 운영자의 최신본');
    await page.getByRole('button', { name: '게시 취소 확인', exact: true }).click();
    await confirmOperation(page);
    await expect(
      page.getByRole('button', { name: /게시 취소 · 공지 · 수정 4 다른 운영자의 최신본/ }),
    ).toBeVisible();
    expect(f.state.notice.status).toBe('WITHDRAWN');
    expect(
      f.requests
        .filter((request) => request.method === 'PATCH')
        .map((request) => JSON.parse(request.body!).expectedRevision),
    ).toEqual([1, 2, 3]);
  });
  test('unauthenticated and policy-restricted private entry remain behind the existing Auth gate', async ({
    page,
    context,
  }) => {
    const f = await installFixture(context, origin);
    f.state.authenticated = false;
    await page.goto('/me');
    await expect(page.getByRole('button', { name: /카카오로/ })).toBeVisible();
    expect(
      f.requests.some(
        (request) =>
          request.path.startsWith('/api/v1/support/') || request.path.startsWith('/api/v1/ops/'),
      ),
    ).toBe(false);
    f.state.authenticated = true;
    f.state.policyRequired = true;
    await page.goto('/ops/support');
    await expect(
      page.getByRole('heading', { name: '변경된 약관 동의', exact: true }),
    ).toBeVisible();
    expect(f.requests.some((request) => request.path.startsWith('/api/v1/ops/'))).toBe(false);
  });
});
