import type { ClientPlaceProblem } from './client-problem';
import { isWellFormedUnicode, utf8ByteLength } from "../extraction/code-points";
import type { ResolvedPlaceCandidate } from "./types";

export const MANUAL_SEARCH_SCHEMA = "place-manual-search.v1" as const;
export const MANUAL_SEARCH_MAX_RESPONSE_BYTES = 65_536;
export const MANUAL_SEARCH_MAX_PROOF_BYTES = 32_768;
export type ManualSearchResponse = {
  schemaVersion: typeof MANUAL_SEARCH_SCHEMA;
  searchId: string;
  status: "FOUND" | "NO_CANDIDATE_FOUND";
  candidates: readonly ResolvedPlaceCandidate[];
  searchProof: string | null;
  expiresAt: string | null;
};
export type ManualSearchProblemCode =
  | "INVALID_INPUT"
  | "REQUEST_TOO_LARGE"
  | "KAKAO_TIMED_OUT"
  | "KAKAO_UNAVAILABLE"
  | "KAKAO_RATE_LIMITED"
  | "SEARCH_RESULT_TOO_LARGE"
  | "SEARCH_DISABLED";
export type ManualSearchProblem = {
  type: "https://pinpop.example/problems/place-manual-search";
  title: string;
  status: number;
  code: ManualSearchProblemCode;
  retryable: boolean;
};
export type PlaceSelectionProofResponse = {
  schemaVersion: "place-selection-proof.v1";
  saveProof: string;
  expiresAt: string;
  selectedCandidateIds: readonly string[];
};
export type PlaceSelectionProofRequest = {
  url: string;
  baseSaveProof: string | null;
  manualSearchProofs: readonly string[];
  selections: readonly (
    | { origin: "AUTO"; candidateId: string }
    | { origin: "MANUAL"; candidateId: string; sourceContext?: ManualSourceContext }
  )[];
};
const UUID =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const TOKEN = /^ppsp1\.[A-Za-z0-9_-]{1,32}\.[A-Za-z0-9_-]{16}\.[A-Za-z0-9_-]+$/;
function invalid(): never {
  throw new Error("Invalid place recovery response");
}
function exact(
  value: unknown,
  keys: readonly string[],
): Record<string, unknown> {
  if (!value || typeof value !== "object" || Array.isArray(value))
    return invalid();
  const object = value as Record<string, unknown>;
  if (
    Object.keys(object).length !== keys.length ||
    keys.some((key) => !Object.hasOwn(object, key))
  )
    return invalid();
  return object;
}
function text(value: unknown): string {
  if (typeof value !== "string" || !value.trim() || !isWellFormedUnicode(value))
    return invalid();
  return value;
}
function proof(value: unknown, limit: number): string {
  const parsed = text(value);
  if (!TOKEN.test(parsed) || utf8ByteLength(parsed) > limit) return invalid();
  return parsed;
}
function timestamp(value: unknown): string {
  const parsed = text(value);
  if (
    !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/.test(parsed) ||
    !Number.isFinite(Date.parse(parsed)) ||
    new Date(Date.parse(parsed)).toISOString().slice(0, 19) !==
      parsed.slice(0, 19)
  )
    return invalid();
  return parsed;
}
export function validateManualSearchQuery(value: string): string | null {
  if (
    !isWellFormedUnicode(value) ||
    /[\u0000-\u001f\u007f-\u009f]/u.test(value)
  )
    return null;
  const query = value.trim();
  return query.length > 0 && utf8ByteLength(query) <= 512 ? query : null;
}
const CANDIDATE_KEYS = [
  "candidateId",
  "provider",
  "providerPlaceId",
  "placeName",
  "categoryName",
  "categoryGroupCode",
  "categoryGroupName",
  "phone",
  "addressName",
  "roadAddressName",
  "longitude",
  "latitude",
  "placeUrl",
  "providerRank",
  "regionMatch",
] as const;
function candidate(value: unknown, searchId: string): ResolvedPlaceCandidate {
  const c = exact(value, CANDIDATE_KEYS);
  const id = text(c.providerPlaceId);
  if (
    !/^[0-9]{1,32}$/.test(id) ||
    c.provider !== "KAKAO" ||
    c.candidateId !== `ms:${searchId}:kakao:${id}` ||
    c.placeUrl !== `https://place.map.kakao.com/${id}` ||
    c.regionMatch !== "NOT_CONSTRAINED"
  )
    return invalid();
  text(c.placeName);
  for (const key of [
    "categoryName",
    "categoryGroupCode",
    "categoryGroupName",
    "phone",
    "addressName",
    "roadAddressName",
  ] as const)
    if (c[key] !== null) text(c[key]);
  if (c.addressName === null && c.roadAddressName === null) return invalid();
  if (
    typeof c.longitude !== "number" ||
    !Number.isFinite(c.longitude) ||
    Math.abs(c.longitude) > 180 ||
    typeof c.latitude !== "number" ||
    !Number.isFinite(c.latitude) ||
    Math.abs(c.latitude) > 90 ||
    typeof c.providerRank !== "number" ||
    !Number.isInteger(c.providerRank) ||
    c.providerRank < 1 ||
    c.providerRank > 5
  )
    return invalid();
  return c as unknown as ResolvedPlaceCandidate;
}
export function parseManualSearchResponse(
  value: unknown,
): ManualSearchResponse {
  const root = exact(value, [
    "schemaVersion",
    "searchId",
    "status",
    "candidates",
    "searchProof",
    "expiresAt",
  ]);
  if (
    root.schemaVersion !== MANUAL_SEARCH_SCHEMA ||
    typeof root.searchId !== "string" ||
    !UUID.test(root.searchId) ||
    !Array.isArray(root.candidates) ||
    root.candidates.length > 5
  )
    return invalid();
  const candidates = root.candidates.map((c) =>
    candidate(c, root.searchId as string),
  );
  if (
    new Set(candidates.map((c) => c.providerPlaceId)).size !==
      candidates.length ||
    candidates.some(
      (c, i) => i > 0 && c.providerRank <= candidates[i - 1]!.providerRank,
    )
  )
    return invalid();
  if (utf8ByteLength(JSON.stringify(root)) > MANUAL_SEARCH_MAX_RESPONSE_BYTES)
    return invalid();
  if (root.status === "NO_CANDIDATE_FOUND") {
    if (
      candidates.length ||
      root.searchProof !== null ||
      root.expiresAt !== null
    )
      return invalid();
    return {
      schemaVersion: MANUAL_SEARCH_SCHEMA,
      searchId: root.searchId,
      status: root.status,
      candidates,
      searchProof: null,
      expiresAt: null,
    };
  }
  if (root.status !== "FOUND" || !candidates.length) return invalid();
  return {
    schemaVersion: MANUAL_SEARCH_SCHEMA,
    searchId: root.searchId,
    status: root.status,
    candidates,
    searchProof: proof(root.searchProof, MANUAL_SEARCH_MAX_PROOF_BYTES),
    expiresAt: timestamp(root.expiresAt),
  };
}
const PROBLEMS: Record<ManualSearchProblemCode, readonly [number, boolean]> = {
  INVALID_INPUT: [400, false],
  REQUEST_TOO_LARGE: [413, false],
  KAKAO_TIMED_OUT: [504, true],
  KAKAO_UNAVAILABLE: [502, true],
  KAKAO_RATE_LIMITED: [429, true],
  SEARCH_RESULT_TOO_LARGE: [502, false],
  SEARCH_DISABLED: [503, false],
};
export function parseManualSearchProblem(
  value: unknown,
  status: number,
): ManualSearchProblem {
  const root = exact(value, ["type", "title", "status", "code", "retryable"]);
  if (
    root.type !== "https://pinpop.example/problems/place-manual-search" ||
    typeof root.code !== "string" ||
    !Object.hasOwn(PROBLEMS, root.code)
  )
    return invalid();
  const tuple = PROBLEMS[root.code as ManualSearchProblemCode];
  if (
    root.status !== status ||
    status !== tuple[0] ||
    root.retryable !== tuple[1]
  )
    return invalid();
  const title = text(root.title);
  if (
    (root.code === "REQUEST_TOO_LARGE" && title !== "Request body too large") ||
    (root.code === "SEARCH_RESULT_TOO_LARGE" &&
      title !== "Search result too large")
  )
    return invalid();
  return root as unknown as ManualSearchProblem;
}
export function parsePlaceSelectionProofResponse(
  value: unknown,
  expectedIds: readonly string[],
): PlaceSelectionProofResponse {
  const root = exact(value, [
    "schemaVersion",
    "saveProof",
    "expiresAt",
    "selectedCandidateIds",
  ]);
  if (
    root.schemaVersion !== "place-selection-proof.v1" ||
    !Array.isArray(root.selectedCandidateIds) ||
    root.selectedCandidateIds.length < 1 ||
    root.selectedCandidateIds.length > 10 ||
    root.selectedCandidateIds.length !== expectedIds.length ||
    root.selectedCandidateIds.some((id, index) => id !== expectedIds[index]) ||
    new Set(root.selectedCandidateIds).size !== root.selectedCandidateIds.length
  )
    return invalid();
  return {
    schemaVersion: "place-selection-proof.v1",
    saveProof: proof(root.saveProof, 135_168),
    expiresAt: timestamp(root.expiresAt),
    selectedCandidateIds: [...expectedIds],
  };
}

