import type { AuthCleanupScope } from "../auth";
import type { SavedPlaceLibraryAuthProjection } from "../saved-place-card-library-list-client";

export const SAVED_PLACE_CARD_DETAIL_PHASES = [
  "INITIAL_LOADING",
  "PREPARING",
  "PREPARING_DELAYED",
  "READY",
  "PARTIAL",
  "FAILED",
  "ENRICHMENT_ABSENT",
  "DETAIL_GET_FAILED",
  "AUTH_RECOVERING",
  "AUTH_RETRYABLE",
  "AUTH_CONFIRM_SESSION",
  "AUTH_LOGIN_REQUIRED",
  "AUTH_POLICY_REQUIRED",
  "AUTH_TERMINAL",
] as const;
export type SavedPlaceCardDetailPhase =
  (typeof SAVED_PLACE_CARD_DETAIL_PHASES)[number];

export type SavedPlaceCardDetailBodyPhase = Extract<
  SavedPlaceCardDetailPhase,
  | "PREPARING"
  | "PREPARING_DELAYED"
  | "READY"
  | "PARTIAL"
  | "FAILED"
  | "ENRICHMENT_ABSENT"
>;

export type SavedPlaceCardDetailAuthPhase = Extract<
  SavedPlaceCardDetailPhase,
  | "AUTH_RECOVERING"
  | "AUTH_RETRYABLE"
  | "AUTH_CONFIRM_SESSION"
  | "AUTH_LOGIN_REQUIRED"
  | "AUTH_POLICY_REQUIRED"
  | "AUTH_TERMINAL"
>;

export interface SavedPlaceCardDetailCopy {
  readonly title: string | null;
  readonly body: string | null;
  readonly actionLabel: string | null;
}

export type SavedPlaceCardDetailHeroMedia =
  | Readonly<{
      kind: "REMOTE";
      url: string;
      accessibilityLabel: string;
      fallbackAccessibilityLabel: "대표 이미지 없음";
    }>
  | Readonly<{
      kind: "FALLBACK";
      accessibilityLabel: "대표 이미지 없음";
    }>;

export interface SavedPlaceCardDetailHeroPresentation {
  readonly title: string;
  readonly location: string;
  readonly savedLabel: string;
  readonly keywords: readonly string[];
  readonly media: SavedPlaceCardDetailHeroMedia;
  readonly description: null;
  readonly durationLabel: null;
  readonly showPlayOverlay: false;
}

export interface SavedPlaceCardDetailSourceInformationBlock {
  readonly summary: string | null;
  readonly keywordLine: string | null;
}

export type SavedPlaceCardDetailExternalTarget =
  "REPRESENTATIVE_SOURCE" | "KAKAO_SEARCH" | "CITATION" | "NAVER_MAP";

export type SavedPlaceCardDetailExternalActionId =
  "OPEN_REPRESENTATIVE_SOURCE" | "OPEN_KAKAO_SEARCH" | "OPEN_CITATION" | "OPEN_NAVER_MAP";

export interface SavedPlaceCardDetailExternalAction {
  readonly id: SavedPlaceCardDetailExternalActionId;
  readonly target: SavedPlaceCardDetailExternalTarget;
  readonly label: string;
  readonly url: string;
  readonly originalUnavailable?: true;
  readonly naver?: import('../place-resolution/neutral').NeutralMapAction;
}

export type SavedPlaceCardDetailDirectionsAction =
  | Readonly<{id: 'OPEN_NAVER_MAP'; target: 'NAVER_MAP'; label: ReturnType<typeof import('../place-resolution/neutral').naverMapActionLabel>; url: string; naver: import('../place-resolution/neutral').NeutralMapAction}>
  | Readonly<{
      id: "START_SAVED_PLACE_WALKING_ROUTE";
      label: "길찾기";
      cardId: string;
    }>
  | Readonly<{
      id: "OPEN_KAKAO_SEARCH";
      target: "KAKAO_SEARCH";
      label: "카카오맵 검색";
      url: string;
    }>;

export interface SavedPlaceCardDetailWebInformationUnit {
  readonly text: string;
  readonly citations: readonly SavedPlaceCardDetailExternalAction[];
}

export const SAVED_PLACE_CARD_DETAIL_WEB_INFORMATION_KINDS = [
  "LOADING",
  "SUMMARY_ITEMS",
  "ATOMIC_FALLBACK",
  "EMPTY",
  "FAILED",
  "ABSENT",
] as const;
export type SavedPlaceCardDetailWebInformationKind =
  (typeof SAVED_PLACE_CARD_DETAIL_WEB_INFORMATION_KINDS)[number];

