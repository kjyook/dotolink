/**
 * Pet card stack projection (R4/R5). Pure: derives cards from the existing extraction rows and
 * summary; it never marks anything read, dismissed, saved or retried.
 */
export type PetCardKind = 'progress' | 'done' | 'info';

export type PetCardAction =
  | Readonly<{ kind: 'open-result'; jobId: string }>
  | Readonly<{ kind: 'open-notifications' }>
  | Readonly<{ kind: 'share-guide' }>
  | Readonly<{ kind: 'open-queue' }>
  | Readonly<{ kind: 'open-answer'; key: string }>
  | Readonly<{ kind: 'none' }>;

export type PetCard = Readonly<{
  key: string;
  kind: PetCardKind;
  title: string;
  subtitle: string;
  action: PetCardAction;
}>;

/** Minimal structural view of `ExtractionNotificationRow` so this module stays feature-independent. */
export type PetExtractionRowView = Readonly<{
  jobId: string;
  status: string;
  unread: boolean;
  title: string;
  label: string;
  action: 'RESULT' | 'RETRY' | 'REFRESH' | 'NONE';
}>;

export const PET_CARD_VISIBLE_LIMIT = 3;

export function extractionPetCards(rows: readonly PetExtractionRowView[]): readonly PetCard[] {
  const cards: PetCard[] = [];
  for (const row of rows) {
    if (row.status === 'QUEUED' || row.status === 'PROCESSING') {
      cards.push({ key: `progress:${row.jobId}`, kind: 'progress', title: row.title, subtitle: '정리하는 중…', action: { kind: 'open-notifications' } });
    } else if (row.unread && row.action === 'RESULT') {
      cards.push({ key: `done:${row.jobId}`, kind: 'done', title: row.title, subtitle: row.label || '다 정리했어요', action: { kind: 'open-result', jobId: row.jobId } });
    }
  }
  return cards;
}

/**
 * App-entry card (R5/D9): the candidate wording only when exactly one result waits and it is a
 * candidate choice (`READY`); otherwise (several, NO_CANDIDATE, manual-search recovery) a neutral count.
 */
export function entryPetCard(pendingCount: number, revision: string, candidate: boolean): PetCard | null {
  if (pendingCount <= 0) return null;
  const choose = pendingCount === 1 && candidate;
  return {
    key: `entry:${revision}`,
    kind: 'info',
    title: choose ? '장소 후보가 기다려요' : `확인할 결과 ${pendingCount}건이 있어요`,
    subtitle: choose ? '눌러서 알림에서 골라요' : '눌러서 알림에서 확인해요',
    action: { kind: 'open-notifications' },
  };
}

export const EMPTY_LIBRARY_CARD: PetCard = {
  key: 'info:empty-library',
  kind: 'info',
  title: '보관함이 비어 있어요',
  subtitle: '공유하기로 링크를 하나 넣어 봐요',
  action: { kind: 'share-guide' },
};

export const SCHEDULE_DONE_CARD = (key: string): PetCard => ({
  key: `done:schedule:${key}`,
  kind: 'done',
  title: '일정에 담겼어요',
  subtitle: '눌러서 일정 보기',
  action: { kind: 'open-queue' },
});

export const DRAFT_BUSY_CARD = (key: string): PetCard => ({
  key: `info:draft-busy:${key}`,
  kind: 'info',
  title: '작성 중인 일정이 있어요',
  subtitle: '일정 탭에서 이어서 작성해요',
  action: { kind: 'open-queue' },
});

/**
 * `pet-ai-recommend-handoff` R4: the recommendation input is filled; the user presses "추천받기" there. Tapping it
 * opens the answer with the judgement trace (AI, `새 장소 추천`, the charge) under `answerKey`.
 */
export const RECOMMEND_HANDOFF_CARD = (key: string, charge: string | null): PetCard => ({
  key: `info:recommend-handoff:${key}`,
  kind: 'info',
  title: '추천 입력을 채워 뒀어요',
  subtitle: ['일정 탭에서 ‘추천받기’를 눌러 주세요', charge].filter(Boolean).join(' · '),
  action: { kind: 'open-answer', key: `recommend-handoff:${key}` },
});

export const RECOMMEND_HANDOFF_TEXT = '추천 입력을 채워 뒀어요. 일정 탭에서 ‘추천받기’를 눌러 주세요.';

/** Visible cards: newest-first input, dismissed keys removed, limited to 3 with overflow count. */
export function visiblePetCards(cards: readonly PetCard[], dismissed: ReadonlySet<string>) {
  const open = cards.filter((card) => !dismissed.has(card.key));
  return { cards: open.slice(0, PET_CARD_VISIBLE_LIMIT), overflow: Math.max(0, open.length - PET_CARD_VISIBLE_LIMIT) };
}

/** How long a finished/info card stays over the pet before it folds into the bell (prototype). */
export const PET_CARD_TTL_MS: Readonly<Record<PetCardKind, number>> = { progress: Number.POSITIVE_INFINITY, done: 10_000, info: 60_000 };

/** Cards still floating at `now`; progress always stays, the rest expire unless the bell list is open. */
export function liveCards(cards: readonly PetCard[], firstSeen: ReadonlyMap<string, number>, now: number): readonly PetCard[] {
  return cards.filter((card) => now - (firstSeen.get(card.key) ?? now) < PET_CARD_TTL_MS[card.kind]);
}
