import { readFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { renderToStaticMarkup } from 'react-dom/server';
import { chromium } from '@playwright/test';
import { describe, expect, it } from 'vitest';
import { parseSavedPlaceCardDetailDescriptionProjection } from '@pinpop/shared/saved-place-card-query';
import {
  createSavedPlaceCardDetailR26Fixtures,
  createSavedPlaceCardDetailClientState,
  projectSavedPlaceCardDetailPresentation,
} from '@pinpop/shared/saved-place-card-detail-client';
import { SavedPlaceCardDetailScreen } from './saved-place-card-detail-screen';
import { SavedPlaceCardDetailSheetScreen } from './saved-place-card-detail-sheet-screen';
import { projectWebDetailPresentation } from './web-detail-presentation';

const actualFlow = process.env.PINPOP_DESCRIPTION_FLOW_INTEGRATION === '1';
const response = (failed: boolean): unknown =>
  actualFlow
    ? JSON.parse(
        readFileSync(
          new URL(
            `../../../../../../backend/build/description-flow/${failed ? 'optional-failure' : 'success'}.json`,
            import.meta.url,
          ),
          'utf8',
        ),
      )
    : {
        schemaVersion: 'pinpop-saved-place-card-detail.v6',
        detail: createSavedPlaceCardDetailR26Fixtures().maximumKakao.response,
        mapFirstEnrichment: null,
      };

describe('natural description API to Shared to production screen', () => {
  it('preserves success/failure facts through the parser and both production screens', async () => {
    const pages: { html: string; paragraph: string | null }[] = [];
    for (const failed of [false, true]) {
      const parsed = parseSavedPlaceCardDetailDescriptionProjection(response(failed), 2);
      const presentation = projectSavedPlaceCardDetailPresentation(parsed, {
        currentEpochMs: Date.now(),
      });
      const state = {
        ...createSavedPlaceCardDetailClientState(1),
        phase: presentation.phase,
        canonicalCardId:
          parsed.schemaVersion === 'pinpop-saved-place-card-detail.v3'
            ? parsed.detail.card.id
            : parsed.card.id,
        presentation,
      };
      const props = {
        state,
        details: projectWebDetailPresentation(parsed),
        onAuthAction: () => {},
        onBack: () => {},
        onPlaceholder: () => {},
        onRetry: () => {},
        onToggle: () => {},
        favorite: { phase: 'loading' as const },
        onFavorite: () => {},
        visit: { phase: 'loading' as const },
        onVisitRetry: () => {},
      };
      const paragraph = presentation.naturalDescription ?? null;
      if (actualFlow) {
        expect(presentation.phase).toBe('READY');
        expect(parsed.mapFirstEnrichment?.facts).toHaveLength(4);
        expect(paragraph).toBe(failed ? null : '혼자 편하게 방문하기 좋은 카페예요.');
      }
      for (const html of [
        renderToStaticMarkup(<SavedPlaceCardDetailScreen {...props} />),
        renderToStaticMarkup(
          <SavedPlaceCardDetailSheetScreen {...props} visible categoryLabel="카페" />,
        ),
      ]) {
        expect(html.match(/aria-label="장소 설명"/g) ?? []).toHaveLength(
          paragraph === null ? 0 : 1,
        );
        expect(html).not.toContain('웹에서 찾은 정보');
        if (actualFlow) {
          expect(html).toContain('주차 불가');
          expect(html).toContain('미해결 후보');
        }
        pages.push({ html, paragraph });
      }
    }
    // Explicit feature integration consumes the genuine disposable owner-GET output.
    // The normal baseline remains deterministic and does not require an OS/browser installation.
    if (!actualFlow) return;
    const server = createServer((request, res) => {
      const index = Number(request.url?.slice(1));
      res.writeHead(200, {
        'Content-Type': 'text/html; charset=utf-8',
        'Cache-Control': 'no-store',
        'Content-Security-Policy': "default-src 'none'; style-src 'unsafe-inline'",
      });
      res.end(`<!doctype html><meta charset="utf-8">${pages[index]?.html ?? ''}`);
    });
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    let browser: Awaited<ReturnType<typeof chromium.launch>> | undefined;
    try {
      const address = server.address();
      if (address === null || typeof address === 'string')
        throw new Error('loopback address unavailable');
      const origin = `http://127.0.0.1:${address.port}`;
      browser = await chromium.launch({ channel: 'chrome', headless: true });
      const page = await browser.newPage({ viewport: { width: 390, height: 844 } });
      await page.route('**/*', (route) =>
        new URL(route.request().url()).origin === origin ? route.continue() : route.abort(),
      );
      for (const [index, entry] of pages.entries()) {
        await page.goto(`${origin}/${index}`);
        const section = page.locator('[aria-label="장소 설명"]');
        expect(await section.count()).toBe(entry.paragraph === null ? 0 : 1);
        if (entry.paragraph !== null) {
          expect(await section.locator('p').textContent()).toBe(entry.paragraph);
          expect(await section.locator('a,script,iframe').count()).toBe(0);
        }
      }
    } finally {
      await browser?.close();
      await new Promise<void>((resolve) => server.close(() => resolve()));
    }
  }, 30000);
});
