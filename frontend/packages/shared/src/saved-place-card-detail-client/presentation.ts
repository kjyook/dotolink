import {naverMapActionLabel} from '../place-resolution/neutral';
import type {ClientSavedPlaceDetailResponse, NeutralSavedPlaceDetail} from './neutral';
import {
  createSavedPlaceCardDetailConfirmationProgress,
  projectSavedPlaceCardDetailConfirmationProgress,
} from "./confirmation";
import { utf8ByteLength } from "../extraction/code-points";
import { classifySavedPlaceLibraryCategory } from "../saved-place-card-library-list-client/presentation";
import type {
  SavedPlaceCardDetailV2Response,
  SavedPlaceCardEnrichmentFact,
  MapFirstSavedEnrichment,
  MapFirstField,
} from "../saved-place-card-query";
import { projectSavedPlaceCardDetailBusinessHours } from "./business-hours";
import { SAVED_PLACE_CARD_DETAIL_COPY } from "./copy";
import {
  SAVED_PLACE_CARD_DETAIL_BUSINESS_HOURS_PANEL_ID,
  SAVED_PLACE_CARD_DETAIL_REPRESENTATIVE_MENU_PANEL_ID,
} from "./policy";
import {
  formatSavedPlaceCardDetailSavedLabel,
  projectSavedPlaceCardDetailSeoulDay,
} from "./time";
import type {
  SavedPlaceCardDetailBodyPhase,
  SavedPlaceCardDetailBodyPresentation,
  SavedPlaceCardDetailDisclosureControl,
  SavedPlaceCardDetailDisclosureTarget,
  SavedPlaceCardDetailExpandedDetail,
  SavedPlaceCardDetailExternalAction,
  SavedPlaceCardDetailFocusTarget,
  SavedPlaceCardDetailGridCell,
  SavedPlaceCardDetailGridCellId,
  SavedPlaceCardDetailHeroMedia,
  SavedPlaceCardDetailInfoGrid,
  SavedPlaceCardDetailSourceInformationBlock,
  SavedPlaceCardDetailStatusMessage,
  SavedPlaceCardDetailWebInformationPresentation,
  SavedPlaceCardDetailWebInformationUnit,
} from "./types";

export interface SavedPlaceCardDetailPresentationInput {
  readonly placeProfile?: import('../place-resolution/neutral').PlaceEffectiveProfile;
  readonly currentEpochMs?: number;
  readonly reduceMotion?: boolean;
  readonly thumbnailLoadFailed?: boolean;
}

const freezeArray = <T>(items: readonly T[]): readonly T[] =>
  Object.freeze([...items]);

const sourceContextDuplicateKey = (value: string): string => {
  const isContractWhitespace = (codePoint: number): boolean =>
    (codePoint >= 0x0009 && codePoint <= 0x000d) ||
    codePoint === 0x0020 ||
    codePoint === 0x00a0 ||
    codePoint === 0x1680 ||
    (codePoint >= 0x2000 && codePoint <= 0x200a) ||
    codePoint === 0x2028 ||
    codePoint === 0x2029 ||
    codePoint === 0x202f ||
    codePoint === 0x205f ||
    codePoint === 0x3000 ||
    codePoint === 0xfeff;

  let compacted = "";
  let pendingSeparator = false;
  for (const character of value.normalize("NFKC")) {
    if (isContractWhitespace(character.codePointAt(0) ?? 0)) {
      pendingSeparator = compacted.length > 0;
      continue;
    }
    if (pendingSeparator) compacted += " ";
    compacted += character;
    pendingSeparator = false;
  }
  return compacted.toLowerCase();
};

