import { readFileSync } from 'node:fs';

import { describe, expect, it } from 'vitest';

const transportFiles = ['./resolution-request.ts', './naver-job-request.ts'] as const;
const productionFiles = [
  './index.ts',
  './logging-sink.ts',
  './naver-job-result.tsx',
  './place-candidate-selection-app.tsx',
  './place-candidate-selection-screen.tsx',
  './saved-place-save-controller.ts',
  './selection-model.ts',
  './selection-state.ts',
  './use-naver-extraction-jobs.ts',
] as const;

function source(path: (typeof productionFiles)[number] | (typeof transportFiles)[number]): string {
  return readFileSync(new URL(path, import.meta.url), 'utf8');
}

describe('Web place resolution privacy boundary', () => {
  it('keeps submitted URL, response and selection state out of persistence and navigation state', () => {
    const nonTransport = productionFiles.map(source).join('\n');
    const combined = `${nonTransport}\n${transportFiles.map(source).join('\n')}`;

    expect(combined).not.toMatch(
      /localStorage|sessionStorage|indexedDB|useQuery|queryKey|history\.|location\.(?:search|hash)|sendBeacon|analytics/,
    );
    for (const transport of transportFiles.map(source)) {
      expect(transport.match(/document\.cookie/g)).toHaveLength(1);
      expect(transport).toContain('readCsrfCookie(document.cookie)');
    }
    expect(nonTransport).not.toContain('document.cookie');
    expect([...new Set(combined.match(/NEXT_PUBLIC_[A-Z_]+/g))].sort()).toEqual([
      'NEXT_PUBLIC_PINPOP_PLACE_PROFILE',
      'NEXT_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED',
    ]);
    expect(combined).not.toContain('next/navigation');
  });

  it('does not log provider identity, coordinates, caption text or URLs', () => {
    const loggingSource = source('./logging-sink.ts');

    expect(loggingSource).not.toMatch(
      /requestId|candidateId|placeContextId|providerPlaceId|longitude|latitude|captionPlaceName|normalizedUrl|placeUrl/,
    );
    expect(loggingSource).toContain('selectedCount: commitment.selections.length');
    expect(loggingSource).toContain("process.env.NODE_ENV === 'production'");
    expect(source('./place-candidate-selection-app.tsx')).not.toContain('logging-sink');
  });

  it('keeps inherited CBT/document fields inside the strict response memory boundary', () => {
    const appSource = source('./place-candidate-selection-app.tsx');
    const modelSource = source('./selection-model.ts');
    const controllerSource = source('./saved-place-save-controller.ts');

    expect(`${appSource}\n${modelSource}\n${controllerSource}`).not.toMatch(
      /document\?*\.caption|caption\.text|coverage\.channels|omittedReason|artifactRef|locator/,
    );
    expect(appSource).not.toMatch(/localStorage|sessionStorage|sendBeacon|analytics/);
    expect(controllerSource).not.toContain('withV3ResponseAsV2SaveInput');
    expect(controllerSource).not.toMatch(/as PlaceCandidateResolutionResponse\b/);
    expect(controllerSource).toContain('startSavedPlaceCardSave(this.state, {');
  });

  it('limits the approved Auth dependency to the request transport', () => {
    const nonTransport = productionFiles.map(source).join('\n');
    const combined = `${nonTransport}\n${transportFiles.map(source).join('\n')}`;

    expect(combined).not.toContain('features/url-preview');
    expect(combined).not.toContain('../url-preview');
    for (const transport of transportFiles.map(source)) {
      expect(transport).toContain("import { readCsrfCookie } from '../auth/auth-api';");
    }
    expect(nonTransport).not.toContain('../auth/');
  });

  it('does not duplicate visible save feedback into the app-root live region', () => {
    const appSource = source('./place-candidate-selection-app.tsx');

    expect(appSource).not.toContain('savePresentation.message ?? commitAnnouncement');
    expect(appSource).toContain(': commitAnnouncement || informationSave.message}');
  });
});
