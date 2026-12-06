import {
  libraryQueryText,
  type PetCategory,
  type PetIntentDecision,
  type PetPeriod,
} from '../intent/pet-intent-contract';
import { daysSince, plannedDateForTime } from './pet-kst';
import {
  PET_MAX_PAGES,
  type PetCoordinate,
  type PetDataPort,
  type PetLibraryQuery,
  type PetLibraryRow,
  type PetPin,
} from './pet-data-port';

export const PET_NEARBY_RADIUS_KM = 3;
const RESULT_LIMIT = 3;
const SEARCH_RESULT_LIMIT = 10;
const DAY_MS = 24 * 60 * 60 * 1000;

export type PetPlaceRow = Readonly<{
  cardId: string;
  displayName: string;
  address: string | null;
  /** 기준값: "1.2km" 또는 "132일 전 저장" 등. */
  detail: string;
}>;

export type PetHandlerOutcome =
  | Readonly<{
      kind: 'places';
      title: string;
      places: readonly PetPlaceRow[];
      why: string | null;
      browse: 'archive' | 'map' | null;
    }>
  | Readonly<{ kind: 'visits'; title: string; summary: string; visits: readonly PetPlaceRow[] }>
  | Readonly<{ kind: 'message'; text: string; action: 'map' | 'archive' | 'share-guide' | null }>
  | Readonly<{ kind: 'plan-day'; query: string; plannedForDate: string | null }>
  | Readonly<{ kind: 'show-jobs' }>
  | Readonly<{ kind: 'help' }>
  | Readonly<{ kind: 'error'; text: string }>;

/** `pet-ai-recommend-handoff` R4: without the recommendation input the paid answer falls back to unvisited saved places. */
export const RECOMMEND_NEW_FALLBACK_PREFIX = '새 장소 추천은 지금 열 수 없어서 ';
export const RECOMMEND_NEW_FALLBACK_EMPTY = '새 장소 추천은 지금 열 수 없고, 아직 안 가본 저장 장소도 없어요';

const READ_FAILED: PetHandlerOutcome = { kind: 'error', text: '지금은 불러오지 못했어요. 잠시 뒤 다시 물어봐 주세요.' };

export function haversineKm(a: PetCoordinate, b: PetCoordinate): number {
  const toRad = (degree: number) => (degree * Math.PI) / 180;
  const dLat = toRad(b.latitude - a.latitude);
  const dLon = toRad(b.longitude - a.longitude);
  const h = Math.sin(dLat / 2) ** 2 + Math.cos(toRad(a.latitude)) * Math.cos(toRad(b.latitude)) * Math.sin(dLon / 2) ** 2;
  return 2 * 6371 * Math.asin(Math.min(1, Math.sqrt(h)));
}

export function formatKm(km: number): string {
  return `${(Math.round(km * 10) / 10).toFixed(1)}km`;
}

async function readAllPins(port: PetDataPort, signal: AbortSignal): Promise<readonly PetPin[] | null> {
  const pins: PetPin[] = [];
  let cursor: string | null = null;
  for (let page = 0; page < PET_MAX_PAGES; page += 1) {
    const result = await port.readPins(cursor, signal);
    // A partial traversal could hide matches on unseen pages, so it counts as a failed read.
    if (result === null) return null;
    pins.push(...result.pins);
    cursor = result.nextCursor;
    if (cursor === null) break;
  }
  return pins;
}

async function readLibraryRows(
  port: PetDataPort,
  query: Omit<PetLibraryQuery, 'cursor'>,
  signal: AbortSignal,
  enough?: (rows: readonly PetLibraryRow[]) => boolean,
): Promise<Readonly<{ rows: readonly PetLibraryRow[]; activeTotal: number }> | null> {
  const rows: PetLibraryRow[] = [];
  let cursor: string | null = null;
  let activeTotal = 0;
  for (let page = 0; page < PET_MAX_PAGES; page += 1) {
    const result = await port.readLibrary({ ...query, cursor }, signal);
    // Like readAllPins: a partial traversal could hide matches or unvisited places, so it is a failed read.
    if (result === null) return null;
    rows.push(...result.rows);
    activeTotal = result.activeTotal;
    cursor = result.nextCursor;
    if (cursor === null || enough?.(rows)) break;
  }
  return { rows, activeTotal };
}

function byDistance(origin: PetCoordinate) {
  return (pin: PetPin) => ({ pin, km: haversineKm(origin, pin) });
}

