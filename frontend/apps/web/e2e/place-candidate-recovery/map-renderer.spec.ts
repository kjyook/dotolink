import { expect, test } from '@playwright/test';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
const ts = createRequire(process.cwd() + '/package.json')('typescript') as typeof import('typescript');
import { fakeSdk } from './fake-kakao-sdk';
import type { CandidateMapMarker } from '@pinpop/shared';
import type * as MapAdapter from '../../src/features/place-candidate-selection/kakao-map-sdk';
declare global {
  interface Window {
    candidateRenderer: typeof MapAdapter;
    renderer: ReturnType<typeof MapAdapter.createCandidateMap>;
    markers: CandidateMapMarker[];
    mapEvents: string[];
    __mapCalls: string[];
    staleMarker: HTMLButtonElement | null;
  }
}

const parentOrigin = `http://127.0.0.1:${process.env.PINPOP_BROWSER_TEST_PORT ?? 34131}`;
const source = readFileSync(
  process.cwd() + '/src/features/place-candidate-selection/kakao-map-sdk.ts',
  'utf8',
);
const compiled = ts.transpileModule(source, {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
}).outputText;
for (const count of [0, 1, 5])
  test(`direct SDK renderer ${count} markers, selection, resize and disposal`, async ({ page }) => {
    let loads = 0;
    await page.route('**/*', (route) =>
      new URL(route.request().url()).origin === parentOrigin ? route.continue() : route.abort(),
    );
    await page.route('https://dapi.kakao.com/v2/maps/sdk.js?*', (route) => {
      loads++;
      expect(route.request().headers().referer).toBe(`${parentOrigin}/`);
      expect(route.request().url()).not.toContain('libraries=');
      return route.fulfill({ contentType: 'text/javascript', body: fakeSdk });
    });
    await page.goto('/?private=not-for-sdk');
    await page.addScriptTag({
      content: `{ const exports = window.candidateRenderer = {}; ${compiled}\n }`,
    });
    await page.evaluate(async (count) => {
      const w = window;
      const renderer = w.candidateRenderer;
      const key = '0'.repeat(32);
      const [sdk, same] = await Promise.all([
        renderer.loadKakaoMapSdk(key),
        renderer.loadKakaoMapSdk(key),
      ]);
      if (sdk !== same) throw new Error('Duplicate SDK');
      const node = document.createElement('div');
      node.id = 'sdk-test';
      node.style.cssText = 'position:fixed;top:0;left:0;width:390px;height:300px;z-index:99999';
      document.body.append(node);
      w.mapEvents = [];
      w.renderer = renderer.createCandidateMap(node, sdk, (id: string) => w.mapEvents.push(id));
      w.markers = Array.from({ length: count }, (_, i) => ({
        id: `m${i}`,
        latitude: 35.8 + i / 100,
        longitude: 128.6,
      }));
      w.renderer.render(w.markers, null);
    }, count);
    const markers = page.locator('#sdk-test [data-marker-id]');
    await expect(markers).toHaveCount(count);
    if (count) {
      await markers.last().click();
      expect(await page.evaluate(() => window.mapEvents)).toEqual([`m${count - 1}`]);
      await page.evaluate((count) => {
        const w = window;
        w.staleMarker = document.querySelector<HTMLButtonElement>('[data-marker-id]');
        w.renderer.render(w.markers, `m${count - 1}`);
        w.staleMarker?.click();
      }, count);
      expect(await page.evaluate(() => window.mapEvents.length)).toBe(1);
      await expect(markers.last()).toHaveAttribute('data-selected', 'true');
      expect(await page.evaluate(() => window.__mapCalls)).toContain('pan');
    }
    await page.evaluate(() => {
      document.getElementById('sdk-test')!.style.width = '320px';
      window.renderer.fit();
    });
    await expect
      .poll(() =>
        page.evaluate(
          () => window.__mapCalls.filter((v: string) => v === 'resize').length,
        ),
      )
      .toBeGreaterThan(0);
    if (count > 1)
      expect(await page.evaluate(() => window.__mapCalls)).toContain('bounds');
    await page.evaluate(() => {
      const w = window;
      w.renderer.dispose();
      w.staleMarker?.click();
    });
    await expect(markers).toHaveCount(0);
    expect(await page.evaluate(() => window.mapEvents.length)).toBe(count ? 1 : 0);
    expect(loads).toBe(1);
  });
