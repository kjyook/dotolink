import { describe, expect, it } from 'vitest';
import type { ExtractionJob } from '@pinpop/shared/extraction-job';
import { parseNeutralExtractionJob } from '@pinpop/shared/extraction-job';

import { extractionJobStatusCopy, mergeExtractionJobPage } from './extraction-job-model';
import { extractionNotificationRows } from './extraction-notification-model';

function job(
  jobId: string,
  status: ExtractionJob['status'],
  revision: number,
  notificationRevision: 1 | 2 | 3 = 1,
): ExtractionJob {
  return {
    schemaVersion: 'extraction-job.v1',
    jobId,
    status,
    revision,
    notificationRevision,
    createdAt: '2026-09-15T00:00:00Z',
    processingDeadlineAt: '2026-09-15T00:15:00Z',
    expiresAt: '2026-09-16T00:00:00Z',
    completedAt: status === 'READY' || status === 'FAILED' ? '2026-09-15T00:01:00Z' : null,
    failureCode: status === 'FAILED' ? 'RETENTION_NOT_AUTHORIZED' : null,
    retryable: false,
    candidateCount: status === 'READY' ? 1 : null,
    dismissed: false,
  };
}

describe('extraction queue model', () => {
  it.each([
    ['SOURCE_UNAVAILABLE', '이 링크에서는 장소를 추출할 수 없어요', '다른 링크를 공유해 주세요'],
    ['RESULT_INVALID', '장소를 추출할 만큼 내용이 충분하지 않아요', '다른 링크를 공유해 주세요'],
    ['EXTRACTION_UNAVAILABLE', '지금은 추출 기능을 이용할 수 없어요', '잠시 후 다시 시도해 주세요'],
  ] as const)('preserves the %s reason and the server retry decision in status and notifications', (failureCode, title, detail) => {
    const legacy = {...job('8d959f5c-e07b-45ca-a549-0818e653639a', 'FAILED', 2, 2), failureCode};
    const current = parseNeutralExtractionJob({...legacy, schemaVersion: 'extraction-job.v2', profile: 'NAVER_V1',
      dataEpoch: '10000000-0000-4000-8000-000000000001', failureDiagnostic: null});
    expect(extractionJobStatusCopy(current)).toEqual({title, action: 'NONE'});
    expect(extractionNotificationRows({kind: 'ready', items: [current], nextCursor: null}, [])).toMatchObject([{title, detail, action: 'NONE'}]);
    expect(extractionJobStatusCopy(legacy)).toEqual({title: '추출을 완료하지 못했어요', action: 'NONE'});
  });

  it('lets a newer retention-withdrawal projection replace stale READY', () => {
    const id = '8d959f5c-e07b-45ca-a549-0818e653639a';
    const merged = mergeExtractionJobPage(
      [job(id, 'READY', 2, 2)],
      {
        schemaVersion: 'extraction-job-list.v1',
        items: [job(id, 'FAILED', 3, 3)],
        nextCursor: null,
      },
      true,
    );
    expect(merged).toEqual([job(id, 'FAILED', 3, 3)]);
    expect(extractionJobStatusCopy(merged[0]!)).toEqual({
      title: '추출 결과를 더 이상 이용할 수 없어요',
      action: 'NONE',
    });
  });

  it('requires explicit refresh after the bounded polling final read remains nonterminal', () => {
    const copy = extractionJobStatusCopy(
      job('8d959f5c-e07b-45ca-a549-0818e653639a', 'PROCESSING', 2),
      true,
    );
    expect(copy.action).toBe('REFRESH');
    expect(copy.title.length).toBeGreaterThan(0);
  });

  it('stops offering a legacy empty result once its revision is known to be unavailable', () => {
    const empty = job('8d959f5c-e07b-45ca-a549-0818e653639a', 'NO_CANDIDATE', 2);
    const key = `${empty.jobId}:${empty.revision}`;
    expect(extractionJobStatusCopy(empty).action).toBe('RESULT');
    expect(extractionJobStatusCopy(empty, false, new Set([key])).action).toBe('NONE');
    expect(extractionJobStatusCopy({ ...empty, revision: 3 }, false, new Set([key])).action).toBe('RESULT');
  });
});
