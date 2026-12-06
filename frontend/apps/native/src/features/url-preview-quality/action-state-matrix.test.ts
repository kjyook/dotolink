import {
  PREVIEW_ACTIONS,
  allowedPreviewActions,
  parseExtractionPreviewResponse,
  projectPreviewResponse,
  type ExtractionPreviewResponse,
  type PreviewViewState,
} from '@pinpop/shared';
import { describe, expect, it } from 'vitest';

import { createPreviewPresentation } from '../url-preview/preview-model';
import busyFixture from '../../../../../../backend/src/test/resources/url-preview/contract/preview-response-busy.json?raw';
import captionMissingFixture from '../../../../../../backend/src/test/resources/url-preview/contract/preview-response-no-candidate-caption-missing.json?raw';
import cleanupFailedFixture from '../../../../../../backend/src/test/resources/url-preview/contract/preview-response-cleanup-failed.json?raw';
import extractionTimedOutFixture from '../../../../../../backend/src/test/resources/url-preview/contract/preview-response-extraction-timed-out.json?raw';
import invalidOutputFixture from '../../../../../../backend/src/test/resources/url-preview/contract/preview-response-invalid-output-evidence-limit.json?raw';
import noCandidateFixture from '../../../../../../backend/src/test/resources/url-preview/contract/preview-response-no-candidate-empty.json?raw';
import partialFixture from '../../../../../../backend/src/test/resources/url-preview/contract/preview-response-partial-evidence-mismatch.json?raw';
import readyFiveFixture from '../../../../../../backend/src/test/resources/url-preview/contract/preview-response-ready-five-candidates.json?raw';
import readyOneFixture from '../../../../../../backend/src/test/resources/url-preview/contract/preview-response-ready-one-candidate.json?raw';
import readyTenFixture from '../../../../../../backend/src/test/resources/url-preview/contract/preview-response-ready-ten-candidates.json?raw';
import sourceDisabledFixture from '../../../../../../backend/src/test/resources/url-preview/contract/preview-response-source-disabled.json?raw';

const FIXTURE_JSON: Readonly<Record<string, string>> = {
  'preview-response-source-disabled.json': sourceDisabledFixture,
  'preview-response-busy.json': busyFixture,
  'preview-response-cleanup-failed.json': cleanupFailedFixture,
  'preview-response-extraction-timed-out.json': extractionTimedOutFixture,
  'preview-response-invalid-output-evidence-limit.json': invalidOutputFixture,
  'preview-response-no-candidate-empty.json': noCandidateFixture,
  'preview-response-no-candidate-caption-missing.json': captionMissingFixture,
  'preview-response-partial-evidence-mismatch.json': partialFixture,
  'preview-response-ready-one-candidate.json': readyOneFixture,
  'preview-response-ready-five-candidates.json': readyFiveFixture,
  'preview-response-ready-ten-candidates.json': readyTenFixture,
};

const TERMINAL_MATRIX = [
  ['preview-response-source-disabled.json', 'SOURCE_FAILED', false],
  ['preview-response-busy.json', 'SOURCE_FAILED', true],
  ['preview-response-cleanup-failed.json', 'CLEANUP_FAILED', false],
  ['preview-response-extraction-timed-out.json', 'EXTRACTION_FAILED', true],
  ['preview-response-invalid-output-evidence-limit.json', 'EXTRACTION_FAILED', false],
  ['preview-response-no-candidate-empty.json', 'NO_CANDIDATE', false],
  ['preview-response-no-candidate-caption-missing.json', 'NO_CANDIDATE', false],
  ['preview-response-partial-evidence-mismatch.json', 'READY', false],
  ['preview-response-ready-one-candidate.json', 'READY', false],
  ['preview-response-ready-five-candidates.json', 'READY', false],
  ['preview-response-ready-ten-candidates.json', 'READY', false],
] as const;

describe('PP-33 Native action and state matrix', () => {
  it.each(TERMINAL_MATRIX)(
    'projects %s to %s with retry=%s',
    (name, expectedState, expectedRetry) => {
      const response = responseFixture(name);
      const state = projectPreviewResponse(response);
      const presentation = createPreviewPresentation('EMPTY', response);

      expect(state).toBe(expectedState);
      expect(presentation.state).toBe(expectedState);
      expect(response.retryable).toBe(expectedRetry);
      expect(presentation.actions.includes('RETRY')).toBe(expectedRetry);
      expect(presentation.actions).toEqual(allowedPreviewActions(state, response));
      expect(presentation.actions.every((action) => PREVIEW_ACTIONS.includes(action))).toBe(true);
    },
  );

  it('keeps local empty/loading actions closed and storage-free', () => {
    for (const state of ['EMPTY', 'LOADING'] satisfies readonly PreviewViewState[]) {
      expect(allowedPreviewActions(state, null)).toEqual(['SUBMIT_URL', 'CLOSE']);
    }
    expect(PREVIEW_ACTIONS).toEqual(['SUBMIT_URL', 'RETRY', 'CHANGE_URL', 'OPEN_SOURCE', 'CLOSE']);
  });

  it('keeps the ten-card warning diagnostic-only', () => {
    const response = responseFixture('preview-response-ready-ten-candidates.json');
    const withoutWarning: ExtractionPreviewResponse = {
      ...response,
      extraction: {
        ...response.extraction,
        warningCodes: [],
      },
      places: response.places.slice(0, 9),
    };

    expect(createPreviewPresentation('EMPTY', response)).toMatchObject({
      state: 'READY',
      limitReached: true,
      actions: ['SUBMIT_URL', 'CHANGE_URL', 'OPEN_SOURCE', 'CLOSE'],
    });
    expect(createPreviewPresentation('EMPTY', withoutWarning)).toMatchObject({
      state: 'READY',
      limitReached: false,
      actions: ['SUBMIT_URL', 'CHANGE_URL', 'OPEN_SOURCE', 'CLOSE'],
    });
  });
});

function responseFixture(name: string): ExtractionPreviewResponse {
  const json = FIXTURE_JSON[name];
  if (json === undefined) {
    throw new Error(`Unknown quality fixture: ${name}`);
  }
  return parseExtractionPreviewResponse(JSON.parse(json) as unknown);
}
