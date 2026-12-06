import { describe, expect, it } from 'vitest';
import {
  parseRetentionBatchList, parseRetentionBatchReceipt, parseRetentionConfirmRequest,
  parseRetentionDestination, parseRetentionPreview, parseRetentionPreviewRequest,
  parseRetentionPushData, parseRetentionResolveRequest,
} from './index';

const id = '12345678-1234-4123-8123-123456789abc';
const locator = 'A'.repeat(43);
const window = { opensAt: '2026-11-20T02:00:00Z', expiresAt: '2026-11-20T08:00:00Z' };

describe('retention notification wire contracts', () => {
  it('accepts only the closed push family, canonical locator, and exact destination variants', () => {
    expect(parseRetentionPushData({ family: 'retention.v1', locator })).toEqual({ family: 'retention.v1', locator });
    expect(parseRetentionResolveRequest({ locator: locator.slice(0, -1) + 'B' })).toBeNull();
    expect(parseRetentionPushData({ family: 'retention.v1', locator, accountId: id })).toBeNull();
    expect(parseRetentionPushData({ family: 'retention.v2', locator })).toBeNull();
    expect(parseRetentionDestination({ destination: 'CARD_DETAIL', cardId: id })).toEqual({ destination: 'CARD_DETAIL', cardId: id });
    expect(parseRetentionDestination({ destination: 'LIBRARY', cardId: id })).toBeNull();
    expect(parseRetentionDestination({ destination: 'APP_HOME' })).toEqual({ destination: 'APP_HOME' });
  });

  it('validates operator limits, windows, receipt binding and sanitized batch counts', () => {
    const request = { audience: 'REGISTERED', title: '🌰'.repeat(40), body: '이번 주말 공지' };
    expect(parseRetentionPreviewRequest(request)).toEqual(request);
    expect(parseRetentionPreviewRequest({ ...request, title: '🌰'.repeat(41) })).toBeNull();
    expect(parseRetentionPreviewRequest({ ...request, body: 'line\nbreak' })).toBeNull();
    expect(parseRetentionPreviewRequest({ ...request, ownerId: id })).toBeNull();
    expect(parseRetentionConfirmRequest({ previewId: id })).toEqual({ previewId: id });
    const preview = { ...request, ...window, previewId: id, previewExpiresAt: '2026-11-20T02:10:00Z', recipientCount: 500 };
    expect(parseRetentionPreview(preview)).toEqual(preview);
    expect(parseRetentionPreview({ ...preview, recipientCount: 501 })).toBeNull();
    expect(parseRetentionBatchReceipt({ batchId: id, ...window })).toEqual({ batchId: id, ...window });
    expect(parseRetentionBatchReceipt({ batchId: id, ...window, opensAt: '2026-02-30T01:00:00Z' })).toBeNull();
    expect(parseRetentionPreview({ ...preview, previewExpiresAt: '2026-11-20T24:00:00Z' })).toBeNull();
    const batch = { batchId: id, ...window, audience: 'REGISTERED', createdAt: window.opensAt,
      closedAt: null, recipientCount: 3, pendingCount: 1, inProgressCount: 0, acceptedCount: 1,
      skippedCount: 0, failedCount: 0, unknownCount: 0, expiredCount: 0, deletedCount: 1 };
    expect(parseRetentionBatchList({ batches: [batch] })).toEqual({ batches: [batch] });
    expect(parseRetentionBatchList({ batches: [{ ...batch, acceptedCount: 2 }] })).toBeNull();
    expect(parseRetentionBatchList({ batches: [{ ...batch, body: request.body }] })).toBeNull();
  });
});
