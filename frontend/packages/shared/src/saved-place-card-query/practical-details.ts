import {NAVER_DIRECT_FIELDS, type NaverDirectEnrichment, type NaverDirectField} from './naver-direct';
import {naverText, naverUuid} from './naver-wire';
export type NaverMenuDetail = Readonly<{factId: string; menuName: string}>;
export type NaverPriceDetail = Readonly<{factId: string; menuName: string; priceText: string}>;
export type NaverLineDetail = Readonly<{factId: string; label: string; value: string}>;
export type NaverPracticalDetail = NaverMenuDetail | NaverPriceDetail | NaverLineDetail;
export type NaverPracticalDetails = Readonly<Partial<Record<NaverDirectField, readonly NaverPracticalDetail[]>>>;
/** Optional rows inherit their field's already validated fact, source, freshness and permissions. */
export function parseNaverPracticalDetails(input: unknown, graph: Pick<NaverDirectEnrichment, 'fields'> | null): NaverPracticalDetails {
  if (graph === null || input === null || typeof input !== 'object' || Array.isArray(input)) return Object.freeze({});
  const result: Partial<Record<NaverDirectField, readonly NaverPracticalDetail[]>> = {};
  for (const field of NAVER_DIRECT_FIELDS) {
    const raw = (input as Record<string, unknown>)[field];
    if (!Array.isArray(raw)) continue;
    const rows: NaverPracticalDetail[] = [], seen = new Set<string>();
    for (const value of raw.slice(0, 2048)) {
      if (rows.length >= (field === 'MENU' ? 3 : 48)) break;
      try {
        if (value === null || typeof value !== 'object' || Array.isArray(value)) continue;
        const row = value as Record<string, unknown>, factId = naverUuid(row.factId);
        if (!graph.fields[field].factIds.includes(factId) || seen.has(factId)) continue;
        const parsed: NaverPracticalDetail = field === 'MENU' ? {factId, menuName: naverText(row.menuName, 4096)}
          : field === 'PRICE' ? {factId, menuName: naverText(row.menuName, 4096), priceText: naverText(row.priceText, 4096)}
            : {factId, label: naverText(row.label, 4096), value: naverText(row.value, 4096)};
        rows.push(Object.freeze(parsed)); seen.add(factId);
      } catch { /* One malformed display row never invalidates the graph or its normal siblings. */ }
    }
    if (rows.length) result[field] = Object.freeze(rows);
  }
  return Object.freeze(result);
}