function matchesCategory(pin: PetPin, category: PetCategory | null): boolean {
  return category === null || pin.libraryCategory === category;
}

export async function handleNearbySaved(
  decision: PetIntentDecision,
  port: PetDataPort,
  signal: AbortSignal,
): Promise<PetHandlerOutcome> {
  const location = await port.sampleLocation(signal);
  if (location === null)
    return { kind: 'message', text: '지금 위치를 확인하지 못했어요. 지도에서 근처 저장한 곳을 볼까요?', action: 'map' };
  const pins = await readAllPins(port, signal);
  if (pins === null) return READ_FAILED;
  const near = pins
    .filter((pin) => matchesCategory(pin, decision.slots.category))
    .map(byDistance(location))
    .filter((entry) => entry.km <= PET_NEARBY_RADIUS_KM)
    .sort((a, b) => a.km - b.km || a.pin.cardId.localeCompare(b.pin.cardId))
    .slice(0, RESULT_LIMIT);
  if (near.length === 0)
    return { kind: 'message', text: `근처 ${PET_NEARBY_RADIUS_KM}km 안에 저장한 곳이 없어요. 지도에서 더 넓게 볼까요?`, action: 'map' };
  return {
    kind: 'places',
    title: '이 근처 저장한 곳',
    places: near.map(({ pin, km }) => ({ cardId: pin.cardId, displayName: pin.displayName, address: pin.address, detail: formatKm(km) })),
    why: `지금 위치에서 ${PET_NEARBY_RADIUS_KM}km 안을 가까운 순으로 골랐어요`,
    browse: 'map',
  };
}

export async function handleRecommendUnvisited(
  decision: PetIntentDecision,
  port: PetDataPort,
  signal: AbortSignal,
): Promise<PetHandlerOutcome> {
  const library = await readLibraryRows(
    port,
    { execution: 'PENDING', category: decision.slots.category, q: null },
    signal,
  );
  if (library === null) return READ_FAILED;
  const pending = library.rows.filter((row) => row.executionStatus === 'PENDING');
  if (pending.length === 0)
    return { kind: 'message', text: '아직 안 가본 저장 장소가 없어요', action: null };
  const now = port.now();
  const oldestFirst = (a: PetLibraryRow, b: PetLibraryRow) =>
    Date.parse(a.lastSavedAt) - Date.parse(b.lastSavedAt) || a.cardId.localeCompare(b.cardId);
  const savedDetail = (row: PetLibraryRow) => {
    const days = daysSince(row.lastSavedAt, now);
    return days === 0 ? '오늘 저장' : `${days}일 전 저장`;
  };
  const location = await port.sampleLocation(signal);
  let nearChecked = false;
  if (location !== null) {
    const pins = await readAllPins(port, signal);
    if (pins !== null) {
      nearChecked = true;
      const pendingById = new Map(pending.map((row) => [row.cardId, row]));
      const near = pins
        .filter((pin) => pendingById.has(pin.cardId))
        .map((pin) => ({ row: pendingById.get(pin.cardId)!, km: haversineKm(location, pin) }))
        .filter((entry) => entry.km <= PET_NEARBY_RADIUS_KM)
        .sort((a, b) => a.km - b.km || oldestFirst(a.row, b.row))
        .slice(0, RESULT_LIMIT);
      if (near.length > 0)
        return {
          kind: 'places',
          title: '안 가본 곳 추천',
          places: near.map(({ row, km }) => ({ cardId: row.cardId, displayName: row.displayName, address: row.address, detail: formatKm(km) })),
          why: `지금 위치에서 ${PET_NEARBY_RADIUS_KM}km 안의 안 가본 곳을 가까운 순으로 골랐어요`,
          browse: 'archive',
        };
    }
  }
  const oldest = [...pending].sort(oldestFirst).slice(0, RESULT_LIMIT);
  return {
    kind: 'places',
    title: '안 가본 곳 추천',
    places: oldest.map((row) => ({ cardId: row.cardId, displayName: row.displayName, address: row.address, detail: savedDetail(row) })),
    why: nearChecked
      ? `근처 ${PET_NEARBY_RADIUS_KM}km 안에는 안 가본 곳이 없어서 저장한 지 오래된 순으로 골랐어요`
      : '저장한 지 오래된 순으로 골랐어요',
    browse: 'archive',
  };
}