export type ManualSourceContext = { jobId: string; resultRevision: number; placeContextId: string };
export type ManualPlaceSelection = {
  sourceContext?: ManualSourceContext;
  rowKey: string;
  candidate: ResolvedPlaceCandidate;
  searchProof: string;
  expiresAt: string;
};
export interface ManualSearchShape {
  readonly status: string; readonly candidates: readonly { readonly candidateId: string }[];
  readonly searchProof: string | null; readonly expiresAt: string | null;
}
export type ManualSearchDraft<R extends ManualSearchShape = ManualSearchResponse> = {
  generation: string;
  rowKey: string;
  query: string;
  requestRevision: number;
  status: "INPUT" | "SEARCHING" | "RESULTS" | "EMPTY" | "ERROR" | "CONFIRMING";
  result: R | null;
  selectedCandidateId: string | null;
  errorRetryable?: boolean;
  error: ManualSearchProblemCode | "UNAVAILABLE" | "INVALID_QUERY" | null | (R extends ManualSearchResponse ? never : ClientPlaceProblem["code"]);
};
export type ManualSearchDraftEvent<R extends ManualSearchShape = ManualSearchResponse> =
  | { type: "EDIT"; query: string }
  | { type: "SUBMIT" }
  | {
      type: "RESULT";
      generation: string;
      revision: number;
      result: R;
    }
  | {
      type: "FAILED";
      generation: string;
      revision: number;
      code: ManualSearchDraft<R>["error"];
      retryable?: boolean;
    }
  | { type: "SELECT"; candidateId: string }
  | { type: "CONFIRM" }
  | { type: "BACK_TO_RESULTS" };
