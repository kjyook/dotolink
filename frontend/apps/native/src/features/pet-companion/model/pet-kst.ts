import type { PetTime } from '../intent/pet-intent-contract';

const KST_OFFSET_MS = 9 * 60 * 60 * 1000;
const DAY_MS = 24 * 60 * 60 * 1000;

/** `YYYY-MM-DD` of the Asia/Seoul calendar day containing `epochMs`. */
export function kstDate(epochMs: number): string {
  return new Date(epochMs + KST_OFFSET_MS).toISOString().slice(0, 10);
}

export function addKstDays(date: string, days: number): string {
  return new Date(Date.parse(`${date}T00:00:00Z`) + days * DAY_MS).toISOString().slice(0, 10);
}

/** 0 = Sunday … 6 = Saturday for a `YYYY-MM-DD` calendar date. */
function weekday(date: string): number {
  return new Date(`${date}T00:00:00Z`).getUTCDay();
}

/**
 * KST date implied by a time slot: TODAY·TONIGHT = today, TOMORROW = tomorrow,
 * THIS_WEEKEND = this Saturday (today when it is already Saturday or Sunday), NEXT_WEEKEND = Saturday of
 * next Monday–Sunday week (Saturday → +7, Sunday → +6). Never a past date.
 */
export function plannedDateForTime(time: PetTime | null, nowMs: number): string | null {
  if (time === null) return null;
  const today = kstDate(nowMs);
  switch (time) {
    case 'TODAY':
    case 'TONIGHT':
      return today;
    case 'TOMORROW':
      return addKstDays(today, 1);
    case 'THIS_WEEKEND': {
      const day = weekday(today);
      return day === 6 || day === 0 ? today : addKstDays(today, 6 - day);
    }
    case 'NEXT_WEEKEND': {
      const day = weekday(today);
      const monday = day === 0 ? -6 : 1 - day;
      return addKstDays(today, monday + 7 + 5);
    }
  }
}

/** Milliseconds until the next Asia/Seoul midnight (at least 1). */
export function msUntilNextKstDay(nowMs: number): number {
  return DAY_MS - ((nowMs + KST_OFFSET_MS) % DAY_MS) || DAY_MS;
}

/** Whole days between an ISO timestamp and now, never negative. */
export function daysSince(iso: string, nowMs: number): number {
  const at = Date.parse(iso);
  if (!Number.isFinite(at)) return 0;
  return Math.max(0, Math.floor((nowMs - at) / DAY_MS));
}