function withinPeriod(iso: string, period: PetPeriod | null, nowMs: number): boolean {
  if (period === null) return true;
  const at = Date.parse(iso);
  const days = period === 'LAST_WEEK' ? 7 : 30;
  return Number.isFinite(at) && at <= nowMs && nowMs - at <= days * DAY_MS;
}

export async function handleSearchLibrary(
  question: string,
  decision: PetIntentDecision,
  port: PetDataPort,
  signal: AbortSignal,
): Promise<PetHandlerOutcome> {
  const { category, period, visit, region } = decision.slots;
  const now = port.now();
  const keep = (row: PetLibraryRow) => withinPeriod(row.lastSavedAt, period, now);
  const library = await readLibraryRows(
    port,
    {
      execution: visit === 'UNVISITED' ? 'PENDING' : visit === 'VISITED' ? 'VISITED' : 'ALL',
      category,
      q: libraryQueryText(question, region),
    },
    signal,
    (rows) => rows.filter(keep).length >= SEARCH_RESULT_LIMIT,
  );
  if (library === null) return READ_FAILED;
  const rows = library.rows.filter(keep).slice(0, SEARCH_RESULT_LIMIT);
  if (rows.length === 0) return { kind: 'message', text: '그 조건으로 저장한 곳을 못 찾았어요. 보관함에서 직접 볼까요?', action: 'archive' };
  return {
    kind: 'places',
    title: '보관함에서 찾았어요',
    places: rows.map((row) => ({ cardId: row.cardId, displayName: row.displayName, address: row.address, detail: row.categoryLabel })),
    why: null,
    browse: 'archive',
  };
}

export async function handleRecallVisits(
  decision: PetIntentDecision,
  port: PetDataPort,
  signal: AbortSignal,
): Promise<PetHandlerOutcome> {
  const recent = await port.readRecentVisits(signal);
  if (recent === null) return READ_FAILED;
  const now = port.now();
  const visits = recent.visits.filter((visit) => withinPeriod(visit.visitedAt, decision.slots.period, now));
  if (visits.length === 0)
    return { kind: 'message', text: decision.slots.period === null ? '아직 다녀온 기록이 없어요.' : '그 기간에 다녀온 기록이 없어요.', action: null };
  return {
    kind: 'visits',
    title: '최근 다녀온 곳',
    // With a period only the recent list is filtered, so the overall total would mislead (R10).
    summary: decision.slots.period === null
      ? `총 ${recent.total}번 방문`
      : `최근 방문 ${recent.visits.length}건 중 ${visits.length}곳`,
    visits: visits.map((visit) => {
      const days = daysSince(visit.visitedAt, now);
      return { cardId: visit.cardId, displayName: visit.displayName, address: null, detail: days === 0 ? '오늘' : `${days}일 전` };
    }),
  };
}

function recommendNewFallback(outcome: PetHandlerOutcome): PetHandlerOutcome {
  if (outcome.kind === 'places') return { ...outcome, why: `${RECOMMEND_NEW_FALLBACK_PREFIX}${outcome.why ?? ''}` };
  if (outcome.kind === 'message') return { kind: 'message', text: RECOMMEND_NEW_FALLBACK_EMPTY, action: null };
  return outcome;
}

export async function runPetIntent(
  question: string,
  decision: PetIntentDecision,
  port: PetDataPort,
  signal: AbortSignal,
): Promise<PetHandlerOutcome> {
  try {
    switch (decision.intent) {
      case 'NEARBY_SAVED':
        return await handleNearbySaved(decision, port, signal);
      case 'RECOMMEND_UNVISITED':
        return await handleRecommendUnvisited(decision, port, signal);
      case 'SEARCH_LIBRARY':
        return await handleSearchLibrary(question, decision, port, signal);
      case 'RECALL_VISITS':
        return await handleRecallVisits(decision, port, signal);
      case 'PLAN_DAY':
        return { kind: 'plan-day', query: question, plannedForDate: plannedDateForTime(decision.slots.time, port.now()) };
      case 'SHOW_JOBS':
        return { kind: 'show-jobs' };
      case 'HELP':
        return { kind: 'help' };
      case 'RECOMMEND_NEW':
        // The host hands this to the recommendation input when it can; reaching here means it cannot (R4).
        return recommendNewFallback(await handleRecommendUnvisited(decision, port, signal));
    }
  } catch {
    if (signal.aborted) throw new Error('pet intent aborted');
    return READ_FAILED;
  }
}
