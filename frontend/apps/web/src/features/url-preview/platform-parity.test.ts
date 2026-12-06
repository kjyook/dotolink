import { readFileSync } from 'node:fs';

import { parseExtractionPreviewResponse } from '@pinpop/shared';
import { describe, expect, it } from 'vitest';

import {
  CANDIDATE_LIMIT_NOTICE as nativeLimitNotice,
  PUBLIC_PROCESSING_NOTICE as nativeProcessingNotice,
  createPreviewPresentation as createNativePresentation,
  createStagePresentation as createNativeStagePresentation,
} from '../../../../native/src/features/url-preview/preview-model';
import {
  CANDIDATE_LIMIT_NOTICE as webLimitNotice,
  PUBLIC_PROCESSING_NOTICE as webProcessingNotice,
  createPreviewPresentation as createWebPresentation,
  createStagePresentation as createWebStagePresentation,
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

describe('Web and Native Preview parity', () => {
  it.each([
    'preview-response-source-disabled.json',
    'preview-response-cleanup-failed.json',
    'preview-response-extraction-timed-out.json',
    'preview-response-no-candidate-empty.json',
    'preview-response-no-candidate-caption-missing.json',
    'preview-response-ready-one-candidate.json',
    'preview-response-ready-five-candidates.json',
    'preview-response-ready-ten-candidates.json',
  ])('uses the same projection, actions and copy for %s', (fixture) => {
    const response = responseFixture(fixture);

    expect(createWebPresentation('EMPTY', response)).toEqual(
      createNativePresentation('EMPTY', response),
    );
    expect(createWebStagePresentation(response.acquisition)).toEqual(
      createNativeStagePresentation(response.acquisition),
    );
    expect(createWebStagePresentation(response.cleanup)).toEqual(
      createNativeStagePresentation(response.cleanup),
    );
    expect(createWebStagePresentation(response.extraction)).toEqual(
      createNativeStagePresentation(response.extraction),
    );
  });

  it('uses the same public-processing and candidate-limit language', () => {
    expect(webProcessingNotice).toBe(nativeProcessingNotice);
    expect(webLimitNotice).toBe(nativeLimitNotice);
  });
});