export interface SavedPlaceCardDetailWebInformationPresentation {
  readonly heading: "웹 출처에서 찾은 정보";
  readonly kind: SavedPlaceCardDetailWebInformationKind;
  readonly badge: "AI 검색 중" | "출처 요약" | "웹 조사 실패" | null;
  readonly units: readonly SavedPlaceCardDetailWebInformationUnit[];
  readonly keywordLine: string | null;
  readonly title: string | null;
  readonly body: string | null;
  readonly activity: "SHIMMER" | "STATIC_HIGHLIGHT" | null;
}

export type SavedPlaceCardDetailBusinessDay =
  "MON" | "TUE" | "WED" | "THU" | "FRI" | "SAT" | "SUN";

export type SavedPlaceCardDetailBusinessHoursPresentation =
  | Readonly<{
      kind: "KAKAO" | "WEB";
      currentDay: SavedPlaceCardDetailBusinessDay;
      compactValue: string;
      compactValuesByDay: Readonly<
        Record<SavedPlaceCardDetailBusinessDay, string>
      >;
      fullLines: readonly string[];
      exceptionNotice: "예외 일정 있음" | null;
      disclosable: true;
      nextSeoulMidnightEpochMs: number;
    }>
  | Readonly<{
      kind: "CAPTION" | "MAP_FIRST";
      compactValue: string;
      fullLines: readonly string[];
      exceptionNotice: null;
      disclosable: boolean;
      nextSeoulMidnightEpochMs: null;
    }>
  | Readonly<{
      kind: "NONE";
      compactValue: null;
      fullLines: readonly [];
      exceptionNotice: null;
      disclosable: false;
      nextSeoulMidnightEpochMs: null;
    }>;

export interface SavedPlaceCardDetailCaptionProvenance {
  readonly heading: "게시글에서 언급한 영업시간";
  readonly warning: "게시글에 언급된 영업시간이에요. 최신 정보가 아닐 수 있으니 방문 전에 매장에 직접 확인해 주세요.";
}

export const SAVED_PLACE_CARD_DETAIL_DISCLOSURE_TARGETS = [
  "BUSINESS_HOURS",
  "REPRESENTATIVE_MENU",
  "PRICE_RANGE",
  "PARKING",
] as const;
export type SavedPlaceCardDetailDisclosureTarget =
  (typeof SAVED_PLACE_CARD_DETAIL_DISCLOSURE_TARGETS)[number];
export type SavedPlaceCardDetailExpandedDetail =
  SavedPlaceCardDetailDisclosureTarget | null;

export interface SavedPlaceCardDetailDisclosureControl {
  readonly target: SavedPlaceCardDetailDisclosureTarget;
  readonly panelId:
    | "saved-place-detail-business-hours-panel"
    | "saved-place-detail-representative-menu-panel"
    | "saved-place-detail-price-panel"
    | "saved-place-detail-parking-panel";
  readonly accessibilityLabel:
    | "영업시간 전체 보기"
    | "영업시간 접기"
    | "메뉴 정보 펼치기"
    | "메뉴 정보 접기"
    | "가격 정보 펼치기" | "가격 정보 접기"
    | "주차 정보 펼치기" | "주차 정보 접기";
  readonly expanded: boolean;
  readonly overlayLines: readonly string[];
  readonly citations: readonly SavedPlaceCardDetailExternalAction[];
  readonly fieldLocalOverlay: true;
  readonly affectsGridLayout: false;
}

export const SAVED_PLACE_CARD_DETAIL_GRID_CELL_IDS = [
  "PLACE",
  "BUSINESS_HOURS",
  "PRICE_RANGE",
  "PARKING",
  "REPRESENTATIVE_MENU",
  "VISIT_COUNT",
] as const;
export type SavedPlaceCardDetailGridCellId =
  (typeof SAVED_PLACE_CARD_DETAIL_GRID_CELL_IDS)[number];

export interface SavedPlaceCardDetailConfirmationProgress {
  readonly kind: "RUNNING" | "STOPPED";
  readonly elapsedSeconds: number;
  readonly label: string;
}

export interface SavedPlaceCardDetailGridCell {
  readonly id: SavedPlaceCardDetailGridCellId;
  readonly label:
    "장소" | "운영 시간" | "가격대" | "주차장" | "메뉴" | "방문 횟수";
  readonly value: string;
  readonly confirmationProgress: SavedPlaceCardDetailConfirmationProgress | null;
  readonly activity: "SHIMMER" | "STATIC_HIGHLIGHT" | null;
  readonly disclosure: SavedPlaceCardDetailDisclosureControl | null;
  readonly notice?: string;
  readonly unresolvedAlternatives?: readonly string[];
}

