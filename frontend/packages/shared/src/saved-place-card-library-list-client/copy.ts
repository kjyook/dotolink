import type {
  SavedPlaceLibraryAppendPhase,
  SavedPlaceLibraryCopy,
  SavedPlaceLibraryInitialPhase,
} from "./types";

const copy = (
  title: string | null,
  body: string | null = null,
  actionLabel: string | null = null,
): SavedPlaceLibraryCopy => Object.freeze({ title, body, actionLabel });

export const SAVED_PLACE_LIBRARY_COPY = Object.freeze({
  initial: Object.freeze({
    loading: copy(null, "저장한 장소를 불러오는 중이에요."),
    loaded: copy(null),
    empty: copy(
      "저장한 장소가 없어요",
      "마음에 드는 장소를 저장하면 여기에 모여요.",
    ),
    retryable: copy("장소를 불러오지 못했어요.", null, "다시 시도"),
    confirmation: copy(
      "세션 확인이 필요해요.",
      "세션을 확인한 뒤 다시 시도해 주세요.",
      "세션 확인",
    ),
    login: copy(
      "로그인이 필요해요.",
      "저장한 장소를 보려면 로그인해 주세요.",
      "로그인",
    ),
    policy: copy(
      "약관 확인이 필요해요.",
      "저장한 장소를 보려면 약관에 동의해 주세요.",
      "약관 확인",
    ),
    terminal: copy("장소를 표시할 수 없어요.", "잠시 후 다시 이용해 주세요."),
  }),
  append: Object.freeze({
    idle: copy(null),
    fallback: copy(null, null, "다음 장소 불러오기"),
    loading: copy(null, "장소를 더 불러오는 중이에요."),
    retryable: copy("장소를 더 불러오지 못했어요.", null, "다시 시도"),
    refreshRequired: copy("목록이 변경됐어요.", null, "목록 새로고침"),
    terminal: copy(null, "장소를 더 불러올 수 없어요."),
    end: copy(null, "저장한 장소를 모두 불러왔어요."),
  }),
});

export function copyForInitialPhase(
  phase: SavedPlaceLibraryInitialPhase,
): SavedPlaceLibraryCopy {
  switch (phase) {
    case "loading":
      return SAVED_PLACE_LIBRARY_COPY.initial.loading;
    case "loaded":
      return SAVED_PLACE_LIBRARY_COPY.initial.loaded;
    case "empty":
      return SAVED_PLACE_LIBRARY_COPY.initial.empty;
    case "retryable-failed":
      return SAVED_PLACE_LIBRARY_COPY.initial.retryable;
    case "auth-required":
      return SAVED_PLACE_LIBRARY_COPY.initial.login;
    case "terminal-failed":
      return SAVED_PLACE_LIBRARY_COPY.initial.terminal;
  }
}

export function copyForAppendPhase(
  phase: SavedPlaceLibraryAppendPhase,
): SavedPlaceLibraryCopy {
  switch (phase) {
    case "idle":
      return SAVED_PLACE_LIBRARY_COPY.append.idle;
    case "loading":
      return SAVED_PLACE_LIBRARY_COPY.append.loading;
    case "retryable-failed":
      return SAVED_PLACE_LIBRARY_COPY.append.retryable;
    case "refresh-required":
      return SAVED_PLACE_LIBRARY_COPY.append.refreshRequired;
    case "terminal-failed":
      return SAVED_PLACE_LIBRARY_COPY.append.terminal;
    case "end":
      return SAVED_PLACE_LIBRARY_COPY.append.end;
  }
}
