import type {
  SavedPlaceCardBusinessHoursDayEntry,
  SavedPlaceCardBusinessHoursException,
  SavedPlaceCardBusinessHoursInterval,
  SavedPlaceCardDetailV2Response,
} from "../saved-place-card-query";
import { projectSavedPlaceCardDetailSeoulDay } from "./time";
import type {
  SavedPlaceCardDetailBusinessDay,
  SavedPlaceCardDetailBusinessHoursPresentation,
} from "./types";

const DAY_LABELS: Readonly<Record<SavedPlaceCardDetailBusinessDay, string>> =
  Object.freeze({
    MON: "월",
    TUE: "화",
    WED: "수",
    THU: "목",
    FRI: "금",
    SAT: "토",
    SUN: "일",
  });

const CANONICAL_SECOND_UTC =
  /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$/;

const formatSeoulDate = (timestamp: string): string => {
  if (!CANONICAL_SECOND_UTC.test(timestamp)) {
    throw new RangeError("timestamp must be a canonical second instant");
  }
  const canonicalMillis = `${timestamp.slice(0, -1)}.000Z`;
  const epochMs = Date.parse(canonicalMillis);
  const shifted = epochMs + 9 * 60 * 60 * 1_000;
  if (
    !Number.isFinite(epochMs) ||
    !Number.isFinite(shifted) ||
    new Date(epochMs).toISOString() !== canonicalMillis
  ) {
    throw new RangeError("timestamp must be a valid instant");
  }
  const date = new Date(shifted);
  const year = String(date.getUTCFullYear()).padStart(4, "0");
  const month = String(date.getUTCMonth() + 1).padStart(2, "0");
  const day = String(date.getUTCDate()).padStart(2, "0");
  return `${year}-${month}-${day}`;
};

const formatInterval = (
  interval: SavedPlaceCardBusinessHoursInterval,
): string =>
  `${interval.start} – ${interval.end}${interval.endsNextDay ? " (+1일)" : ""}`;

const formatIntervals = (
  intervals: readonly SavedPlaceCardBusinessHoursInterval[],
): string => intervals.map(formatInterval).join(", ");

const formatHoursLine = (
  label: string,
  entry:
    | SavedPlaceCardBusinessHoursDayEntry
    | SavedPlaceCardBusinessHoursException,
): string => {
  if (entry.status === "CLOSED") return `${label} 휴무`;
  if (entry.status === "OPEN_24_HOURS") return `${label} 24시간`;
  if (entry.status === "NOT_STATED") {
    return `${label} 영업시간 정보 없음`;
  }
  const breaks =
    entry.breakIntervals.length === 0
      ? ""
      : ` · 휴게 ${formatIntervals(entry.breakIntervals)}`;
  return `${label} ${formatIntervals(entry.openIntervals)}${breaks}`;
};

export function projectSavedPlaceCardDetailBusinessHours(
  response: SavedPlaceCardDetailV2Response,
  currentEpochMs?: number,
): SavedPlaceCardDetailBusinessHoursPresentation {
  const enrichmentHours = response.placeEnrichment?.businessHours;
  if (enrichmentHours?.status === "AVAILABLE") {
    const seoul = projectSavedPlaceCardDetailSeoulDay(
      currentEpochMs ?? Number.NaN,
    );
    const current = enrichmentHours.value.days.find(
      (entry) => entry.day === seoul.day,
    );
    if (current === undefined) {
      throw new RangeError("business hours must contain the current Seoul day");
    }
    const isWeb = enrichmentHours.provenance === "GENERAL_WEB_PAGE";
    const source = response.placeEnrichment?.citations.find((citation) =>
      enrichmentHours.citationIds.includes(citation.id),
    );
    const sourceNotice = isWeb
      ? source?.publishedAt != null
        ? `웹 출처의 영업시간 · 게시일 ${formatSeoulDate(source.publishedAt)} (조사 자료 중 최신)`
        : "웹 출처의 영업시간 · 게시일 확인 안 됨"
      : "카카오맵에서 수집한 영업시간";
    const fullLines = Object.freeze([
      ...enrichmentHours.value.days.map((entry) =>
        formatHoursLine(DAY_LABELS[entry.day], entry),
      ),
      ...enrichmentHours.value.exceptions.map((entry) =>
        formatHoursLine(entry.label, entry),
      ),
      sourceNotice,
      "저장된 조사 결과이며 현재 영업시간과 다를 수 있어요.",
    ]);
    const compactValuesByDay = Object.freeze(
      Object.fromEntries(
        enrichmentHours.value.days.map((entry) => [
          entry.day,
          formatHoursLine(`오늘(${DAY_LABELS[entry.day]})`, entry),
        ]),
      ) as Record<SavedPlaceCardDetailBusinessDay, string>,
    );
    return Object.freeze({
      kind: isWeb ? "WEB" : "KAKAO",
      currentDay: seoul.day,
      compactValue: compactValuesByDay[seoul.day],
      compactValuesByDay,
      fullLines,
      exceptionNotice:
        enrichmentHours.value.exceptions.length > 0
          ? "예외 일정 있음"
          : null,
      disclosable: true,
      nextSeoulMidnightEpochMs: seoul.nextSeoulMidnightEpochMs,
    });
  }

  const caption = response.sourceContexts.find(
    (context) => context.businessHours.length > 0,
  );
  if (caption !== undefined) {
    const fullLines = Object.freeze(
      caption.businessHours.map((entry) => entry.text),
    );
    return Object.freeze({
      kind: "CAPTION",
      compactValue: fullLines[0] ?? "",
      fullLines,
      exceptionNotice: null,
      disclosable: fullLines.length >= 2,
      nextSeoulMidnightEpochMs: null,
    });
  }

  return Object.freeze({
    kind: "NONE",
    compactValue: null,
    fullLines: Object.freeze([] as const),
    exceptionNotice: null,
    disclosable: false,
    nextSeoulMidnightEpochMs: null,
  });
}
