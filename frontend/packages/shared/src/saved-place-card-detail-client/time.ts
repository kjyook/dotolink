import type { SavedPlaceCardDetailBusinessDay } from "./types";

export const SAVED_PLACE_CARD_DETAIL_DAY_MS = 86_400_000;
export const SAVED_PLACE_CARD_DETAIL_SEOUL_OFFSET_MS = 32_400_000;
export const SAVED_PLACE_CARD_DETAIL_TIME_RANGE_ERROR =
  "currentEpochMs must yield a safe future Seoul boundary";

const DAYS: readonly SavedPlaceCardDetailBusinessDay[] = Object.freeze([
  "MON",
  "TUE",
  "WED",
  "THU",
  "FRI",
  "SAT",
  "SUN",
]);

const failTime = (): never => {
  throw new RangeError(SAVED_PLACE_CARD_DETAIL_TIME_RANGE_ERROR);
};

export interface SavedPlaceCardDetailSeoulDayProjection {
  readonly day: SavedPlaceCardDetailBusinessDay;
  readonly nextSeoulMidnightEpochMs: number;
}

export function projectSavedPlaceCardDetailSeoulDay(
  currentEpochMs: number,
): SavedPlaceCardDetailSeoulDayProjection {
  if (!Number.isSafeInteger(currentEpochMs) || currentEpochMs < 0) failTime();

  const shifted = currentEpochMs + SAVED_PLACE_CARD_DETAIL_SEOUL_OFFSET_MS;
  if (!Number.isSafeInteger(shifted)) failTime();
  const daysSinceEpoch = Math.floor(
    shifted / SAVED_PLACE_CARD_DETAIL_DAY_MS,
  );
  if (!Number.isSafeInteger(daysSinceEpoch)) failTime();

  const nextDay = daysSinceEpoch + 1;
  if (!Number.isSafeInteger(nextDay)) failTime();
  const nextShiftedBoundary =
    nextDay * SAVED_PLACE_CARD_DETAIL_DAY_MS;
  if (!Number.isSafeInteger(nextShiftedBoundary)) failTime();
  const nextSeoulMidnightEpochMs =
    nextShiftedBoundary - SAVED_PLACE_CARD_DETAIL_SEOUL_OFFSET_MS;
  if (
    !Number.isSafeInteger(nextSeoulMidnightEpochMs) ||
    nextSeoulMidnightEpochMs <= currentEpochMs
  ) {
    failTime();
  }

  const dayIndex = (daysSinceEpoch + 3) % DAYS.length;
  const day = DAYS[dayIndex];
  if (day === undefined) return failTime();
  return Object.freeze({ day, nextSeoulMidnightEpochMs });
}

const twoDigits = (value: number): string => String(value).padStart(2, "0");
const CANONICAL_MICROSECOND_UTC =
  /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{6}Z$/;

export function formatSavedPlaceCardDetailSavedLabel(savedAt: string): string {
  if (!CANONICAL_MICROSECOND_UTC.test(savedAt)) {
    throw new RangeError("savedAt must be a valid instant");
  }
  const canonicalMillis = `${savedAt.slice(0, 23)}Z`;
  const epochMs = Date.parse(canonicalMillis);
  const shifted = epochMs + SAVED_PLACE_CARD_DETAIL_SEOUL_OFFSET_MS;
  if (
    !Number.isFinite(epochMs) ||
    !Number.isFinite(shifted) ||
    new Date(epochMs).toISOString() !== canonicalMillis
  ) {
    throw new RangeError("savedAt must be a valid instant");
  }
  const date = new Date(shifted);
  return `저장일 ${twoDigits(date.getUTCFullYear() % 100)}.${twoDigits(
    date.getUTCMonth() + 1,
  )}.${twoDigits(date.getUTCDate())}`;
}
