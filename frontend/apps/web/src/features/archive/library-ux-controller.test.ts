import { describe, expect, it } from 'vitest';

import {
  isArchiveCardMutationBlocked,
  isCurrentArchiveKeywordResponse,
  isCurrentArchiveListResponse,
  isCurrentArchiveMutationResponse,
  nextArchiveAppendCursor,
  shouldClearArchiveNotice,
  shouldDismissArchiveSheetForCardOutcome,
  shouldFreezeArchiveMutationResult,
  shouldApplyArchiveMutationResult,
} from './library-ux-controller';

describe('archive library response fences', () => {
  it('rejects old traversal responses after a query or filter generation changes', () => {
    expect(isCurrentArchiveListResponse(false, 7, 7)).toBe(true);
    expect(isCurrentArchiveListResponse(false, 7, 8)).toBe(false);
    expect(isCurrentArchiveListResponse(true, 7, 7)).toBe(false);
  });

  it('keeps a frozen mutation across view changes but rejects principal replacement', () => {
    // Mutation validity deliberately has no view-generation input.
    expect(isCurrentArchiveMutationResponse(false, 3, 3)).toBe(true);
    expect(isCurrentArchiveMutationResponse(false, 3, 4)).toBe(false);
    expect(isCurrentArchiveMutationResponse(true, 3, 3)).toBe(false);
  });

  it('fences keyword responses by their own generation and principal, not list traversal', () => {
    expect(isCurrentArchiveKeywordResponse(false, 4, 4, 7, 7)).toBe(true);
    expect(isCurrentArchiveKeywordResponse(false, 4, 5, 7, 7)).toBe(false);
    expect(isCurrentArchiveKeywordResponse(false, 4, 4, 7, 8)).toBe(false);
    expect(isCurrentArchiveKeywordResponse(true, 4, 4, 7, 7)).toBe(false);
  });

  it('does not let a historical receipt overwrite a newer visible card revision', () => {
    expect(shouldApplyArchiveMutationResult(7, 8)).toBe(true);
    expect(shouldApplyArchiveMutationResult(8, 8)).toBe(true);
    expect(shouldApplyArchiveMutationResult(9, 8)).toBe(false);
  });

  it('tracks pending and frozen mutations independently per card', () => {
    const pending = ['00000000-0000-4000-8000-000000000001'];
    const frozen = [{ cardId: '00000000-0000-4000-8000-000000000002' }];

    expect(isArchiveCardMutationBlocked(pending, frozen, pending[0]!)).toBe(true);
    expect(isArchiveCardMutationBlocked(pending, frozen, frozen[0]!.cardId)).toBe(true);
    expect(
      isArchiveCardMutationBlocked(pending, frozen, '00000000-0000-4000-8000-000000000003'),
    ).toBe(false);
  });

  it('dismisses only a sheet owned by a card that became unavailable', () => {
    const firstCardId = '00000000-0000-4000-8000-000000000001';
    const secondCardId = '00000000-0000-4000-8000-000000000002';

    expect(
      shouldDismissArchiveSheetForCardOutcome(
        { kind: 'keywords', cardId: firstCardId },
        firstCardId,
        true,
      ),
    ).toBe(true);
    expect(
      shouldDismissArchiveSheetForCardOutcome(
        { kind: 'delete', cardId: secondCardId },
        firstCardId,
        true,
      ),
    ).toBe(false);
    expect(
      shouldDismissArchiveSheetForCardOutcome(
        { kind: 'more', cardId: firstCardId },
        firstCardId,
        false,
      ),
    ).toBe(false);
    expect(shouldDismissArchiveSheetForCardOutcome({ kind: 'sort' }, firstCardId, true)).toBe(
      false,
    );
  });

  it('does not let an older timer clear a repeated-message notice', () => {
    const first = { id: 1, message: '찜했어요.', tone: 'success' as const };
    const second = { id: 2, message: '찜했어요.', tone: 'success' as const };

    expect(first.message).toBe(second.message);
    expect(shouldClearArchiveNotice(second, first.id)).toBe(false);
    expect(shouldClearArchiveNotice(second, second.id)).toBe(true);
  });

  it('freezes retryable mutation ambiguity without discarding the command identity', () => {
    expect(
      shouldFreezeArchiveMutationResult({
        kind: 'problem',
        problem: {
          type: 'https://pinpop.example/problems/saved-place-library',
          title: 'Saved place library request failed',
          status: 503,
          code: 'SAVED_PLACE_LIBRARY_TEMPORARILY_UNAVAILABLE',
          retryable: true,
        },
      }),
    ).toBe(true);
    expect(shouldFreezeArchiveMutationResult({ kind: 'transport', outcomeUnknown: true })).toBe(
      true,
    );
    expect(shouldFreezeArchiveMutationResult({ kind: 'transport', outcomeUnknown: false })).toBe(
      false,
    );
  });

  it('allows only an explicit failed-append retry to reuse the exact cursor', () => {
    const cursor = 'same-signed-cursor';

    expect(nextArchiveAppendCursor('loaded', 'idle', cursor, null)).toBe(cursor);
    expect(nextArchiveAppendCursor('loaded', 'error', cursor, null)).toBe(cursor);
    expect(nextArchiveAppendCursor('loaded', 'loading', cursor, null)).toBeNull();
    expect(nextArchiveAppendCursor('loaded', 'refresh', cursor, null)).toBeNull();
    expect(nextArchiveAppendCursor('loaded', 'end', cursor, null)).toBeNull();
    expect(nextArchiveAppendCursor('error', 'error', cursor, null)).toBeNull();
    expect(nextArchiveAppendCursor('loaded', 'error', null, null)).toBeNull();
    expect(nextArchiveAppendCursor('loaded', 'error', cursor, cursor)).toBeNull();
  });
});