export type SavedPlaceCardDetailInfoGrid = readonly [
  SavedPlaceCardDetailGridCell,
  SavedPlaceCardDetailGridCell,
  SavedPlaceCardDetailGridCell,
  SavedPlaceCardDetailGridCell,
  SavedPlaceCardDetailGridCell,
  SavedPlaceCardDetailGridCell,
];

export const SAVED_PLACE_CARD_DETAIL_PLACEHOLDER_CONTROL_IDS = [
  "CALENDAR",
  "SHARE",
  "MORE",
] as const;
export type SavedPlaceCardDetailPlaceholderControlId =
  (typeof SAVED_PLACE_CARD_DETAIL_PLACEHOLDER_CONTROL_IDS)[number];

export interface SavedPlaceCardDetailPlaceholderControl {
  readonly id: SavedPlaceCardDetailPlaceholderControlId;
  readonly label: "캘린더 추가" | "공유" | "더보기";
  readonly accessibilityDescription: "개발 예정입니다.";
}

export interface SavedPlaceCardDetailStatusMessage {
  readonly title: string;
  readonly body: string;
}

export interface SavedPlaceCardDetailBodyPresentation {
  /** New projection: null hides the entire region; undefined retains legacy presentation. */
  readonly naturalDescription?: string | null;
  readonly origin?: "KAKAO_VERIFIED" | "USER_CONFIRMED" | "NAVER";
  readonly providerMapAction?: SavedPlaceCardDetailExternalAction;
  readonly phase: SavedPlaceCardDetailBodyPhase;
  readonly hero: SavedPlaceCardDetailHeroPresentation;
  readonly statusMessage: SavedPlaceCardDetailStatusMessage | null;
  readonly sourceInformationHeading:
    "게시글에서 찾은 장소 정보" | "장소 메모" | null;
  readonly sourceInformation: readonly SavedPlaceCardDetailSourceInformationBlock[];
  readonly webInformation: SavedPlaceCardDetailWebInformationPresentation;
  readonly showMenuAndPrice: boolean;
  readonly infoGrid: SavedPlaceCardDetailInfoGrid;
  readonly businessHours: SavedPlaceCardDetailBusinessHoursPresentation;
  readonly menuItems: readonly string[];
  readonly captionProvenance: SavedPlaceCardDetailCaptionProvenance | null;
  readonly representativeSourceAction: SavedPlaceCardDetailExternalAction;
  readonly directionsAction: SavedPlaceCardDetailDirectionsAction;
  readonly placeholderControls: readonly SavedPlaceCardDetailPlaceholderControl[];
  readonly expandedDetail: SavedPlaceCardDetailExpandedDetail;
  readonly reduceMotion: boolean;
}

export type SavedPlaceCardDetailAuthPublicAction =
  | Readonly<{ type: "RETRY"; retryNotBeforeEpochMs: number | null }>
  | Readonly<{ type: "CONFIRM_SESSION" }>
  | Readonly<{ type: "LOGIN" }>
  | Readonly<{ type: "SHOW_POLICY_CONSENT" }>;

export interface SavedPlaceCardDetailAuthPresentation {
  readonly channel: "web" | "native";
  readonly phase: SavedPlaceCardDetailAuthPhase;
  readonly copy: SavedPlaceCardDetailCopy;
  readonly action: SavedPlaceCardDetailAuthPublicAction | null;
  readonly cleanup: AuthCleanupScope;
  readonly sourceProjection: SavedPlaceLibraryAuthProjection;
}

export interface SavedPlaceCardDetailRequestFence {
  readonly cardId: string;
  readonly principalEpoch: number;
  readonly detailGeneration: number;
  readonly logicalDispatch: number;
}

export interface SavedPlaceCardDetailAuthOperationFence {
  readonly cardId: string;
  readonly principalEpoch: number;
  readonly detailGeneration: number;
}

export type SavedPlaceCardDetailRequestCause =
  "INITIAL" | "MANUAL_RETRY" | "POLL" | "AUTH_RECOVERY" | "FOREGROUND_RESUME";