export function createManualSearchDraft<R extends ManualSearchShape = ManualSearchResponse>(
  generation: string,
  rowKey: string,
  query = "",
): ManualSearchDraft<R> {
  return {
    generation,
    rowKey,
    query,
    requestRevision: 0,
    status: "INPUT",
    result: null,
    selectedCandidateId: null,
    error: null,
  };
}
export function reduceManualSearchDraft<R extends ManualSearchShape>(
  state: ManualSearchDraft<R>,
  event: ManualSearchDraftEvent<R>,
): ManualSearchDraft<R> {
  switch (event.type) {
    case "EDIT":
      return {
        ...state,
        query: event.query,
        status: "INPUT",
        result: null,
        selectedCandidateId: null,
        error: null,
        requestRevision: state.requestRevision + 1,
      };
    case "SUBMIT": {
      const query = validateManualSearchQuery(state.query);
      if (query === null) return { ...state, error: "INVALID_QUERY" };
      return {
        ...state,
        query,
        status: "SEARCHING",
        result: null,
        selectedCandidateId: null,
        error: null,
        requestRevision: state.requestRevision + 1,
      };
    }
    case "RESULT":
      if (
        event.generation !== state.generation ||
        event.revision !== state.requestRevision ||
        state.status !== "SEARCHING"
      )
        return state;
      return {
        ...state,
        result: event.result,
        status: event.result.status === "FOUND" ? "RESULTS" : "EMPTY",
        selectedCandidateId: null,
        error: null,
      };
    case "FAILED":
      if (
        event.generation !== state.generation ||
        event.revision !== state.requestRevision ||
        state.status !== "SEARCHING"
      )
        return state;
      return {
        ...state,
        status: "ERROR",
        error: event.code,
        errorRetryable: event.retryable,
        result: null,
        selectedCandidateId: null,
      };
    case "SELECT":
      if (
        state.status !== "RESULTS" ||
        !state.result?.candidates.some(
          (c) => c.candidateId === event.candidateId,
        )
      )
        return state;
      return { ...state, selectedCandidateId: event.candidateId };
    case "CONFIRM":
      return state.status === "RESULTS" && state.selectedCandidateId !== null
        ? { ...state, status: "CONFIRMING" }
        : state;
    case "BACK_TO_RESULTS":
      return state.status === "CONFIRMING"
        ? { ...state, status: "RESULTS" }
        : state;
  }
}
export function confirmManualSearchDraft(
  state: ManualSearchDraft,
  nowMs: number,
  otherSelectedProviderIds: readonly string[],
): ManualPlaceSelection | null {
  const candidate = state.result?.candidates.find(
    (c) => c.candidateId === state.selectedCandidateId,
  );
  if (
    state.status !== "CONFIRMING" ||
    !candidate ||
    !state.result?.searchProof ||
    !state.result.expiresAt ||
    !Number.isFinite(nowMs) ||
    nowMs >= Date.parse(state.result.expiresAt) ||
    otherSelectedProviderIds.length >= 10 ||
    otherSelectedProviderIds.includes(candidate.providerPlaceId)
  )
    return null;
  return {
    rowKey: state.rowKey,
    candidate,
    searchProof: state.result.searchProof,
    expiresAt: state.result.expiresAt,
  };
}
export function createPlaceSelectionProofRequest(
  url: string,
  baseSaveProof: string | null,
  orderedSelections: readonly (
    | { origin: "AUTO"; candidateId: string }
    | { origin: "MANUAL"; selection: ManualPlaceSelection }
  )[],
): PlaceSelectionProofRequest {
  if (!orderedSelections.length || orderedSelections.length > 10)
    return invalid();
  const tokens: string[] = [];
  const selections = orderedSelections.map((item) => {
    if (item.origin === "AUTO") return item;
    if (!tokens.includes(item.selection.searchProof))
      tokens.push(item.selection.searchProof);
    const context = item.selection.sourceContext;
    if (context && (!UUID.test(context.jobId) || !Number.isSafeInteger(context.resultRevision)
        || context.resultRevision < 1 || !/^pc-(?:[1-9]|10)$/.test(context.placeContextId))) return invalid();
    return {
      origin: "MANUAL" as const,
      candidateId: item.selection.candidate.candidateId,
      ...(item.selection.sourceContext ? { sourceContext: item.selection.sourceContext } : {}),
    };
  });
  if (new Set(selections.map((s) => s.candidateId)).size !== selections.length)
    return invalid();
  return { url, baseSaveProof, manualSearchProofs: tokens, selections };
}

