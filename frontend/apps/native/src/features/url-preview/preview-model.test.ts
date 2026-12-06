import { parseExtractionPreviewResponse } from '@pinpop/shared';
import { describe, expect, it } from 'vitest';

import {
  CANDIDATE_LIMIT_NOTICE,
  PUBLIC_PROCESSING_NOTICE,
  createPreviewPresentation,
  createStagePresentation,
  diagnosticMessage,
} from './preview-model';
import captionMissingFixture from '../../../../../../backend/src/test/resources/url-preview/contract/preview-response-no-candidate-caption-missing.json?raw';
import cleanupFailedFixture from '../../../../../../backend/src/test/resources/url-preview/contract/preview-response-cleanup-failed.json?raw';
import extractionTimedOutFixture from '../../../../../../backend/src/test/resources/url-preview/contract/preview-response-extraction-timed-out.json?raw';
import noCandidateFixture from '../../../../../../backend/src/test/resources/url-preview/contract/preview-response-no-candidate-empty.json?raw';
import readyFiveFixture from '../../../../../../backend/src/test/resources/url-preview/contract/preview-response-ready-five-candidates.json?raw';
import readyOneFixture from '../../../../../../backend/src/test/resources/url-preview/contract/preview-response-ready-one-candidate.json?raw';
import readyTenFixture from '../../../../../../backend/src/test/resources/url-preview/contract/preview-response-ready-ten-candidates.json?raw';
import sourceDisabledFixture from '../../../../../../backend/src/test/resources/url-preview/contract/preview-response-source-disabled.json?raw';

const FIXTURES: Readonly<Record<string, string>> = {
  'preview-response-source-disabled.json': sourceDisabledFixture,
  'preview-response-cleanup-failed.json': cleanupFailedFixture,
  'preview-response-extraction-timed-out.json': extractionTimedOutFixture,
  'preview-response-no-candidate-empty.json': noCandidateFixture,
  'preview-response-no-candidate-caption-missing.json': captionMissingFixture,
  'preview-response-ready-one-candidate.json': readyOneFixture,
  'preview-response-ready-five-candidates.json': readyFiveFixture,
  'preview-response-ready-ten-candidates.json': readyTenFixture,
};

function responseFixture(name: string) {
  const json = FIXTURES[name];
  if (json === undefined) {
    throw new Error(`Unknown fixture: ${name}`);
  }
  return parseExtractionPreviewResponse(JSON.parse(json) as unknown);
}

describe('Native preview presentation', () => {
  it.each([
    ['preview-response-source-disabled.json', 'SOURCE_FAILED'],
    ['preview-response-cleanup-failed.json', 'CLEANUP_FAILED'],
    ['preview-response-extraction-timed-out.json', 'EXTRACTION_FAILED'],
    ['preview-response-no-candidate-empty.json', 'NO_CANDIDATE'],
    ['preview-response-ready-one-candidate.json', 'READY'],
    ['preview-response-ready-five-candidates.json', 'READY'],
    ['preview-response-ready-ten-candidates.json', 'READY'],
  ] as const)('projects %s to %s from Shared status semantics', (fixture, state) => {
    const response = responseFixture(fixture);
    expect(createPreviewPresentation('EMPTY', response).state).toBe(state);
  });

  it('distinguishes a missing caption from a no-candidate model result', () => {
    const captionMissing = createPreviewPresentation(
      'EMPTY',
      responseFixture('preview-response-no-candidate-caption-missing.json'),
    );
    const noCandidate = createPreviewPresentation(
      'EMPTY',
      responseFixture('preview-response-no-candidate-empty.json'),
    );

    expect(captionMissing.title).toContain('Caption');
    expect(captionMissing.message).toContain('caption이 없어');
    expect(captionMissing.message).toContain('게시물 전체에 장소가 없다는 뜻은 아닙니다');
    expect(noCandidate.title).not.toContain('Caption');
  });

  it('does not reuse acquisition-failure copy for a client transport problem', () => {
    const transportFailure = createPreviewPresentation('SOURCE_FAILED', null, 'UNSUPPORTED_HOST');

    expect(transportFailure.title).toContain('요청');
    expect(transportFailure.message).toContain('URL을 바꿔');
    expect(transportFailure.message).not.toContain('접근 제한');
    expect(transportFailure.actions).not.toContain('RETRY');
    expect(
      createPreviewPresentation('SOURCE_FAILED', null, 'SYNC_EXTRACTION_CAPACITY_UNAVAILABLE', true)
        .actions,
    ).toContain('RETRY');
  });

  it('keeps the ten-candidate warning non-blocking and preserves actions', () => {
    const five = createPreviewPresentation(
      'EMPTY',
      responseFixture('preview-response-ready-five-candidates.json'),
    );
    const ten = createPreviewPresentation(
      'EMPTY',
      responseFixture('preview-response-ready-ten-candidates.json'),
    );

    expect(five.limitReached).toBe(false);
    expect(ten.limitReached).toBe(true);
    expect(ten.actions).toEqual(five.actions);
    expect(CANDIDATE_LIMIT_NOTICE).toContain('누락됐을 수 있습니다');
  });

  it('uses a generic safe message for unknown diagnostics', () => {
    const stage = createStagePresentation({
      status: 'FAILED',
      reasonCode: 'FUTURE_REASON',
      retryable: false,
      warningCodes: ['FUTURE_WARNING'],
    });

    expect(stage.reason).toBe(diagnosticMessage('UNKNOWN_DIAGNOSTIC'));
    expect(stage.warnings).toEqual([diagnosticMessage('UNKNOWN_DIAGNOSTIC')]);
  });

  it('keeps the processing notice explicit for screen-reader output', () => {
    expect(PUBLIC_PROCESSING_NOTICE).toContain('Apify');
    expect(PUBLIC_PROCESSING_NOTICE).toContain('Gemini');
    expect(PUBLIC_PROCESSING_NOTICE).toContain('보존 정책');
  });
});
