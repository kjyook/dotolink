import { readFileSync } from 'node:fs';

import {
  parseExtractionPreviewResponse,
  projectPreviewResponse,
  type ExtractionPreviewResponse,
} from '@pinpop/shared';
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
} from '../url-preview/preview-model';

const FIXTURES = [
  'preview-response-source-disabled.json',
  'preview-response-busy.json',
  'preview-response-cleanup-failed.json',
  'preview-response-extraction-timed-out.json',
  'preview-response-invalid-output-evidence-limit.json',
  'preview-response-no-candidate-empty.json',
  'preview-response-no-candidate-caption-missing.json',
  'preview-response-partial-evidence-mismatch.json',
  'preview-response-ready-one-candidate.json',
  'preview-response-ready-five-candidates.json',
  'preview-response-ready-ten-candidates.json',
] as const;

describe('PP-33 Web and Native quality parity', () => {
  it.each(FIXTURES)('keeps state, action and stage presentation identical for %s', (name) => {
    const response = responseFixture(name);
    const web = createWebPresentation('EMPTY', response);
    const native = createNativePresentation('EMPTY', response);

    expect(web).toEqual(native);
    expect(web.state).toBe(projectPreviewResponse(response));
    expect(createWebStagePresentation(response.acquisition)).toEqual(
      createNativeStagePresentation(response.acquisition),
    );
    expect(createWebStagePresentation(response.cleanup)).toEqual(
      createNativeStagePresentation(response.cleanup),
    );
    expect(createWebStagePresentation(response.extraction)).toEqual(
      createNativeStagePresentation(response.extraction),
    );
    // Filter rather than not.toContain: toContain compares array members by identity, so an
    // asymmetric matcher can never match and the negated form would pass for any input.
    expect(
      web.actions.filter((action) =>
        /EDIT|ADD|SELECT|CONFIRM|SAVE|MANUAL|RESTORE/.test(action),
      ),
    ).toEqual([]);
  });

  it.each([
    ['preview-response-no-candidate-empty.json', 0],
    ['preview-response-ready-one-candidate.json', 1],
    ['preview-response-ready-five-candidates.json', 5],
    ['preview-response-ready-ten-candidates.json', 10],
  ] as const)('preserves backend candidate order and cardinality for %s', (name, count) => {
    const response = responseFixture(name);

    expect(response.places).toHaveLength(count);
    expect(response.places.map((place) => place.candidateId)).toEqual(
      Array.from({ length: count }, (_, index) => `p-${index + 1}`),
    );
  });

  it('keeps processing and candidate-limit language exact across clients', () => {
    expect(webProcessingNotice).toBe(nativeProcessingNotice);
    expect(webLimitNotice).toBe(nativeLimitNotice);

    const boundary = responseFixture('preview-response-ready-ten-candidates.json');
    expect(createWebPresentation('EMPTY', boundary).limitReached).toBe(true);
    expect(createNativePresentation('EMPTY', boundary).limitReached).toBe(true);
    expect(createWebPresentation('EMPTY', boundary).state).toBe('READY');
    expect(createWebPresentation('EMPTY', boundary).actions).not.toContain('RETRY');
  });

  it('uses generic safe copy for unknown diagnostics without changing state or actions', () => {
    const fixture = responseFixture('preview-response-extraction-timed-out.json');
    const unknown: ExtractionPreviewResponse = {
      ...fixture,
      extraction: {
        ...fixture.extraction,
        reasonCode: 'FUTURE_DIAGNOSTIC',
        warningCodes: ['FUTURE_WARNING'],
      },
    };

    expect(createWebPresentation('EMPTY', unknown)).toEqual(
      createNativePresentation('EMPTY', unknown),
    );
    expect(createWebStagePresentation(unknown.extraction)).toEqual(
      createNativeStagePresentation(unknown.extraction),
    );
    expect(createWebPresentation('EMPTY', unknown).state).toBe('EXTRACTION_FAILED');
    expect(createWebPresentation('EMPTY', unknown).actions).toContain('RETRY');
  });
});

function responseFixture(name: string): ExtractionPreviewResponse {
  const json = readFileSync(
    new URL(
      `../../../../../../backend/src/test/resources/url-preview/contract/${name}`,
      import.meta.url,
    ),
    'utf8',
  );
  return parseExtractionPreviewResponse(JSON.parse(json) as unknown);
}