/** Display labels for manual observations never become Caption evidence or a source context. */
export function projectManualPlaceRows<R extends import("./selection").CandidateChoiceRow>(
  rows: readonly R[],
  selections: readonly ManualPlaceSelection[],
): readonly (R | import("./projection").PlaceResolutionRowViewModel)[] {
  const replacements = new Map(
    selections.map((selection) => [selection.rowKey, selection]),
  );
  const project = (
    selection: ManualPlaceSelection,
  ): import("./projection").PlaceResolutionRowViewModel => ({
    placeContextId: selection.rowKey,
    captionPlaceName: selection.candidate.placeName,
    addressHint: null,
    state: "SINGLE_CANDIDATE",
    retryable: false,
    candidates: [
      {
        candidateId: selection.candidate.candidateId,
        provider: "KAKAO",
        providerPlaceName: selection.candidate.placeName,
        displayAddress:
          selection.candidate.roadAddressName ??
          selection.candidate.addressName ??
          "",
        categoryName: selection.candidate.categoryName,
        longitude: selection.candidate.longitude,
        latitude: selection.candidate.latitude,
        placeUrl: selection.candidate.placeUrl,
        isRegionVerified: false,
      },
    ],
  });
  const result = rows.map((row) => {
    const replacement = replacements.get(row.placeContextId);
    if (!replacement) return row;
    replacements.delete(row.placeContextId);
    return project(replacement);
  });
  for (const selection of replacements.values())
    result.push(project(selection));
  return result;
}

export type RecoveryOrderedSelection =
  | { origin: "AUTO"; candidateId: string }
  | { origin: "MANUAL"; selection: ManualPlaceSelection };
export function collectRecoverySelections(
  rows: readonly Pick<import("./selection").CandidateChoiceRow, "placeContextId">[],
  selected: import("./selection").PlaceSelectionState,
  manual: readonly ManualPlaceSelection[],
  automaticIds: readonly string[] | Readonly<Record<string, string>>,
): readonly RecoveryOrderedSelection[] {
  const result: RecoveryOrderedSelection[] = [];
  for (const row of rows) {
    const id = selected[row.placeContextId];
    if (!id) continue;
    const value = manual.find(
      (item) =>
        item.rowKey === row.placeContextId && item.candidate.candidateId === id,
    );
    if (value) result.push({ origin: "MANUAL", selection: value });
    else {
      const proofId = Array.isArray(automaticIds)
        ? automaticIds.includes(id)
          ? id
          : undefined
        : (automaticIds as Readonly<Record<string, string>>)[id];
      if (proofId) result.push({ origin: "AUTO", candidateId: proofId });
    }
  }
  return result;
}
