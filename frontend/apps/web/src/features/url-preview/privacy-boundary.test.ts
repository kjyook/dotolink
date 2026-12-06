import { readFileSync } from 'node:fs';
import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';

import { describe, expect, it, vi } from 'vitest';

vi.mock('next/navigation', () => ({
  useRouter: () => ({ push: vi.fn() }),
}));
vi.mock('next/link', () => ({ default: 'mock-link' }));
vi.mock('@/components/ui', () => ({
  Button: 'mock-button',
  Surface: 'mock-surface',
  Text: 'mock-text',
}));
vi.mock('../auth', () => ({
  useAuth: () => ({ currentPrincipalEpoch: () => 1 }),
}));

import { UrlPreviewScreen } from './url-preview-screen';

const screenSource = readFileSync(new URL('./url-preview-screen.tsx', import.meta.url), 'utf8');
const requestSource = readFileSync(new URL('./preview-request.ts', import.meta.url), 'utf8');

describe('Web preview privacy and production fixture boundary', () => {
  it('keeps the prerendered form from serializing or autocompleting the raw URL', () => {
    const markup = renderToStaticMarkup(createElement(UrlPreviewScreen));
    const input = markup.match(/<input[^>]*id="url-preview-input"[^>]*>/)?.[0];

    expect(markup).toContain('<form');
    expect(input).toBeDefined();
    expect(input).not.toContain('name=');
    expect(input).toContain('autoComplete="off"');
  });

  it('mounts the polite loading status region before its content changes', () => {
    const markup = renderToStaticMarkup(createElement(UrlPreviewScreen));

    expect(markup).toContain('role="status"');
    expect(markup).toContain('aria-live="polite"');
    expect(markup).toContain('aria-atomic="true"');
  });

  it('does not add persistence, analytics, query keys or client logging', () => {
    const source = `${screenSource}\n${requestSource}`;

    expect(source).not.toMatch(
      /localStorage|sessionStorage|indexedDB|AsyncStorage|useQuery|queryKey|console\.|analytics|sendBeacon/,
    );
  });

  it('keeps development fixtures out of the product screen and runtime request path', () => {
    expect(screenSource).not.toContain('WebDevFixtureId');
    expect(screenSource).not.toContain('DEV_FIXTURE_OPTIONS');
    expect(screenSource).not.toContain("import('./dev-fixtures')");
    expect(screenSource).not.toContain('url-preview-fixture');
    expect(screenSource).not.toContain('개발 전용 offline fixture');
    expect(screenSource).not.toContain('provider default off');
  });

  it('renders caption and evidence as React text without HTML injection', () => {
    expect(screenSource).not.toContain('dangerouslySetInnerHTML');
    expect(screenSource).toContain('{caption.text}');
    expect(screenSource).toContain('{field.evidence.quote}');
  });

  it('keeps URL editing and a new submit reachable while a request is loading', () => {
    expect(screenSource).not.toMatch(/<input[^>]*disabled=\{isLoading\}/);
    expect(screenSource).not.toMatch(/<Button type="submit"[^>]*disabled=\{isLoading\}/);
    expect(screenSource).toContain("isLoading ? '새 URL로 다시 요청'");
  });

  it('retains failed input for explicit retry and clears it only after success', () => {
    expect(screenSource).toContain("setRawUrl('');");
    expect(screenSource).toContain('response?.input.normalizedUrl ?? rawUrl');
    expect(screenSource).toContain('error.retryable : true');
    expect(screenSource).toContain('async (submittedUrl: string)');
  });
});
