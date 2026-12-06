import { expect, test } from '@playwright/test';
import { execFileSync } from 'node:child_process';
import { resolve } from 'node:path';
let bundle = '';
test.beforeAll(() => {
  bundle = execFileSync(
    process.execPath,
    [resolve('e2e/announcements-support/build-sheet-host.mjs')],
    { encoding: 'utf8', maxBuffer: 8 * 1024 * 1024 },
  );
});
async function install(page: import('@playwright/test').Page) {
  await page.setContent('<div id="host"></div><button id="outside">배경</button>');
  await page.addScriptTag({ content: bundle });
  await page.getByRole('button', { name: '첫 창 열기', exact: true }).click();
}
test('actual ProductSheet contains select/textarea Tab and restores focus after normal nested close', async ({
  page,
}) => {
  await install(page);
  await page.getByRole('button', { name: '중첩 열기', exact: true }).click();
  await page.getByRole('combobox', { name: '중첩 선택' }).focus();
  await page.keyboard.press('Tab');
  await expect(page.getByRole('textbox', { name: '중첩 입력' })).toBeFocused();
  await page.keyboard.press('Shift+Tab');
  await expect(page.getByRole('combobox', { name: '중첩 선택' })).toBeFocused();
  await page.keyboard.press('Shift+Tab');
  await expect(page.getByRole('button', { name: '중첩 닫기', exact: true })).toBeFocused();
  await page.keyboard.press('Tab');
  await expect(page.getByRole('combobox', { name: '중첩 선택' })).toBeFocused();
  expect(await page.locator('#outside').evaluate((node) => (node as HTMLElement).inert)).toBe(true);
  await page.keyboard.press('Escape');
  await expect(page.getByRole('button', { name: '중첩 열기', exact: true })).toBeFocused();
  expect(await page.evaluate(() => document.body.style.overflow)).toBe('hidden');
  await page.getByRole('button', { name: '첫 창 닫기', exact: true }).click();
  await expect(page.locator('#sheet-origin')).toBeFocused();
  expect(await page.locator('#outside').evaluate((node) => (node as HTMLElement).inert)).toBe(
    false,
  );
});
test('out-of-order lower cleanup keeps the top lease and restores the connected origin after final close', async ({
  page,
}) => {
  await install(page);
  await page.getByRole('button', { name: '중첩 열기', exact: true }).click();
  await page.evaluate(() => (window as typeof window & { removeOuter(): void }).removeOuter());
  await expect(page.getByRole('dialog', { name: '중첩 창', exact: true })).toBeVisible();
  expect(await page.evaluate(() => document.body.style.overflow)).toBe('hidden');
  await page.evaluate(() => {
    const node = document.createElement('button');
    node.id = 'late-background';
    node.textContent = '늦은 배경';
    document.body.append(node);
  });
  await expect
    .poll(() => page.locator('#late-background').evaluate((node) => (node as HTMLElement).inert))
    .toBe(true);
  await page.keyboard.press('Tab');
  expect(await page.evaluate(() => !!document.activeElement?.closest('[role="dialog"]'))).toBe(
    true,
  );
  await page.getByRole('button', { name: '중첩 닫기', exact: true }).click();
  await expect(page.locator('#sheet-origin')).toBeFocused();
  expect(await page.evaluate(() => document.body.style.overflow)).not.toBe('hidden');
  expect(
    await page.locator('#late-background').evaluate((node) => (node as HTMLElement).inert),
  ).toBe(false);
});

test('mixed isolation restores original inert/aria values when the last opt-in lower lease leaves first', async ({
  page,
}) => {
  await page.setContent(
    '<div id="host"></div><button id="outside" aria-hidden="false">배경</button><div id="original-inert" inert aria-hidden="true">원래 차단</div>',
  );
  await page.addScriptTag({ content: bundle });
  await page.evaluate(() => {
    Object.assign(window, { unisolatedInner: true });
  });
  await page.getByRole('button', { name: '첫 창 열기', exact: true }).click();
  await page.getByRole('button', { name: '중첩 열기', exact: true }).click();
  expect(await page.locator('#outside').evaluate((node) => (node as HTMLElement).inert)).toBe(true);
  await page.evaluate(() => (window as typeof window & { removeOuter(): void }).removeOuter());
  await expect
    .poll(() => page.locator('#outside').evaluate((node) => (node as HTMLElement).inert))
    .toBe(false);
  await expect(page.locator('#outside')).toHaveAttribute('aria-hidden', 'false');
  expect(
    await page.locator('#original-inert').evaluate((node) => (node as HTMLElement).inert),
  ).toBe(true);
  await expect(page.locator('#original-inert')).toHaveAttribute('aria-hidden', 'true');
  expect(await page.evaluate(() => document.body.style.overflow)).toBe('hidden');
  await page.keyboard.press('Tab');
  expect(await page.evaluate(() => !!document.activeElement?.closest('[role="dialog"]'))).toBe(
    true,
  );
  await page.getByRole('button', { name: '중첩 닫기', exact: true }).click();
  await expect(page.locator('#sheet-origin')).toBeFocused();
  await expect(page.locator('#outside')).toHaveAttribute('aria-hidden', 'false');
  expect(
    await page.locator('#original-inert').evaluate((node) => (node as HTMLElement).inert),
  ).toBe(true);
});
