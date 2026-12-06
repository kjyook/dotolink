import { validateManualSearchQuery } from "./manual-search";

/** Pure dispatch policy. App adapters own clocks, timers, transport and cancellation. */
export type LivePlaceSearch = Readonly<{
  query: string;
  inputLength: number;
  revision: number;
  inFlight: number | null;
  dueAt: number | null;
  composing: boolean;
  cooldownUntil: number;
}>;
export type LivePlaceSearchEvent =
  | { type: "OPEN" | "EDIT" | "SUBMIT"; query: string; input?: string; now: number }
  | { type: "COMPOSITION"; active: boolean; now: number }
  | { type: "TICK"; now: number }
  | { type: "SETTLED"; revision: number; now: number; retryAfterSeconds?: number };
export type LivePlaceSearchTransition = Readonly<{
  state: LivePlaceSearch;
  dispatch: Readonly<{ query: string; revision: number }> | null;
}>;
export function createLivePlaceSearch(): LivePlaceSearch {
  return { query: "", inputLength: 0, revision: 0, inFlight: null, dueAt: null, composing: false, cooldownUntil: 0 };
}
export function reduceLivePlaceSearch(
  previous: LivePlaceSearch, event: LivePlaceSearchEvent,
): LivePlaceSearchTransition {
  let state = previous;
  const now = event.now;
  if (!Number.isFinite(now)) return { state, dispatch: null };
  if (event.type === "OPEN" || event.type === "EDIT" || event.type === "SUBMIT") {
    const query = validateManualSearchQuery(event.query);
    const explicit = event.type !== "EDIT";
    const inputLength = Array.from((event.input ?? event.query).trim()).length;
    const samePending = event.type === "SUBMIT" && query === state.query && state.inFlight === state.revision;
    if (samePending) return { state, dispatch: null };
    state = { ...state, query: query ?? event.query, inputLength, revision: state.revision + 1,
      dueAt: query !== null && !state.composing && now >= state.cooldownUntil
        && (explicit || inputLength >= 2) ? now + (explicit ? 0 : 350) : null };
  } else if (event.type === "COMPOSITION") {
    const query = validateManualSearchQuery(state.query);
    state = { ...state, composing: event.active, revision: state.revision + 1,
      dueAt: !event.active && query !== null && state.inputLength >= 2
        && now >= state.cooldownUntil ? now + 350 : null };
  } else if (event.type === "SETTLED") {
    if (state.inFlight !== event.revision) return { state, dispatch: null };
    const retry = event.retryAfterSeconds;
    state = { ...state, inFlight: null,
      ...(retry !== undefined ? {
        cooldownUntil: now + Math.max(1, Math.min(3600, Number.isFinite(retry) ? retry : 60)) * 1000,
        dueAt: null,
      } : {}) };
  }
  if (state.inFlight !== null || state.composing || state.dueAt === null
    || state.dueAt > now || state.cooldownUntil > now) return { state, dispatch: null };
  const query = validateManualSearchQuery(state.query);
  if (query === null) return { state: { ...state, dueAt: null }, dispatch: null };
  return { state: { ...state, inFlight: state.revision, dueAt: null },
    dispatch: { query, revision: state.revision } };
}

const REGION = /^(서울(?:특별시)?|부산(?:광역시)?|대구(?:광역시)?|인천(?:광역시)?|광주(?:광역시)?|대전(?:광역시)?|울산(?:광역시)?|세종(?:특별자치시)?|경기(?:도)?|강원(?:도|특별자치도)?|충청[남북]도|충[남북]|전라[남북]도|전북특별자치도|전[남북]|경상[남북]도|경[남북]|제주(?:도|특별자치도)?)(?:\s+|$)/u;
/** Only an explicit administrative prefix in this row's address supplies the chip. */
export function sourceAddressRegion(address: string | null): string | null {
  if (!address) return null;
  const clean = address.trim();
  const match = REGION.exec(clean);
  if (!match) return null;
  const local = /^([가-힣]+(?:시|군|구))(?:\s+|$)/u.exec(clean.slice(match[0].length));
  return local ? `${match[1]} ${local[1]}` : match[1]!;
}
export function composeLiveSearchQuery(query: string, region: string | null): string {
  const clean = query.trim();
  if (!clean || !region || REGION.test(clean) || /(?:로|길|동|읍|면)\s*\d/u.test(clean)) return clean;
  return `${region} ${clean}`;
}
