import { readFileSync } from 'node:fs';

import { parseExtractionPreviewResponse } from '@pinpop/shared';
import { describe, expect, it } from 'vitest';

import {
  CANDIDATE_LIMIT_NOTICE,
  PUBLIC_PROCESSING_NOTICE,
  createPreviewPresentation,
  createStagePresentation,
  diagnosticMessage,
} from './preview-model';

function responseFixture(name: string) {
  const json = readFileSync(
    new URL(
      `../../../../../../backend/src/test/resources/url-preview/contract/${name}`,
      import.meta.url,
    ),
    'utf8',
  );
  return parseExtractionPreviewResponse(JSON.parse(json) as unknown);
}

describe('Web preview presentation', () => {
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
    expect(noCandidate.message).toContain('caption 범위');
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

  it('uses a generic safe message for unknown reason and warning codes', () => {
    const stage = createStagePresentation({
      status: 'FAILED',
      reasonCode: 'FUTURE_REASON',
      retryable: false,
      warningCodes: ['FUTURE_WARNING'],
    });

    expect(stage.reason).toBe(diagnosticMessage('UNKNOWN_DIAGNOSTIC'));
    expect(stage.warnings).toEqual([diagnosticMessage('UNKNOWN_DIAGNOSTIC')]);
  });

  it('keeps the public processing notice non-blocking and explicit', () => {
    expect(PUBLIC_PROCESSING_NOTICE).toContain('Apify');
    expect(PUBLIC_PROCESSING_NOTICE).toContain('Gemini');
    expect(PUBLIC_PROCESSING_NOTICE).toContain('보존 정책');
  });
});
