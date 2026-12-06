const status = (title: string, body: string) => Object.freeze({ title, body });

export const SAVED_PLACE_CARD_DETAIL_COPY = Object.freeze({
  initialLoading: "카드 정보를 불러오고 있어요",
  detailFailure: Object.freeze({
    title: "카드 정보를 불러오지 못했어요",
    body: "네트워크 상태를 확인한 뒤 다시 시도해 주세요. 저장된 카드 데이터는 변경되지 않아요.",
    actionLabel: "다시 시도",
  }),
  preparing: Object.freeze({
    status: status(
      "AI가 장소 정보를 확인하고 있어요",
      "영업시간과 웹 근거를 확인하는 중이에요.",
    ),
    withCaptionHours: status(
      "AI가 장소 정보를 확인하고 있어요",
      "카카오맵 영업시간과 웹 정보를 찾는 중이에요.",
    ),
    badge: "AI 검색 중",
  }),
  preparingDelayed: status(
    "정보 확인이 평소보다 오래 걸리고 있어요",
    "자동 확인은 멈췄어요. 잠시 후 다시 열어 주세요.",
  ),
  webInformationHeading: "웹 출처에서 찾은 정보",
  readyBadge: "출처 요약",
  sourceNotice:
    "웹 출처의 소개·후기를 모았어요. 가격·주차·운영 정보는 달라질 수 있으니 방문 전에 확인해 주세요.",
  partial: status(
    "일부 웹 정보만 확인했어요",
    "확인된 정보와 저장된 게시글 정보만 표시하고 있어요.",
  ),
  failed: status(
    "웹 정보를 가져오지 못했어요",
    "저장된 카드와 게시글 정보는 그대로 볼 수 있어요.",
  ),
  failedBadge: "웹 조사 실패",
  failedInline: status(
    "웹 근거 확인에 실패했어요.",
    "확인된 카드와 게시글 정보만 표시하고 있어요.",
  ),
  absent: status(
    "저장된 카드 정보를 보여드려요",
    "웹에서 확인한 정보는 아직 없어요.",
  ),
  webInformationEmpty: "웹 출처에서 표시할 정보를 찾지 못했어요.",
  pendingValue: "확인 중…",
  confirmationDelayedValue: "확인 지연",
  unavailable: Object.freeze({
    businessHours: "영업시간 정보 없음",
    price: "가격 정보 없음",
    parking: "주차 정보 없음",
    menu: "메뉴 정보 없음",
  }),
  unconfirmed: "확인하지 못함",
  visitCount: "-",
  captionProvenance: Object.freeze({
    heading: "게시글에서 언급한 영업시간",
    warning:
      "게시글에 언급된 영업시간이에요. 최신 정보가 아닐 수 있으니 방문 전에 매장에 직접 확인해 주세요.",
  }),
  placeholder: Object.freeze({
    message: "개발 예정입니다.",
    durationMs: 2_000,
  }),
  openerFailure: Object.freeze({
    message: "링크를 열지 못했어요.",
    durationMs: 2_000,
  }),
});