export interface SavedPlaceCardDetailDispatch {
  readonly type: "DISPATCH_DETAIL_GET";
  readonly cause: SavedPlaceCardDetailRequestCause;
  readonly fence: SavedPlaceCardDetailRequestFence;
  readonly path: string;
  readonly alreadyRanAutomaticAuth: boolean;
  readonly anchoredSlotIndex: number | null;
}

export interface SavedPlaceCardDetailPollState {
  readonly confirmationElapsedSeconds: number;
  readonly t0EpochMs: number | null;
  readonly boundaryEpochMs: number | null;
  readonly nextAnchoredSlotIndex: number;
  readonly logicalDispatchCount: number;
}

export type SavedPlaceCardDetailFocusTarget =
  "BUSINESS_HOURS_CELL" | "REPRESENTATIVE_MENU_CELL" | "PRICE_RANGE_CELL" | "PARKING_CELL" | null;

export interface SavedPlaceCardDetailNotice {
  readonly generation: number;
  readonly message: "개발 예정입니다." | "링크를 열지 못했어요." | "직접 저장한 카드라 원본이 없어요.";
  readonly durationMs: 2_000;
}

export interface SavedPlaceCardDetailClientState {
  readonly phase: SavedPlaceCardDetailPhase;
  readonly canonicalCardId: string | null;
  readonly invalidTarget: boolean;
  readonly invalidCardIdInput: unknown;
  readonly principalEpoch: number;
  readonly detailGeneration: number;
  readonly alreadyRanAutomaticAuth: boolean;
  readonly presentation: SavedPlaceCardDetailBodyPresentation | null;
  readonly auth: SavedPlaceCardDetailAuthPresentation | null;
  readonly authOperationFence: SavedPlaceCardDetailAuthOperationFence | null;
  readonly activeRequest: SavedPlaceCardDetailDispatch | null;
  readonly poll: SavedPlaceCardDetailPollState;
  readonly notice: SavedPlaceCardDetailNotice | null;
  readonly noticeGeneration: number;
  readonly openerAttemptGeneration: number;
  readonly focusTarget: SavedPlaceCardDetailFocusTarget;
}

export type SavedPlaceCardDetailAuthRuntimeIntent =
  | Readonly<{
      type: "RUN_AUTOMATIC_AUTH";
      operation: "refresh" | "reload-session";
      fence: SavedPlaceCardDetailAuthOperationFence;
    }>
  | Readonly<{
      type: "CONFIRM_SESSION";
      fence: SavedPlaceCardDetailAuthOperationFence;
    }>
  | Readonly<{
      type: "LOGIN";
      channel: "native";
      returnTarget: "archive";
    }>
  | Readonly<{ type: "LOGIN"; channel: "web" }>
  | Readonly<{
      type: "SHOW_POLICY_CONSENT";
      channel: "native";
      returnTarget: "archive";
    }>
  | Readonly<{ type: "SHOW_POLICY_CONSENT"; channel: "web" }>;

export type SavedPlaceCardDetailTransportRuntimeEffect = Readonly<{
  type: "ABORT_DETAIL_REQUEST";
  fence: SavedPlaceCardDetailRequestFence;
}>;

export type SavedPlaceCardDetailEffect =
  | Readonly<{
      type: "SHOW_LOCAL_NOTICE";
      message: "개발 예정입니다." | "링크를 열지 못했어요." | "직접 저장한 카드라 원본이 없어요.";
      durationMs: 2_000;
    }>
  | Readonly<{
      type: "OPEN_VERIFIED_EXTERNAL_URL";
      target: SavedPlaceCardDetailExternalTarget;
      url: string;
      openerAttemptGeneration: number;
    }>;

export type SavedPlaceCardDetailRootIntent =
  | Readonly<{ type: "BACK_TO_ARCHIVE" }>
  | Readonly<{ type: "START_SAVED_PLACE_WALKING_ROUTE"; cardId: string }>;

export interface SavedPlaceCardDetailTransition {
  readonly state: SavedPlaceCardDetailClientState;
  readonly dispatch: SavedPlaceCardDetailDispatch | null;
  readonly effect: SavedPlaceCardDetailEffect | null;
  readonly rootIntent: SavedPlaceCardDetailRootIntent | null;
  readonly authRuntime: SavedPlaceCardDetailAuthRuntimeIntent | null;
  readonly transportRuntime: SavedPlaceCardDetailTransportRuntimeEffect | null;
}

export type SavedPlaceCardDetailCleanupReason =
  | "UNMOUNT"
  | "CARD_ID_CHANGE"
  | "PRINCIPAL_CHANGE"
  | "NATIVE_BACKGROUND"
  | "BACK";
