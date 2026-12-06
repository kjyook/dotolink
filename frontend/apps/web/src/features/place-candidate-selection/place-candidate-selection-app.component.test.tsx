import { readFileSync } from 'node:fs';

import { describe, expect, it } from 'vitest';

const appSource = readFileSync(
  new URL('./place-candidate-selection-app.tsx', import.meta.url),
  'utf8',
);

describe('Web place candidate v3 app composition', () => {
  it('keeps strict legacy and quality runtime responses and removes the product fixture selector', () => {
    expect(appSource).toContain('SourceEntryResolutionResponse');
    expect(appSource).toContain('useState<SourceEntryResolutionResponse | null>(null)');
    expect(appSource).not.toContain('createWebPlaceResolutionDevFixtureV3');
    expect(appSource).not.toContain('fixtureId');
    expect(appSource).not.toContain('PlaceCandidateResolutionResponse,');
  });

  it('dispatches one resolution request path and keeps the original response at projection and save', () => {
    expect(appSource.match(/requestPlaceCandidateResolution\(/g)).toHaveLength(1);
    expect(appSource).toContain('createPlaceCandidateSelectionPresentation(nextResponse, {})');
    expect(appSource).toContain('setResponse(nextResponse)');
    expect(appSource).toContain('saveController.start(response, presentation.commitment)');
    expect(appSource).toContain('createPlaceResolutionSourceSummary(response)');
    expect(appSource).not.toMatch(/JSON\.(?:parse|stringify)\(response/);
  });

  it('delivers one confirmed save success to the archive navigation owner', () => {
    expect(appSource).toContain("savePresentation.phase !== 'succeeded'");
    expect(appSource).toContain('deliveredSaveSuccessRef.current = true');
    expect(appSource).toContain('onSaveCompleted()');
  });

  it('retains the coordinator generation fence and uses the typed transport retry flag', () => {
    expect(appSource.match(/coordinator\.canCommit\(lease\.token\)/g)).toHaveLength(2);
    expect(appSource).toContain('if (isAbortError(error) || !requestIsCurrent) return;');
    expect(appSource).toContain('error instanceof PlaceResolutionRequestError && error.retryable');
    expect(appSource).toContain('canRetry={failureRetryable}');
  });

  it('binds both success and failure commits to the authenticated principal generation', () => {
    expect(appSource).toContain('const principalEpoch = auth.currentPrincipalEpoch();');
    expect(appSource.match(/auth\.currentPrincipalEpoch\(\) !== principalEpoch/g)).toHaveLength(2);
    expect(appSource.match(/if \(requestIsCurrent\) clearSession\(\);/g)).toHaveLength(2);
  });
});
