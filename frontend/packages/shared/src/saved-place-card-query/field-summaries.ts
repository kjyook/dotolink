import {NAVER_DIRECT_FIELDS, type NaverDirectEnrichment, type NaverDirectField} from './naver-direct';
import {naverList, naverText, naverUuid} from './naver-wire';
export type NaverFieldSummary = Readonly<{text: string; factIds: readonly string[]}>;
export type NaverFieldSummaries = Readonly<Partial<Record<NaverDirectField, NaverFieldSummary>>>;
/** Optional text only. Base graph validation remains strict; one bad member cannot discard useful fields. */
export function parseNaverFieldSummaries(input: unknown, graph: Pick<NaverDirectEnrichment, 'fields'> | null): NaverFieldSummaries {
  if (graph === null || input === null || typeof input !== 'object' || Array.isArray(input)) return Object.freeze({});
  const result: Partial<Record<NaverDirectField, NaverFieldSummary>> = {};
  for (const field of NAVER_DIRECT_FIELDS) {
    try {
      const raw = (input as Record<string, unknown>)[field];
      if (raw === null || typeof raw !== 'object' || Array.isArray(raw)) continue;
      const row = raw as Record<string, unknown>;
      const text = naverText(row.text, 4096), ids = naverList(row.factIds, 1, 48).map(naverUuid);
      if (new Set(ids).size !== ids.length || JSON.stringify(ids) !== JSON.stringify(graph.fields[field].factIds)) continue;
      result[field] = Object.freeze({text, factIds: Object.freeze(ids)});
    } catch { /* Only the optional summary for this field is omitted. */ }
  }
  return Object.freeze(result);
}