const firstRetainedKeywords = (
  values: readonly string[],
): readonly string[] => {
  const seen = new Set<string>();
  const retained: string[] = [];
  for (const value of values) {
    const normalized = value.normalize("NFKC");
    const forbidden = /[\p{Cc}\p{Cf}\u2028\u2029.?!。！？…"'“”‘’]/u;
    if (
      [...value].length > 16 ||
      utf8ByteLength(value) > 64 ||
      forbidden.test(value) ||
      forbidden.test(normalized)
    ) {
      continue;
    }
    const key = sourceContextDuplicateKey(value);
    if (key.length === 0 || key.split(" ").length > 3 || seen.has(key)) continue;
    seen.add(key);
    retained.push(value);
    if (retained.length === 3) break;
  }
  return freezeArray(retained);
};

const phaseFromResponse = (
  response: SavedPlaceCardDetailV2Response,
): SavedPlaceCardDetailBodyPhase => {
  if (response.placeEnrichment === null) return "ENRICHMENT_ABSENT";
  return response.placeEnrichment.status;
};

const projectHeroKeywords = (
  response: SavedPlaceCardDetailV2Response,
  phase: SavedPlaceCardDetailBodyPhase,
): readonly string[] => {
  const sourceKeywords = firstRetainedKeywords(
    response.sourceContexts.flatMap((context) => [...context.keywords]),
  );
  if (sourceKeywords.length > 0) return sourceKeywords;
  if (
    (phase === "READY" || phase === "PARTIAL") &&
    response.placeEnrichment !== null
  ) {
    return firstRetainedKeywords(response.placeEnrichment.keywords);
  }
  return sourceKeywords;
};

const projectSourceInformation = (
  response: SavedPlaceCardDetailV2Response,
): readonly SavedPlaceCardDetailSourceInformationBlock[] =>
  freezeArray(
    response.sourceContexts.flatMap((context) => {
      const texts =
        context.summary === null
          ? [...new Set(context.mentionedItems.map((item) => item.text))]
          : [];
      if (context.summary === null && texts.length === 0) return [];
      return [
        Object.freeze({
          summary: context.summary,
          keywordLine: texts.length === 0 ? null : texts.join(" · "),
        }),
      ];
    }),
  );

const groupInteger = (value: number): string =>
  String(value).replace(/\B(?=(\d{3})+(?!\d))/gu, ",");

const formatPrice = (
  fact: Extract<SavedPlaceCardEnrichmentFact, { type: "PRICE_RANGE" }>,
): string => {
  const { minimumKrw, maximumKrw } = fact.value;
  if (minimumKrw !== null && maximumKrw !== null) {
    if (minimumKrw === maximumKrw) return `${groupInteger(minimumKrw)}원`;
    return `${groupInteger(minimumKrw)} ~ ${groupInteger(maximumKrw)}원`;
  }
  if (minimumKrw !== null) return `${groupInteger(minimumKrw)}원 이상`;
  if (maximumKrw !== null) return `${groupInteger(maximumKrw)}원 이하`;
  throw new RangeError("strict PRICE_RANGE must contain at least one bound");
};

const formatFact = (fact: SavedPlaceCardEnrichmentFact): string => {
  switch (fact.type) {
    case "SIGNATURE_FEATURE":
      return fact.value.label;
    case "REPRESENTATIVE_MENU":
      return fact.value.name;
    case "PARKING":
      return fact.value.availability === "AVAILABLE"
        ? "주차 가능"
        : "주차 불가";
    case "PRICE_RANGE":
      return formatPrice(fact);
  }
};

const selectAtomicFact = (
  facts: readonly SavedPlaceCardEnrichmentFact[],
): SavedPlaceCardEnrichmentFact | null => {
  for (const type of [
    "SIGNATURE_FEATURE",
    "REPRESENTATIVE_MENU",
    "PARKING",
    "PRICE_RANGE",
  ] as const) {
    const selected = facts.find((fact) => fact.type === type);
    if (selected !== undefined) return selected;
  }
  return null;
};

const citationMap = (
  response: SavedPlaceCardDetailV2Response,
): ReadonlyMap<string, string> =>
  new Map(
    (response.placeEnrichment?.citations ?? []).map((citation) => [
      citation.id,
      citation.sourceUrl,
    ]),
  );

const citationActions = (
  citationIds: readonly string[],
  citations: ReadonlyMap<string, string>,
  sourceLabel: "웹 출처" | "카카오맵 출처" = "웹 출처",
): readonly SavedPlaceCardDetailExternalAction[] =>
  freezeArray(
    citationIds.map((id, index) => {
      const url = citations.get(id);
      if (url === undefined) {
        throw new RangeError("strict citation reference must resolve");
      }
      return Object.freeze({
        id: "OPEN_CITATION" as const,
        target: "CITATION" as const,
        label: `${sourceLabel} ${index + 1}`,
        url,
      });
    }),
  );

const webInformation = (
  response: SavedPlaceCardDetailV2Response,
  phase: SavedPlaceCardDetailBodyPhase,
  reduceMotion: boolean,
): SavedPlaceCardDetailWebInformationPresentation => {
  const enrichment = response.placeEnrichment;
  if (phase === "PREPARING" || phase === "PREPARING_DELAYED") {
    return Object.freeze({
      heading: SAVED_PLACE_CARD_DETAIL_COPY.webInformationHeading,
      kind: "LOADING",
      badge: "AI 검색 중",
      units: freezeArray([]),
      keywordLine: null,
      title: null,
      body: null,
      activity:
        phase === "PREPARING" && !reduceMotion ? "SHIMMER" : "STATIC_HIGHLIGHT",
    });
  }
  if (phase === "FAILED") {
    return Object.freeze({
      heading: SAVED_PLACE_CARD_DETAIL_COPY.webInformationHeading,
      kind: "FAILED",
      badge: "웹 조사 실패",
      units: freezeArray([]),
      keywordLine: null,
      title: SAVED_PLACE_CARD_DETAIL_COPY.failedInline.title,
      body: SAVED_PLACE_CARD_DETAIL_COPY.failedInline.body,
      activity: null,
    });
  }
  if (phase === "ENRICHMENT_ABSENT" || enrichment === null) {
    return Object.freeze({
      heading: SAVED_PLACE_CARD_DETAIL_COPY.webInformationHeading,
      kind: "ABSENT",
      badge: null,
      units: freezeArray([]),
      keywordLine: null,
      title: null,
      body: null,
      activity: null,
    });
  }

  const citations = citationMap(response);
  const badge =
    phase === "READY" ? SAVED_PLACE_CARD_DETAIL_COPY.readyBadge : null;
  if (enrichment.summaryItems.length > 0) {
    const units = freezeArray(
      enrichment.summaryItems.map((item) =>
        Object.freeze({
          text: item.text,
          citations: citationActions(item.citationIds, citations),
        }),
      ),
    );
    return Object.freeze({
      heading: SAVED_PLACE_CARD_DETAIL_COPY.webInformationHeading,
      kind: "SUMMARY_ITEMS",
      badge,
      units,
      keywordLine: null,
      title: null,
      body: SAVED_PLACE_CARD_DETAIL_COPY.sourceNotice,
      activity: null,
    });
  }

  const selected = selectAtomicFact(enrichment.facts);
  if (selected !== null) {
    const unit: SavedPlaceCardDetailWebInformationUnit = Object.freeze({
      text: formatFact(selected),
      citations: citationActions(selected.citationIds, citations),
    });
    return Object.freeze({
      heading: SAVED_PLACE_CARD_DETAIL_COPY.webInformationHeading,
      kind: "ATOMIC_FALLBACK",
      badge,
      units: freezeArray([unit]),
      keywordLine: null,
      title: null,
      body: SAVED_PLACE_CARD_DETAIL_COPY.sourceNotice,
      activity: null,
    });
  }

  return Object.freeze({
    heading: SAVED_PLACE_CARD_DETAIL_COPY.webInformationHeading,
    kind: "EMPTY",
    badge,
    units: freezeArray([
      Object.freeze({
        text: SAVED_PLACE_CARD_DETAIL_COPY.webInformationEmpty,
        citations: freezeArray([]),
      }),
    ]),
    keywordLine: null,
    title: null,
    body: null,
    activity: null,
  });
};

const missingValue = (
  phase: SavedPlaceCardDetailBodyPhase,
  readyOrAbsent: string,
): string => {
  if (phase === "PREPARING" || phase === "PREPARING_DELAYED") {
    return SAVED_PLACE_CARD_DETAIL_COPY.pendingValue;
  }
  if (phase === "READY" || phase === "ENRICHMENT_ABSENT") {
    return readyOrAbsent;
  }
  return SAVED_PLACE_CARD_DETAIL_COPY.unconfirmed;
};

const missingActivity = (
  phase: SavedPlaceCardDetailBodyPhase,
  reduceMotion: boolean,
): "SHIMMER" | "STATIC_HIGHLIGHT" | null => {
  if (phase === "PREPARING") {
    return reduceMotion ? "STATIC_HIGHLIGHT" : "SHIMMER";
  }
  return phase === "PREPARING_DELAYED" ? "STATIC_HIGHLIGHT" : null;
};

const disclosureControl = (
  target: SavedPlaceCardDetailDisclosureTarget,
  expanded: boolean,
  overlayLines: readonly string[],
  citations: readonly SavedPlaceCardDetailExternalAction[] = Object.freeze([]),
): SavedPlaceCardDetailDisclosureControl =>
  Object.freeze({
    target,
    panelId:
      target === "BUSINESS_HOURS"
        ? SAVED_PLACE_CARD_DETAIL_BUSINESS_HOURS_PANEL_ID
        : SAVED_PLACE_CARD_DETAIL_REPRESENTATIVE_MENU_PANEL_ID,
    accessibilityLabel:
      target === "BUSINESS_HOURS"
        ? expanded
          ? "영업시간 접기"
          : "영업시간 전체 보기"
        : expanded
          ? "메뉴 정보 접기"
          : "메뉴 정보 펼치기",
    expanded,
    overlayLines,
    citations,
    fieldLocalOverlay: true,
    affectsGridLayout: false,
  });

const statusMessage = (
  phase: SavedPlaceCardDetailBodyPhase,
  hasCaptionHours: boolean,
): SavedPlaceCardDetailStatusMessage | null => {
  switch (phase) {
    case "PREPARING":
      return hasCaptionHours
        ? SAVED_PLACE_CARD_DETAIL_COPY.preparing.withCaptionHours
        : SAVED_PLACE_CARD_DETAIL_COPY.preparing.status;
    case "PREPARING_DELAYED":
      return SAVED_PLACE_CARD_DETAIL_COPY.preparingDelayed;
    case "PARTIAL":
      return SAVED_PLACE_CARD_DETAIL_COPY.partial;
    case "FAILED":
      return SAVED_PLACE_CARD_DETAIL_COPY.failed;
    case "ENRICHMENT_ABSENT":
      return SAVED_PLACE_CARD_DETAIL_COPY.absent;
    case "READY":
      return null;
  }
};

const projectMedia = (
  response: SavedPlaceCardDetailV2Response,
  thumbnailLoadFailed: boolean,
): SavedPlaceCardDetailHeroMedia => {
  if (response.presentation.thumbnail === null || thumbnailLoadFailed) {
    return Object.freeze({
      kind: "FALLBACK",
      accessibilityLabel: "대표 이미지 없음",
    });
  }
  return Object.freeze({
    kind: "REMOTE",
    url: response.presentation.thumbnail.url,
    accessibilityLabel: `${response.place.name} 대표 이미지`,
    fallbackAccessibilityLabel: "대표 이미지 없음",
  });
};

const placeholderControls = Object.freeze([
  Object.freeze({
    id: "CALENDAR" as const,
    label: "캘린더 추가" as const,
    accessibilityDescription: "개발 예정입니다." as const,
  }),
  Object.freeze({
    id: "SHARE" as const,
    label: "공유" as const,
    accessibilityDescription: "개발 예정입니다." as const,
  }),
  Object.freeze({
    id: "MORE" as const,
    label: "더보기" as const,
    accessibilityDescription: "개발 예정입니다." as const,
  }),
]);

export function projectSavedPlaceCardDetailPresentation(
  response: ClientSavedPlaceDetailResponse,
  input: SavedPlaceCardDetailPresentationInput = {},
): SavedPlaceCardDetailBodyPresentation {
  if (response.schemaVersion === "saved-place-detail.neutral.v2") return projectNeutralDetail(response, input);
  if (response.schemaVersion === "pinpop-saved-place-card-detail.v3") {
    if (response.origin === "USER_CONFIRMED") return projectPersonalDetail(response.detail, input);
    const inherited = projectSavedPlaceCardDetailPresentation({ ...response.detail,
      ...(response.mapFirstEnrichment !== undefined ? { mapFirstEnrichment: response.mapFirstEnrichment } : {}),
      ...(response.mapFirstDescriptionProjection ? { mapFirstDescriptionProjection: true as const } : {}) },input);
    const selected = response.sourceInformation;
    const keywords = firstRetainedKeywords(selected?.displayTexts ?? []);
    const sourceInformation = selected === null ||
      (selected.summary === null && selected.displayTexts.length === 0)
      ? freezeArray([])
      : freezeArray([Object.freeze({ summary: selected.summary,
          keywordLine: selected.summary === null ? selected.displayTexts.join(" · ") : null })]);
    return Object.freeze({ ...inherited, origin: "KAKAO_VERIFIED",
      hero: Object.freeze({ ...inherited.hero, keywords: response.mapFirstEnrichment != null ? inherited.hero.keywords : keywords }),
      representativeSourceAction: selected === null ? inherited.representativeSourceAction
        : Object.freeze({ ...inherited.representativeSourceAction, url: selected.sourceUrl }),
      sourceInformationHeading: sourceInformation.length === 0 ? null : "게시글에서 찾은 장소 정보",
      sourceInformation,
    });
  }
  const reduceMotion = input.reduceMotion ?? false;
  const category = classifySavedPlaceLibraryCategory({
    ...response.place.category,
    displayLabel: response.presentation.categoryLabel,
  });
  const phase = phaseFromResponse(response);
  const hours = projectSavedPlaceCardDetailBusinessHours(
    response,
    input.currentEpochMs,
  );
  const enrichment = response.placeEnrichment;
  const facts = enrichment?.facts ?? [];
  const price = facts.find(
    (
      fact,
    ): fact is Extract<SavedPlaceCardEnrichmentFact, { type: "PRICE_RANGE" }> =>
      fact.type === "PRICE_RANGE",
  );
  const parking = facts.find(
    (
      fact,
    ): fact is Extract<SavedPlaceCardEnrichmentFact, { type: "PARKING" }> =>
      fact.type === "PARKING",
  );
  const menuItems = freezeArray(
    facts.flatMap((fact) =>
      fact.type === "REPRESENTATIVE_MENU" ? [fact.value.name] : [],
    ),
  );

  const hoursValue =
    hours.compactValue ??
    (phase === "PREPARING" || phase === "PREPARING_DELAYED"
      ? "영업시간 확인 중"
      : phase === "READY" || phase === "ENRICHMENT_ABSENT"
        ? SAVED_PLACE_CARD_DETAIL_COPY.unavailable.businessHours
        : SAVED_PLACE_CARD_DETAIL_COPY.unconfirmed);
  const hoursKnown = hours.compactValue !== null;
  const priceValue =
    price === undefined
      ? missingValue(phase, SAVED_PLACE_CARD_DETAIL_COPY.unavailable.price)
      : formatPrice(price);
  const parkingValue =
    parking === undefined
      ? missingValue(phase, SAVED_PLACE_CARD_DETAIL_COPY.unavailable.parking)
      : formatFact(parking);
  const menuValue =
    menuItems[0] ??
    missingValue(phase, SAVED_PLACE_CARD_DETAIL_COPY.unavailable.menu);

  const activity = missingActivity(phase, reduceMotion);
  const pendingProgress = (known: boolean) =>
    phase === "PREPARING" && !known
      ? createSavedPlaceCardDetailConfirmationProgress("RUNNING", 0)
      : null;
  const cell = (
    value: Omit<SavedPlaceCardDetailGridCell, "confirmationProgress"> &
      Partial<Pick<SavedPlaceCardDetailGridCell, "confirmationProgress">>,
  ): SavedPlaceCardDetailGridCell => Object.freeze({
    ...value,
    confirmationProgress: value.confirmationProgress ?? null,
  });
  const infoGrid: SavedPlaceCardDetailInfoGrid = Object.freeze([
    cell({
      id: "PLACE",
      label: "장소",
      value:
        response.place.address.road ??
        response.place.address.lot ??
        "주소 정보 없음",
      activity: null,
      disclosure: null,
    }),
    cell({
      id: "BUSINESS_HOURS",
      label: "운영 시간",
      value: hoursValue,
      confirmationProgress: pendingProgress(hoursKnown),
      activity: hoursKnown ? null : activity,
      disclosure: hours.disclosable
        ? disclosureControl(
            "BUSINESS_HOURS",
            false,
            hours.fullLines,
            response.placeEnrichment?.businessHours.status === "AVAILABLE"
              ? citationActions(
                  response.placeEnrichment.businessHours.citationIds,
                  citationMap(response),
                  response.placeEnrichment.businessHours.provenance ===
                    "KAKAO_MAP_PLACE_PAGE"
                    ? "카카오맵 출처"
                    : "웹 출처",
                )
              : Object.freeze([]),
          )
        : null,
    }),
    cell({
      id: "PRICE_RANGE",
      label: "가격대",
      value: priceValue,
      confirmationProgress: pendingProgress(price !== undefined),
      activity: price === undefined ? activity : null,
      disclosure: null,
    }),
    cell({
      id: "PARKING",
      label: "주차장",
      value: parkingValue,
      confirmationProgress: pendingProgress(parking !== undefined),
      activity: parking === undefined ? activity : null,
      disclosure: null,
    }),
    cell({
      id: "REPRESENTATIVE_MENU",
      label: "메뉴",
      value: menuValue,
      confirmationProgress: pendingProgress(menuItems.length > 0),
      activity: menuItems.length === 0 ? activity : null,
      disclosure:
        menuItems.length >= 2
          ? disclosureControl("REPRESENTATIVE_MENU", false, menuItems)
          : null,
    }),
    cell({
      id: "VISIT_COUNT",
      label: "방문 횟수",
      value: SAVED_PLACE_CARD_DETAIL_COPY.visitCount,
      activity: null,
      disclosure: null,
    }),
  ]);

  const address =
    response.place.address.road ??
    response.place.address.lot ??
    "주소 정보 없음";
  const originalSource = response.sources.items.find(source => source.platform === "INSTAGRAM");
  const representativeSourceAction = Object.freeze({
    id: "OPEN_REPRESENTATIVE_SOURCE" as const,
    target: "REPRESENTATIVE_SOURCE" as const,
    label: "원본 보기",
    url: originalSource?.openUrl ?? response.representativeSource.openUrl,
    ...(originalSource === undefined ? { originalUnavailable: true as const } : {}),
  });
  const directionsAction = Object.freeze({
    id: "START_SAVED_PLACE_WALKING_ROUTE" as const,
    label: "길찾기",
    cardId: response.card.id,
  });
  const sourceInformation = projectSourceInformation(response);

  return applyMapFirstPresentation(Object.freeze({
    phase,
    hero: Object.freeze({
      title: response.place.name,
      location: address,
      savedLabel: formatSavedPlaceCardDetailSavedLabel(response.card.savedAt),
      keywords: projectHeroKeywords(response, phase),
      media: projectMedia(response, input.thumbnailLoadFailed ?? false),
      description: null,
      durationLabel: null,
      showPlayOverlay: false,
    }),
    statusMessage: statusMessage(phase, hours.kind === "CAPTION"),
    sourceInformationHeading:
      sourceInformation.length === 0 ? null : "게시글에서 찾은 장소 정보",
    sourceInformation,
    webInformation: webInformation(response, phase, reduceMotion),
    showMenuAndPrice: category === "cafe" || category === "food",
    infoGrid,
    businessHours: hours,
    menuItems,
    captionProvenance:
      hours.kind === "CAPTION"
        ? SAVED_PLACE_CARD_DETAIL_COPY.captionProvenance
        : null,
    representativeSourceAction,
    directionsAction,
    placeholderControls,
    expandedDetail: null,
    reduceMotion,
  }), response.mapFirstEnrichment, response.mapFirstDescriptionProjection === true);
}

function applyMapFirstPresentation(body: SavedPlaceCardDetailBodyPresentation,
  enrichment: MapFirstSavedEnrichment | null | undefined, descriptionProjection = false): SavedPlaceCardDetailBodyPresentation {
  if (descriptionProjection) body = Object.freeze({ ...body,
    naturalDescription: enrichment?.description?.text ?? null,
    webInformation: Object.freeze({ ...body.webInformation, kind: "ABSENT" as const,
      units: Object.freeze([]), keywordLine: null, title: null, body: null, activity: null, badge: null }),
  });
  if (enrichment == null) return body;
  const sources = new Map(enrichment.citations.map(c => [c.id, c.sourceUrl]));
  const fields: Partial<Record<SavedPlaceCardDetailGridCell["id"], MapFirstField>> = {
    BUSINESS_HOURS: "BUSINESS_HOURS", PRICE_RANGE: "PRICE", PARKING: "PARKING", REPRESENTATIVE_MENU: "MENU",
  };
  const infoGrid = body.infoGrid.map(cell => {
    const field = fields[cell.id];
    if (field === undefined) return cell;
    const facts = enrichment.facts.filter(f => f.field === field);
    const conflicts = enrichment.conflicts.filter(c => c.field === field);
    const warnings = enrichment.warnings.filter(w => w.field === field);
    const unresolved = conflicts.filter(c => c.selectionReason === "UNRESOLVED").flatMap(c => c.alternatives);
    const notice = conflicts.length > 0 || warnings.some(w => w.code === "CONFLICT" || w.code === "SINGLETON_CONFLICT")
      ? "출처 간 차이가 있어요. 방문 전에 확인해 주세요."
      : warnings.some(w => w.code === "REJECTED_ITEM" || w.code === "STAGE_FAILURE") ? "일부 자료를 확인하지 못했어요." : undefined;
    const lines = facts.map(f => f.value);
    const disclosure = lines.length > 0 && (field === "BUSINESS_HOURS" || field === "MENU" && lines.length > 1)
      ? disclosureControl(field === "MENU" ? "REPRESENTATIVE_MENU" : "BUSINESS_HOURS", false, lines,
        citationActions([...new Set(facts.flatMap(f => f.citationIds))], sources)) : null;
    return Object.freeze({ ...cell, value: lines.length > 0 ? lines.join(" · ") : cell.value,
      activity: lines.length > 0 ? null : cell.activity, confirmationProgress: null, disclosure,
      ...(notice !== undefined ? { notice } : {}),
      ...(unresolved.length > 0 ? { unresolvedAlternatives: unresolved.map(a => a.value) } : {}),
    });
  }) as unknown as SavedPlaceCardDetailInfoGrid;
  const hours = enrichment.facts.filter(f => f.field === "BUSINESS_HOURS").map(f => f.value);
  return Object.freeze({ ...body, phase: enrichment.status,
    hero: Object.freeze({ ...body.hero, keywords: firstRetainedKeywords(enrichment.keywords.map(k => k.text)) }),
    infoGrid: Object.freeze(infoGrid), menuItems: freezeArray(enrichment.facts.filter(f => f.field === "MENU").map(f => f.value)),
    businessHours: hours.length === 0 ? body.businessHours : Object.freeze({ kind: "MAP_FIRST" as const,
      compactValue: hours.join(" · "), fullLines: freezeArray(hours), exceptionNotice: null, disclosable: true, nextSeoulMidnightEpochMs: null }),
    captionProvenance: hours.length === 0 ? body.captionProvenance : null,
    // Map-first objective facts and warnings belong to the grid/disclosures.
    // Preserve the original typed summary order and loading/failure semantics;
    // platform adapters use legacy summaryTopics to select SIGNATURE units.
    webInformation: body.webInformation,
  });
}

function projectPersonalDetail(detail: import("../saved-place-card-query/v3").PersonalSavedPlaceDetail,
  input: SavedPlaceCardDetailPresentationInput): SavedPlaceCardDetailBodyPresentation {
  const empty = (id: SavedPlaceCardDetailGridCell["id"], label: SavedPlaceCardDetailGridCell["label"], value=""): SavedPlaceCardDetailGridCell => ({ id,label,value,activity:null,disclosure:null,confirmationProgress:null });
  const naver = input.placeProfile === 'NAVER_V1' ? {id: 'OPEN_NAVER_MAP' as const, target: 'NAVER_MAP' as const, label: naverMapActionLabel({mode: 'SEARCH'}),
    url: `https://map.naver.com/p/search/${encodeURIComponent(detail.place.name + ' ' + detail.place.address)}`,
    naver: {provider: 'NAVER' as const, mode: 'SEARCH' as const, provenance: 'NAME_ADDRESS' as const, url: `https://map.naver.com/p/search/${encodeURIComponent(detail.place.name + ' ' + detail.place.address)}`}} : null;
  return Object.freeze({ origin:"USER_CONFIRMED",phase:"ENRICHMENT_ABSENT",
    hero:{title:detail.place.name,location:detail.place.address,savedLabel:formatSavedPlaceCardDetailSavedLabel(detail.card.savedAt),keywords:[],
      media:{kind:"FALLBACK",accessibilityLabel:"대표 이미지 없음"},description:null,durationLabel:null,showPlayOverlay:false},
    statusMessage:null,sourceInformationHeading:"장소 메모",sourceInformation: detail.privateNote === null ? [] : [{summary:detail.privateNote,keywordLine:null}],
    webInformation:{heading:"웹 출처에서 찾은 정보",kind:"ABSENT",badge:null,units:[],keywordLine:null,title:null,body:null,activity:null},
    showMenuAndPrice: false,
    infoGrid:[empty("PLACE","장소",detail.place.address),empty("BUSINESS_HOURS","운영 시간"),empty("PRICE_RANGE","가격대"),empty("PARKING","주차장"),empty("REPRESENTATIVE_MENU","메뉴"),empty("VISIT_COUNT","방문 횟수")],
    businessHours:{kind:"NONE",compactValue:null,fullLines:[],exceptionNotice:null,disclosable:false,nextSeoulMidnightEpochMs:null},
    menuItems:[],captionProvenance:null,
    representativeSourceAction:{id:"OPEN_REPRESENTATIVE_SOURCE",target:"REPRESENTATIVE_SOURCE",label:"게시글 보기",url:detail.source.url},
    directionsAction: naver ?? {id:"OPEN_KAKAO_SEARCH",target:"KAKAO_SEARCH",label:"카카오맵 검색",url:`https://map.kakao.com/link/search/${encodeURIComponent(detail.place.name + " " + detail.place.address)}`},
    placeholderControls,expandedDetail:null,reduceMotion:input.reduceMotion ?? false,
  } satisfies SavedPlaceCardDetailBodyPresentation);
}

const updateDisclosure = (
  body: SavedPlaceCardDetailBodyPresentation,
  next: SavedPlaceCardDetailExpandedDetail,
): SavedPlaceCardDetailBodyPresentation => {
  const available = body.infoGrid.some(
    (cell) => cell.disclosure?.target === next,
  );
  const expandedDetail = next === null || available ? next : null;
  const infoGrid = Object.freeze(
    body.infoGrid.map((cell) => {
      const control = cell.disclosure;
      if (control === null) return cell;
      return Object.freeze({
        ...cell,
        disclosure: disclosureControl(
          control.target,
          control.target === expandedDetail,
          control.overlayLines,
          control.citations,
        ),
      });
    }),
  ) as SavedPlaceCardDetailInfoGrid;
  return Object.freeze({ ...body, infoGrid, expandedDetail });
};

export function isSavedPlaceCardDetailCellVisible(
  body: SavedPlaceCardDetailBodyPresentation,
  id: SavedPlaceCardDetailGridCellId,
): boolean {
  return body.showMenuAndPrice || (id !== "REPRESENTATIVE_MENU" && id !== "PRICE_RANGE");
}

export function toggleSavedPlaceCardDetailDisclosure(
  body: SavedPlaceCardDetailBodyPresentation,
  target: SavedPlaceCardDetailDisclosureTarget,
): SavedPlaceCardDetailBodyPresentation {
  if (!isSavedPlaceCardDetailCellVisible(body, target) ||
      !body.infoGrid.some((cell) => cell.disclosure?.target === target)) {
    return body;
  }
  return updateDisclosure(body, body.expandedDetail === target ? null : target);
}

export interface SavedPlaceCardDetailDisclosureReconciliation {
  readonly presentation: SavedPlaceCardDetailBodyPresentation;
  readonly focusTarget: SavedPlaceCardDetailFocusTarget;
}

export function reconcileSavedPlaceCardDetailDisclosure(
  previous: SavedPlaceCardDetailBodyPresentation | null,
  replacement: SavedPlaceCardDetailBodyPresentation,
): SavedPlaceCardDetailDisclosureReconciliation {
  const target = previous?.expandedDetail ?? null;
  if (target === null) {
    return Object.freeze({ presentation: replacement, focusTarget: null });
  }
  if (!isSavedPlaceCardDetailCellVisible(replacement, target)) {
    return Object.freeze({ presentation: replacement, focusTarget: null });
  }
  if (replacement.infoGrid.some((cell) => cell.disclosure?.target === target)) {
    return Object.freeze({
      presentation: updateDisclosure(replacement, target),
      focusTarget: null,
    });
  }
  return Object.freeze({
    presentation: updateDisclosure(replacement, null),
    focusTarget:
      target === "BUSINESS_HOURS"
        ? "BUSINESS_HOURS_CELL"
        : "REPRESENTATIVE_MENU_CELL",
  });
}

export function projectSavedPlaceCardDetailPreparingDelayed(
  body: SavedPlaceCardDetailBodyPresentation,
  elapsedSeconds = body.infoGrid.find((cell) => cell.confirmationProgress !== null)
    ?.confirmationProgress?.elapsedSeconds ?? 0,
): SavedPlaceCardDetailBodyPresentation {
  if (body.phase !== "PREPARING") return body;
  const infoGrid = Object.freeze(
    body.infoGrid.map((cell) =>
      cell.activity === null
        ? cell
        : Object.freeze({ ...cell, activity: "STATIC_HIGHLIGHT" as const }),
    ),
  ) as SavedPlaceCardDetailInfoGrid;
  return projectSavedPlaceCardDetailConfirmationProgress(Object.freeze({
    ...body,
    phase: "PREPARING_DELAYED",
    statusMessage: SAVED_PLACE_CARD_DETAIL_COPY.preparingDelayed,
    webInformation: Object.freeze({
      ...body.webInformation,
      activity: "STATIC_HIGHLIGHT",
    }),
    infoGrid,
  }), elapsedSeconds, "STOPPED");
}

export function refreshSavedPlaceCardDetailSeoulDay(
  body: SavedPlaceCardDetailBodyPresentation,
  currentEpochMs: number,
): SavedPlaceCardDetailBodyPresentation {
  if (body.businessHours.kind !== "KAKAO" && body.businessHours.kind !== "WEB")
    return body;
  const seoul = projectSavedPlaceCardDetailSeoulDay(currentEpochMs);
  const businessHours = Object.freeze({
    ...body.businessHours,
    currentDay: seoul.day,
    compactValue: body.businessHours.compactValuesByDay[seoul.day],
    nextSeoulMidnightEpochMs: seoul.nextSeoulMidnightEpochMs,
  });
  const infoGrid = Object.freeze(
    body.infoGrid.map((cell) =>
      cell.id === "BUSINESS_HOURS"
        ? Object.freeze({ ...cell, value: businessHours.compactValue })
        : cell,
    ),
  ) as SavedPlaceCardDetailInfoGrid;
  return Object.freeze({ ...body, businessHours, infoGrid });
}

/** Basic provider data never enters enrichment polling or synthesizes Kakao fields. */
function projectNeutralDetail(response: NeutralSavedPlaceDetail, input: SavedPlaceCardDetailPresentationInput): SavedPlaceCardDetailBodyPresentation {
  const {card, place, sources} = response.detail, selected = response.sourceInformation;
  const address = place.roadAddress ?? place.lotAddress ?? '';
  const empty = (id: SavedPlaceCardDetailGridCell['id'], label: SavedPlaceCardDetailGridCell['label'], value = ''): SavedPlaceCardDetailGridCell => ({id, label, value, activity: null, disclosure: null, confirmationProgress: null});
  const source = sources.items.find(item => item.url !== null);
  return {origin: 'NAVER', phase: 'ENRICHMENT_ABSENT', hero: {title: place.name, location: address,
    savedLabel: formatSavedPlaceCardDetailSavedLabel(card.savedAt), keywords: selected?.displayTexts.slice(0, 3) ?? [],
    media: {kind: 'FALLBACK', accessibilityLabel: '대표 이미지 없음'}, description: null, durationLabel: null, showPlayOverlay: false},
    statusMessage: null, sourceInformationHeading: '게시글에서 찾은 장소 정보', sourceInformation: selected ? [{summary: selected.summary, keywordLine: selected.displayTexts.join(' · ') || null}] : [],
    webInformation: {heading: '웹 출처에서 찾은 정보', kind: 'ABSENT', badge: null, units: [], keywordLine: null, title: null, body: null, activity: null},
    showMenuAndPrice: place.libraryCategory === 'CAFE' || place.libraryCategory === 'FOOD',
    infoGrid: [empty('PLACE', '장소', address), empty('BUSINESS_HOURS', '운영 시간'), empty('PRICE_RANGE', '가격대'), empty('PARKING', '주차장'), empty('REPRESENTATIVE_MENU', '메뉴'), empty('VISIT_COUNT', '방문 횟수')],
    businessHours: {kind: 'NONE', compactValue: null, fullLines: [], exceptionNotice: null, disclosable: false, nextSeoulMidnightEpochMs: null},
    menuItems: [], captionProvenance: null, representativeSourceAction: source?.url ? {id: 'OPEN_REPRESENTATIVE_SOURCE', target: 'REPRESENTATIVE_SOURCE', label: '게시글 보기', url: source.url} : {id: 'OPEN_REPRESENTATIVE_SOURCE', target: 'REPRESENTATIVE_SOURCE', label: '원본 보기', url: place.mapAction.url, originalUnavailable: true},
    providerMapAction: {id: 'OPEN_NAVER_MAP', target: 'NAVER_MAP', label: naverMapActionLabel(place.mapAction), url: place.mapAction.url, naver: place.mapAction},
    directionsAction: {id: 'START_SAVED_PLACE_WALKING_ROUTE', label: '길찾기', cardId: card.id},
    placeholderControls, expandedDetail: null, reduceMotion: input.reduceMotion ?? false};
}
