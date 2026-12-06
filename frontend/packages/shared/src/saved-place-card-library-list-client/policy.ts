export const SAVED_PLACE_LIBRARY_LIST_ENDPOINT = "/api/v1/saved-place-cards";
export const SAVED_PLACE_LIBRARY_LIST_METHOD = "GET";
export const SAVED_PLACE_LIBRARY_REQUEST_DEADLINE_MS = 8_000;
export const SAVED_PLACE_LIBRARY_SUCCESS_BODY_CAP_BYTES = 256 * 1024;
export const SAVED_PLACE_LIBRARY_PROBLEM_BODY_CAP_BYTES = 8 * 1024;
export const SAVED_PLACE_LIBRARY_SENTINEL_END_ZONE = 240;

export const SAVED_PLACE_LIBRARY_QUERY_DEFAULTS = Object.freeze({
  retry: false,
  refetchOnWindowFocus: false,
  refetchOnReconnect: false,
  refetchOnMount: false,
  refetchInterval: false,
  cache: "process-memory-only" as const,
  requestCache: "no-store" as const,
});

export function createSavedPlaceLibraryCacheKey(
  principalEpoch: number,
): readonly ["saved-place-card-library-list", number] {
  if (!Number.isSafeInteger(principalEpoch) || principalEpoch < 0) {
    throw new Error("principalEpoch must be a non-negative safe integer");
  }
  return Object.freeze(["saved-place-card-library-list", principalEpoch]);
}
