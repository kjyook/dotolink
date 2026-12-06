import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

import { parseSavedPlaceCardDetailV2Response } from "../saved-place-card-query";
import {
  projectSavedPlaceCardDetailPresentation,
  reconcileSavedPlaceCardDetailDisclosure,
  refreshSavedPlaceCardDetailSeoulDay,
  toggleSavedPlaceCardDetailDisclosure,
} from "./presentation";
import { createSavedPlaceCardDetailR26Fixtures } from "./fixtures";
import {
  SAVED_PLACE_CARD_DETAIL_TIME_RANGE_ERROR,
  formatSavedPlaceCardDetailSavedLabel,
  projectSavedPlaceCardDetailSeoulDay,
} from "./time";

type JsonObject = Record<string, any>;

const FIXTURES = new URL(
  "../saved-place-card-query/fixtures/",
  import.meta.url,
);
const rawFixture = (name: string): JsonObject =>
  JSON.parse(
    readFileSync(new URL(name, FIXTURES), { encoding: "utf8" }),
  ) as JsonObject;
const clone = <T>(value: T): T => JSON.parse(JSON.stringify(value)) as T;
const parsed = (name: string) =>
  parseSavedPlaceCardDetailV2Response(rawFixture(name));
const mondayEpoch = Date.parse("2026-09-07T03:00:00.000Z");

describe("detail keyword eligibility and typed source content", () => {
  const base = () => parsed("detail-v2-ready.json");
  const project = (keywords: readonly string[], fallback: readonly string[] = []) => {
    const response = base();
    return projectSavedPlaceCardDetailPresentation({
      ...response,
      sourceContexts: response.sourceContexts.map(context => ({ ...context, keywords })),
      placeEnrichment: { ...response.placeEnrichment!, keywords: fallback },
    }, { currentEpochMs: mondayEpoch });
  };

  it.each([
    ["가".repeat(16), true], ["가".repeat(17), false],
    ["😀".repeat(16), true], ["😀".repeat(17), false],
    ["주차 불가", true], ["조건부 주차 가능", true],
    ["하나 둘 셋", true], ["하나 둘 셋 넷", false],
    [" \u3000 ", false], ["조용\n함", false], ["조용\r함", false],
    ["조용\t함", false], ["조용\u0000함", false], ["조용\u200b함", false],
    ["조용\u2028함", false], ["조용\u2029함", false],
    ...Array.from(".?!。！？…\"'“”‘’．＂＇｡").map((mark): [string, false] => [`조용${mark}함`, false]),
  ] as const)("keeps raw candidate %j only when eligible (%s)", (value, eligible) => {
    expect(project([value]).hero.keywords).toEqual(eligible ? [value] : []);
  });

  it("checks eligibility before dedup, preserves originals and takes the first three", () => {
    const candidates = ["가".repeat(17), "Cafe\tMood", "Ｃａｆｅ　Ｍｏｏｄ", "cafe mood", "주차 불가", "조건부 주차 가능", "친절함"];
    expect(project(candidates).hero.keywords).toEqual(["Ｃａｆｅ　Ｍｏｏｄ", "주차 불가", "조건부 주차 가능"]);
    expect(candidates[1]).toBe("Cafe\tMood");
  });

  it("falls back only for zero eligible v2 source keywords and terminal enrichment", () => {
    expect(project(["긴 문장."], ["혼밥", "카페．", "친절함"]).hero.keywords).toEqual(["혼밥", "친절함"]);
    expect(project(["혼밥"], ["친절함"]).hero.keywords).toEqual(["혼밥"]);
    expect(project(["혼밥", "주차 불가"], ["친절함"]).hero.keywords).toEqual(["혼밥", "주차 불가"]);
    for (const status of ["PREPARING", "FAILED"] as const) {
      const response = base();
      const body = projectSavedPlaceCardDetailPresentation({
        ...response,
        sourceContexts: response.sourceContexts.map(context => ({ ...context, keywords: ["긴 문장."] })),
        placeEnrichment: { ...response.placeEnrichment!, status, keywords: ["혼밥"] },
      }, { currentEpochMs: mondayEpoch });
      expect(body.hero.keywords).toEqual([]);
    }
  });

  it("removes pure keyword-only blocks but keeps exact typed mentions and summaries", () => {
    const response = base();
    const context = response.sourceContexts[0]!;
    const body = projectSavedPlaceCardDetailPresentation({ ...response, sourceContexts: [
      { ...context, summary: null, mentionedItems: [], keywords: ["혼밥"] },
      { ...context, summary: null, mentionedItems: [
        { ...context.mentionedItems[0]!, text: "조건부 주차 가능" },
        { ...context.mentionedItems[0]!, text: "조건부 주차 가능" },
        { ...context.mentionedItems[0]!, text: "실제 메뉴 설명." },
      ] },
      { ...context, summary: "원래 설명.", keywords: ["혼밥"] },
    ] }, { currentEpochMs: mondayEpoch });
    expect(body.sourceInformation).toEqual([
      { summary: null, keywordLine: "조건부 주차 가능 · 실제 메뉴 설명." },
      { summary: "원래 설명.", keywordLine: null },
    ]);
    const empty = projectSavedPlaceCardDetailPresentation({ ...response, sourceContexts: [
      { ...context, summary: null, mentionedItems: [], keywords: ["혼밥"] },
    ] }, { currentEpochMs: mondayEpoch });
    expect(empty.sourceInformation).toEqual([]);
    expect(empty.sourceInformationHeading).toBeNull();
  });
});

describe("saved place card detail presentation", () => {
  it("shows Research hours with publication date, source action and no Kakao claim", () => {
    const value = rawFixture("detail-v2-ready.json");
    const hours = value.placeEnrichment.businessHours;
    hours.provenance = "GENERAL_WEB_PAGE";
    const source = value.placeEnrichment.citations.find((entry: JsonObject) =>
      hours.citationIds.includes(entry.id),
    );
    source.sourceKind = "GENERAL_WEB_PAGE";
    source.retrievalMethod = "TAVILY_RESEARCH";
    source.sourceUrl = "https://blog.example.org/visit";
    source.publishedAt = "2025-09-30T15:00:00Z";
    const body = projectSavedPlaceCardDetailPresentation(
      parseSavedPlaceCardDetailV2Response(value),
      {
        currentEpochMs: mondayEpoch,
      },
    );
    expect(body.businessHours.kind).toBe("WEB");
    expect(body.businessHours.fullLines.join("\n")).toContain(
      "게시일 2025-10-01",
    );
    expect(body.businessHours.fullLines.join("\n")).not.toContain("카카오");
    const opened = toggleSavedPlaceCardDetailDisclosure(body, "BUSINESS_HOURS");
    const cell = opened.infoGrid.find(
      (entry) => entry.id === "BUSINESS_HOURS",
    )!;
    expect(cell.disclosure?.citations[0]?.url).toBe(source.sourceUrl);
    expect(cell.disclosure?.citations[0]?.label).toBe("웹 출처 1");
    expect(cell.disclosure?.expanded).toBe(true);
    source.publishedAt = null;
    const unknown = projectSavedPlaceCardDetailPresentation(
      parseSavedPlaceCardDetailV2Response(value),
      {
        currentEpochMs: mondayEpoch,
      },
    );
    expect(unknown.businessHours.fullLines.join("\n")).toContain(
      "게시일 확인 안 됨",
    );
  });

  it("shows an attributed review with its citation without turning the quote into keywords", () => {
    const value = rawFixture("detail-v2-ready.json");
    value.placeEnrichment.facts[0].value = {
      label: "「음식은 맛있었지만 서비스는 아쉬웠어요.」라는 후기",
      predicate: "HAS",
    };
    value.placeEnrichment.summaryItems[0].text =
      "「음식은 맛있었지만 서비스는 아쉬웠어요.」라는 후기가 있어요.";
    value.placeEnrichment.keywords[0] = "방문 후기";
    const response = parseSavedPlaceCardDetailV2Response(value);
    const body = projectSavedPlaceCardDetailPresentation(response, {
      currentEpochMs: mondayEpoch,
    });
    expect(body.webInformation.heading).toBe("웹 출처에서 찾은 정보");
    expect(body.webInformation.badge).toBe("출처 요약");
    expect(body.webInformation.body).toContain("방문 전에 확인");
    expect(body.webInformation.units[0]?.text).toContain(
      "서비스는 아쉬웠어요.",
    );
    expect(body.webInformation.units[0]?.citations[0]?.url).toBe(
      "https://example.com/pinpop",
    );
    expect(body.webInformation.keywordLine).toBeNull();
  });

  it("projects the exact READY hero, source, web-summary, grid, and hours contract", () => {
    const body = projectSavedPlaceCardDetailPresentation(
      parsed("detail-v2-ready.json"),
      { currentEpochMs: mondayEpoch },
    );

    expect(body.phase).toBe("READY");
    expect(body.hero).toMatchObject({
      title: "핀팝 카페",
      location: "서울특별시 마포구 월드컵로 1",
      savedLabel: "저장일 26.01.02",
      keywords: ["한정 굿즈", "커스텀 체험"],
      description: null,
      durationLabel: null,
      showPlayOverlay: false,
    });
    expect(body.sourceInformation).toEqual([
      {
        summary: "한정 굿즈와 커스텀 체험을 소개해요.",
        keywordLine: null,
      },
    ]);
    expect(body.sourceInformationHeading).toBe("게시글에서 찾은 장소 정보");
    expect(body.webInformation).toMatchObject({
      kind: "SUMMARY_ITEMS",
      badge: "출처 요약",
      keywordLine: null,
    });
    expect(
      body.webInformation.units.map((unit) => ({
        text: unit.text,
        labels: unit.citations.map((citation) => citation.label),
      })),
    ).toEqual([
      { text: "한정 굿즈를 판매해요.", labels: ["웹 출처 1"] },
      { text: "시그니처 라떼가 대표 메뉴예요.", labels: ["웹 출처 1"] },
      { text: "주차할 수 있어요.", labels: ["웹 출처 1"] },
      {
        text: "디저트 가격은 12000원~18000원이에요.",
        labels: ["웹 출처 1"],
      },
    ]);
    expect(
      body.infoGrid.map(({ id, label, value }) => [id, label, value]),
    ).toEqual([
      ["PLACE", "장소", "서울특별시 마포구 월드컵로 1"],
      [
        "BUSINESS_HOURS",
        "운영 시간",
        "오늘(월) 10:00 – 20:00 · 휴게 14:00 – 15:00",
      ],
      ["PRICE_RANGE", "가격대", "12,000 ~ 18,000원"],
      ["PARKING", "주차장", "주차 가능"],
      ["REPRESENTATIVE_MENU", "메뉴", "시그니처 라떼"],
      ["VISIT_COUNT", "방문 횟수", "-"],
    ]);
    expect(body.businessHours).toMatchObject({
      kind: "KAKAO",
      currentDay: "MON",
      exceptionNotice: "예외 일정 있음",
      disclosable: true,
    });
    expect(body.businessHours.fullLines).toEqual([
      "월 10:00 – 20:00 · 휴게 14:00 – 15:00",
      "화 휴무",
      "수 24시간",
      "목 영업시간 정보 없음",
      "금 영업시간 정보 없음",
      "토 영업시간 정보 없음",
      "일 영업시간 정보 없음",
      "공휴일 휴무",
      "카카오맵에서 수집한 영업시간",
      "저장된 조사 결과이며 현재 영업시간과 다를 수 있어요.",
    ]);
    expect(
      body.infoGrid.flatMap((cell) => cell.disclosure?.overlayLines ?? []),
    ).not.toContain("웹 출처 1");
    expect(
      body.infoGrid.find((cell) => cell.id === "BUSINESS_HOURS")?.disclosure
        ?.citations,
    ).toEqual([expect.objectContaining({ label: "카카오맵 출처 1" })]);
    expect(body.captionProvenance).toBeNull();
  });

  it("uses all-or-nothing terminal enrichment keywords only when source keywords are empty", () => {
    const value = rawFixture("detail-v2-ready.json");
    (value["sourceContexts"] as JsonObject[]).forEach((context) => {
      context["keywords"] = [];
    });
    const response = parseSavedPlaceCardDetailV2Response(value);
    const body = projectSavedPlaceCardDetailPresentation(response, {
      currentEpochMs: mondayEpoch,
    });
    expect(body.hero.keywords).toEqual([
      "한정 굿즈",
      "시그니처 라떼",
      "주차 가능",
    ]);

    const duplicateSource = clone(value);
    const contexts = duplicateSource["sourceContexts"] as JsonObject[];
    contexts[0]!["keywords"] = ["ＣＡＦＥ", "한정 굿즈"];
    contexts[1]!["status"] = "AVAILABLE";
    contexts[1]!["summary"] = "두 번째 게시글";
    contexts[1]!["keywords"] = [" cafe ", "포토존"];
    contexts[1]!["mentionedItems"] = [];
    const duplicateBody = projectSavedPlaceCardDetailPresentation(
      parseSavedPlaceCardDetailV2Response(duplicateSource),
      { currentEpochMs: mondayEpoch },
    );
    expect(duplicateBody.hero.keywords).toEqual([
      "ＣＡＦＥ",
      "한정 굿즈",
      "포토존",
    ]);
  });

  it("keeps Caption, failure, typed absence, and PARTIAL atomic fallback distinct", () => {
    const failed = projectSavedPlaceCardDetailPresentation(
      parsed("detail-v2-failed.json"),
    );
    expect(failed.phase).toBe("FAILED");
    expect(failed.businessHours).toMatchObject({
      kind: "CAPTION",
      compactValue: "매일 10:00 - 20:00",
      disclosable: false,
    });
    expect(failed.captionProvenance).toEqual({
      heading: "게시글에서 언급한 영업시간",
      warning:
        "게시글에 언급된 영업시간이에요. 최신 정보가 아닐 수 있으니 방문 전에 매장에 직접 확인해 주세요.",
    });
    expect(failed.webInformation).toMatchObject({
      kind: "FAILED",
      badge: "웹 조사 실패",
      units: [],
    });
    expect(failed.infoGrid[2].value).toBe("확인하지 못함");

    const absent = projectSavedPlaceCardDetailPresentation(
      parsed("detail-v2-null.json"),
    );
    expect(absent.phase).toBe("ENRICHMENT_ABSENT");
    expect(absent.webInformation.kind).toBe("ABSENT");
    expect(absent.infoGrid.slice(1, 5).map((cell) => cell.value)).toEqual([
      "영업시간 정보 없음",
      "가격 정보 없음",
      "주차 정보 없음",
      "메뉴 정보 없음",
    ]);

    const partialValue = rawFixture("detail-v2-ready.json");
    const enrichment = partialValue["placeEnrichment"] as JsonObject;
    enrichment["status"] = "PARTIAL";
    enrichment["summaryItems"] = [];
    enrichment["keywords"] = [];
    const partial = projectSavedPlaceCardDetailPresentation(
      parseSavedPlaceCardDetailV2Response(partialValue),
      { currentEpochMs: mondayEpoch },
    );
    expect(partial.webInformation).toMatchObject({
      kind: "ATOMIC_FALLBACK",
      badge: null,
      keywordLine: null,
    });
    expect(partial.webInformation.units[0]).toMatchObject({
      text: "한정 굿즈",
      citations: [{ label: "웹 출처 1" }],
    });
  });

  it("projects exact state copy and activity only for unresolved PREPARING fields", () => {
    const preparing = (withCaptionHours: boolean, reduceMotion = false) => {
      const value = rawFixture("detail-v2-ready.json");
      value["placeEnrichment"] = {
        status: "PREPARING",
        researchedAt: null,
        facts: [],
        citations: [],
        summaryItems: [],
        keywords: [],
        businessHours: { status: "NOT_READY" },
      };
      if (!withCaptionHours) {
        (value["sourceContexts"] as JsonObject[]).forEach((context) => {
          context["businessHours"] = [];
        });
      }
      return projectSavedPlaceCardDetailPresentation(
        parseSavedPlaceCardDetailV2Response(value),
        { reduceMotion },
      );
    };

    const withCaption = preparing(true);
    expect(withCaption.statusMessage).toEqual({
      title: "AI가 장소 정보를 확인하고 있어요",
      body: "카카오맵 영업시간과 웹 정보를 찾는 중이에요.",
    });
    expect(withCaption.webInformation.activity).toBe("SHIMMER");
    expect(withCaption.infoGrid.map(({ activity }) => activity)).toEqual([
      null,
      null,
      "SHIMMER",
      "SHIMMER",
      "SHIMMER",
      null,
    ]);

    const withoutCaptionReduced = preparing(false, true);
    expect(withoutCaptionReduced.statusMessage).toEqual({
      title: "AI가 장소 정보를 확인하고 있어요",
      body: "영업시간과 웹 근거를 확인하는 중이에요.",
    });
    expect(withoutCaptionReduced.webInformation.activity).toBe(
      "STATIC_HIGHLIGHT",
    );
    expect(
      withoutCaptionReduced.infoGrid.map(({ value, activity }) => [
        value,
        activity,
      ]),
    ).toEqual([
      ["서울특별시 마포구 월드컵로 1", null],
      ["영업시간 확인 중", "STATIC_HIGHLIGHT"],
      ["확인 중…", "STATIC_HIGHLIGHT"],
      ["확인 중…", "STATIC_HIGHLIGHT"],
      ["확인 중…", "STATIC_HIGHLIGHT"],
      ["-", null],
    ]);

    const partialValue = rawFixture("detail-v2-ready.json");
    partialValue["placeEnrichment"]["status"] = "PARTIAL";
    const states = [
      {
        body: projectSavedPlaceCardDetailPresentation(
          parseSavedPlaceCardDetailV2Response(partialValue),
          { currentEpochMs: mondayEpoch },
        ),
        message: {
          title: "일부 웹 정보만 확인했어요",
          body: "확인된 정보와 저장된 게시글 정보만 표시하고 있어요.",
        },
      },
      {
        body: projectSavedPlaceCardDetailPresentation(
          parsed("detail-v2-failed.json"),
        ),
        message: {
          title: "웹 정보를 가져오지 못했어요",
          body: "저장된 카드와 게시글 정보는 그대로 볼 수 있어요.",
        },
      },
      {
        body: projectSavedPlaceCardDetailPresentation(
          parsed("detail-v2-null.json"),
        ),
        message: {
          title: "저장된 카드 정보를 보여드려요",
          body: "웹에서 확인한 정보는 아직 없어요.",
        },
      },
    ];
    for (const { body, message } of states) {
      expect(body.statusMessage).toEqual(message);
      expect(body.webInformation.activity).toBeNull();
      expect(body.infoGrid.every(({ activity }) => activity === null)).toBe(
        true,
      );
    }
    const ready = projectSavedPlaceCardDetailPresentation(
      parsed("detail-v2-ready.json"),
      { currentEpochMs: mondayEpoch },
    );
    expect(ready.statusMessage).toBeNull();
    expect(ready.webInformation.activity).toBeNull();
    expect(ready.infoGrid.every(({ activity }) => activity === null)).toBe(
      true,
    );
  });

  it("keeps validation-only leaves inert and preserves raw selected strings", () => {
    const baseline = rawFixture("detail-v2-ready.json");
    const varied = clone(baseline);
    varied["presentation"]["categoryLabel"] = "새 분류";
    varied["place"]["category"]["groupName"] = "새 분류";
    varied["presentation"]["region"] = {
      status: "AVAILABLE",
      code: "BUSAN",
      label: "부산",
      reason: null,
    };
    varied["place"]["phone"] = "02-999-9999";
    varied["place"]["location"] = {
      longitude: "127.000000000000000",
      latitude: "38.000000000000000",
    };
    varied["place"]["provenance"]["observedAt"] = "2026-02-01T03:04:05.123456Z";
    varied["sources"]["truncated"] = true;
    const previousSourceId = varied["sources"]["items"][1]["id"];
    const nextSourceId = "30000000-0000-4000-8000-000000000150";
    varied["sources"]["items"][1]["id"] = nextSourceId;
    varied["sources"]["items"][1]["openUrl"] =
      "https://www.instagram.com/p/source-three/";
    varied["sourceContexts"][1]["sourceId"] = nextSourceId;
    varied["sourceContexts"][1]["sourceContextId"] = "pc-2";
    varied["sourceContexts"][1]["status"] = "AMBIGUOUS_ATTRIBUTION";
    (varied["sharedPlaceClaims"] as JsonObject[])
      .filter((claim) => claim["sourceId"] === previousSourceId)
      .forEach((claim) => {
        claim["sourceId"] = nextSourceId;
        claim["text"] = `${claim["text"]} 변경`;
      });
    varied["sourceContexts"][0]["sourceContextId"] = "pc-2";
    varied["sourceContexts"][0]["mentionedItems"][0]["text"] = "다른 상품";
    varied["placeEnrichment"]["facts"][0]["value"]["predicate"] = "OFFERS";
    varied["placeEnrichment"]["facts"][3]["value"]["basis"] = "PERSON";
    varied["placeEnrichment"]["facts"][3]["value"]["subject"] = "변경";
    varied["placeEnrichment"]["citations"][0]["sourceTitle"] = "새 제목";
    const previousFactId = varied["placeEnrichment"]["facts"][0]["id"];
    const nextFactId = "40000000-0000-4000-8000-000000000199";
    varied["placeEnrichment"]["facts"][0]["id"] = nextFactId;
    (varied["placeEnrichment"]["summaryItems"] as JsonObject[]).forEach(
      (summaryItem) => {
        summaryItem["factIds"] = (summaryItem["factIds"] as string[]).map(
          (factId) => (factId === previousFactId ? nextFactId : factId),
        );
      },
    );
    varied["placeEnrichment"]["researchedAt"] = "2026-09-02T00:00:00Z";
    (varied["placeEnrichment"]["citations"] as JsonObject[]).forEach(
      (citation) => {
        citation["observedAt"] = "2026-09-02T00:00:00Z";
      },
    );
    varied["placeEnrichment"]["businessHours"]["observedAt"] =
      "2026-09-02T00:00:00Z";
    const kakaoCitation = varied["placeEnrichment"]["citations"].at(-1);
    kakaoCitation["id"] = "50000000-0000-4000-8000-000000000199";
    varied["placeEnrichment"]["businessHours"]["citationIds"] = [
      kakaoCitation["id"],
    ];
    const baselineBody = projectSavedPlaceCardDetailPresentation(
      parseSavedPlaceCardDetailV2Response(baseline),
      { currentEpochMs: mondayEpoch },
    );
    const variedBody = projectSavedPlaceCardDetailPresentation(
      parseSavedPlaceCardDetailV2Response(varied),
      { currentEpochMs: mondayEpoch },
    );
    expect(variedBody).toEqual(baselineBody);

    const factCitationBaseline = rawFixture("detail-v2-ready.json");
    const factCitationVaried = clone(factCitationBaseline);
    for (const value of [factCitationBaseline, factCitationVaried]) {
      value["placeEnrichment"]["status"] = "PARTIAL";
      value["placeEnrichment"]["summaryItems"] = [];
      value["placeEnrichment"]["keywords"] = [];
    }
    const variedFacts = factCitationVaried["placeEnrichment"][
      "facts"
    ] as JsonObject[];
    const variedMenu = variedFacts.find(
      (fact) => fact["type"] === "REPRESENTATIVE_MENU",
    )!;
    const variedPrice = variedFacts.find(
      (fact) => fact["type"] === "PRICE_RANGE",
    )!;
    [variedMenu["citationIds"], variedPrice["citationIds"]] = [
      variedPrice["citationIds"],
      variedMenu["citationIds"],
    ];
    expect(
      projectSavedPlaceCardDetailPresentation(
        parseSavedPlaceCardDetailV2Response(factCitationVaried),
        { currentEpochMs: mondayEpoch },
      ),
    ).toEqual(
      projectSavedPlaceCardDetailPresentation(
        parseSavedPlaceCardDetailV2Response(factCitationBaseline),
        { currentEpochMs: mondayEpoch },
      ),
    );

    const raw = rawFixture("detail-v2-ready.json");
    raw["place"]["name"] = "핀팝\n\t카페";
    raw["presentation"]["displayTitle"] = "핀팝\n\t카페";
    raw["place"]["address"]["road"] = "서울\r\n  도로";
    const rawBody = projectSavedPlaceCardDetailPresentation(
      parseSavedPlaceCardDetailV2Response(raw),
      { currentEpochMs: mondayEpoch },
    );
    expect(rawBody.hero.title).toBe("핀팝\n\t카페");
    expect(rawBody.hero.location).toBe("서울\r\n  도로");
    expect(rawBody.infoGrid[0].value).toBe("서울\r\n  도로");
  });

  it("closes address, price, thumbnail, and absent-source-heading boundaries", () => {
    for (const [road, lot, expected] of [
      ["", "지번 주소", ""],
      [null, "지번 주소", "지번 주소"],
      [null, null, "주소 정보 없음"],
    ] as const) {
      const value = rawFixture("detail-v2-ready.json");
      value["place"]["address"] = { lot, road };
      const body = projectSavedPlaceCardDetailPresentation(
        parseSavedPlaceCardDetailV2Response(value),
        { currentEpochMs: mondayEpoch },
      );
      expect(body.hero.location).toBe(expected);
      expect(body.infoGrid[0].value).toBe(expected);
    }

    for (const [minimumKrw, maximumKrw, expected] of [
      [12_000, 12_000, "12,000원"],
      [12_000, 18_000, "12,000 ~ 18,000원"],
      [12_000, null, "12,000원 이상"],
      [null, 18_000, "18,000원 이하"],
    ] as const) {
      const value = rawFixture("detail-v2-ready.json");
      const price = (value["placeEnrichment"]["facts"] as JsonObject[]).find(
        (fact) => fact["type"] === "PRICE_RANGE",
      )!;
      price["value"]["minimumKrw"] = minimumKrw;
      price["value"]["maximumKrw"] = maximumKrw;
      const body = projectSavedPlaceCardDetailPresentation(
        parseSavedPlaceCardDetailV2Response(value),
        { currentEpochMs: mondayEpoch },
      );
      expect(body.infoGrid[2].value).toBe(expected);
    }

    expect(
      projectSavedPlaceCardDetailPresentation(parsed("detail-v2-ready.json"), {
        currentEpochMs: mondayEpoch,
      }).hero.media,
    ).toEqual({
      kind: "REMOTE",
      url: "https://scontent.cdninstagram.com/preview.jpg",
      accessibilityLabel: "핀팝 카페 대표 이미지",
      fallbackAccessibilityLabel: "대표 이미지 없음",
    });

    const noThumbnail = rawFixture("detail-v2-ready.json");
    noThumbnail["representativeSource"]["preview"] = null;
    noThumbnail["sources"]["items"][0]["preview"] = null;
    noThumbnail["presentation"]["thumbnail"] = null;
    expect(
      projectSavedPlaceCardDetailPresentation(
        parseSavedPlaceCardDetailV2Response(noThumbnail),
        { currentEpochMs: mondayEpoch },
      ).hero.media,
    ).toEqual({ kind: "FALLBACK", accessibilityLabel: "대표 이미지 없음" });
    expect(
      projectSavedPlaceCardDetailPresentation(parsed("detail-v2-ready.json"), {
        currentEpochMs: mondayEpoch,
        thumbnailLoadFailed: true,
      }).hero.media,
    ).toEqual({ kind: "FALLBACK", accessibilityLabel: "대표 이미지 없음" });

    const noSummary = rawFixture("detail-v2-ready.json");
    (noSummary["sourceContexts"] as JsonObject[]).forEach((context) => {
      context["summary"] = null;
    });
    const noSourceSection = projectSavedPlaceCardDetailPresentation(
      parseSavedPlaceCardDetailV2Response(noSummary),
      { currentEpochMs: mondayEpoch },
    );
    expect(noSourceSection.sourceInformation).toEqual([
      { summary: null, keywordLine: "한정 굿즈" },
    ]);
    expect(noSourceSection.sourceInformationHeading).toBe(
      "게시글에서 찾은 장소 정보",
    );

    for (const [availability, expected] of [
      ["AVAILABLE", "주차 가능"],
      ["UNAVAILABLE", "주차 불가"],
    ] as const) {
      const value = rawFixture("detail-v2-ready.json");
      const parking = (value["placeEnrichment"]["facts"] as JsonObject[]).find(
        (fact) => fact["type"] === "PARKING",
      )!;
      parking["value"]["availability"] = availability;
      const body = projectSavedPlaceCardDetailPresentation(
        parseSavedPlaceCardDetailV2Response(value),
        { currentEpochMs: mondayEpoch },
      );
      expect(body.infoGrid[3].value).toBe(expected);
    }
  });

  it("projects every parser-valid representative-menu count from zero through eight", () => {
    const { maximumKakao } = createSavedPlaceCardDetailR26Fixtures();
    for (let count = 0; count <= 8; count += 1) {
      const value = JSON.parse(maximumKakao.bodyJson) as JsonObject;
      const enrichment = value["placeEnrichment"] as JsonObject;
      enrichment["status"] = "PARTIAL";
      const menuFacts = (enrichment["facts"] as JsonObject[])
        .filter((fact) => fact["type"] === "REPRESENTATIVE_MENU")
        .slice(0, count);
      enrichment["facts"] = menuFacts;
      enrichment["summaryItems"] = [];
      enrichment["keywords"] = [];
      const retainedCitationIds = new Set([
        ...menuFacts.flatMap((fact) => fact["citationIds"] as string[]),
        ...(enrichment["businessHours"]["citationIds"] as string[]),
      ]);
      enrichment["citations"] = (
        enrichment["citations"] as JsonObject[]
      ).filter((citation) => retainedCitationIds.has(citation["id"] as string));

      const body = projectSavedPlaceCardDetailPresentation(
        parseSavedPlaceCardDetailV2Response(value),
        { currentEpochMs: mondayEpoch },
      );
      expect(body.menuItems).toHaveLength(count);
      expect(body.infoGrid[4].disclosure === null).toBe(count < 2);
      if (count === 0) {
        expect(body.infoGrid[4].value).toBe("확인하지 못함");
      } else {
        expect(body.infoGrid[4].value).toBe(body.menuItems[0]);
        expect(
          body.infoGrid[4].disclosure?.overlayLines ?? body.menuItems,
        ).toEqual(body.menuItems);
      }
    }
  });

  it("uses the first fact from the exact atomic fallback priority and closes typed empty", () => {
    const { maximumKakao } = createSavedPlaceCardDetailR26Fixtures();
    const raw = JSON.parse(maximumKakao.bodyJson) as JsonObject;
    const allFacts = raw["placeEnrichment"]["facts"] as JsonObject[];
    const byType = (type: string) =>
      allFacts.filter((fact) => fact["type"] === type);
    const cases = [
      {
        facts: [
          ...byType("SIGNATURE_FEATURE").slice(0, 2),
          ...byType("REPRESENTATIVE_MENU").slice(0, 1),
          ...byType("PARKING"),
          ...byType("PRICE_RANGE").slice(0, 1),
        ],
        expectedKind: "ATOMIC_FALLBACK",
        expectedText: byType("SIGNATURE_FEATURE")[0]!["value"]["label"],
        expectedCitationCount: 3,
      },
      {
        facts: [
          ...byType("REPRESENTATIVE_MENU").slice(0, 2),
          ...byType("PARKING"),
          ...byType("PRICE_RANGE").slice(0, 1),
        ],
        expectedKind: "ATOMIC_FALLBACK",
        expectedText: byType("REPRESENTATIVE_MENU")[0]!["value"]["name"],
        expectedCitationCount: 1,
      },
      {
        facts: [...byType("PARKING"), ...byType("PRICE_RANGE").slice(0, 1)],
        expectedKind: "ATOMIC_FALLBACK",
        expectedText: "주차 가능",
        expectedCitationCount: 1,
      },
      {
        facts: byType("PRICE_RANGE").slice(0, 2),
        expectedKind: "ATOMIC_FALLBACK",
        expectedText: "1,000 ~ 2,000원",
        expectedCitationCount: 1,
      },
      {
        facts: [],
        expectedKind: "EMPTY",
        expectedText: "웹 출처에서 표시할 정보를 찾지 못했어요.",
        expectedCitationCount: 0,
      },
    ] as const;

    for (const testCase of cases) {
      const value = JSON.parse(maximumKakao.bodyJson) as JsonObject;
      const enrichment = value["placeEnrichment"] as JsonObject;
      enrichment["status"] = "PARTIAL";
      enrichment["facts"] = testCase.facts;
      enrichment["summaryItems"] = [];
      enrichment["keywords"] = [];
      const retainedCitationIds = new Set([
        ...testCase.facts.flatMap((fact) => fact["citationIds"] as string[]),
        ...(enrichment["businessHours"]["citationIds"] as string[]),
      ]);
      enrichment["citations"] = (
        enrichment["citations"] as JsonObject[]
      ).filter((citation) => retainedCitationIds.has(citation["id"] as string));

      const body = projectSavedPlaceCardDetailPresentation(
        parseSavedPlaceCardDetailV2Response(value),
        { currentEpochMs: mondayEpoch },
      );
      expect(body.webInformation.kind).toBe(testCase.expectedKind);
      expect(body.webInformation.units[0]?.text).toBe(testCase.expectedText);
      expect(body.webInformation.units[0]?.citations).toHaveLength(
        testCase.expectedCitationCount,
      );
    }
  });

  it("keeps one effect-free disclosure open and reconciles replacements", () => {
    const response = parsed("detail-v2-ready.json");
    const forgedProjectionInput = {
      currentEpochMs: mondayEpoch,
      expandedDetail: "BUSINESS_HOURS" as const,
    };
    const forged = projectSavedPlaceCardDetailPresentation(
      response,
      forgedProjectionInput,
    );
    expect(forged.expandedDetail).toBeNull();
    expect(forged.infoGrid[1].disclosure?.expanded).toBe(false);

    const collapsed = projectSavedPlaceCardDetailPresentation(response, {
      currentEpochMs: mondayEpoch,
    });
    const expanded = toggleSavedPlaceCardDetailDisclosure(
      collapsed,
      "BUSINESS_HOURS",
    );
    expect(expanded.expandedDetail).toBe("BUSINESS_HOURS");
    expect(expanded.infoGrid[1].disclosure).toMatchObject({
      expanded: true,
      panelId: "saved-place-detail-business-hours-panel",
      accessibilityLabel: "영업시간 접기",
      fieldLocalOverlay: true,
      affectsGridLayout: false,
    });
    expect(
      toggleSavedPlaceCardDetailDisclosure(expanded, "BUSINESS_HOURS")
        .expandedDetail,
    ).toBeNull();
    expect(
      toggleSavedPlaceCardDetailDisclosure(collapsed, "REPRESENTATIVE_MENU"),
    ).toBe(collapsed);

    const maximum = projectSavedPlaceCardDetailPresentation(
      createSavedPlaceCardDetailR26Fixtures().maximumKakao.response,
      { currentEpochMs: mondayEpoch },
    );
    const hoursOpen = toggleSavedPlaceCardDetailDisclosure(
      maximum,
      "BUSINESS_HOURS",
    );
    const menuOpen = toggleSavedPlaceCardDetailDisclosure(
      hoursOpen,
      "REPRESENTATIVE_MENU",
    );
    expect(menuOpen.expandedDetail).toBe("REPRESENTATIVE_MENU");
    expect(menuOpen.infoGrid[1].disclosure?.expanded).toBe(false);
    expect(menuOpen.infoGrid[4].disclosure?.expanded).toBe(true);

    const kept = reconcileSavedPlaceCardDetailDisclosure(
      expanded,
      projectSavedPlaceCardDetailPresentation(response, {
        currentEpochMs: mondayEpoch,
      }),
    );
    expect(kept.presentation.expandedDetail).toBe("BUSINESS_HOURS");
    expect(kept.focusTarget).toBeNull();

    const closed = reconcileSavedPlaceCardDetailDisclosure(
      expanded,
      projectSavedPlaceCardDetailPresentation(parsed("detail-v2-null.json")),
    );
    expect(closed.presentation.expandedDetail).toBeNull();
    expect(closed.focusTarget).toBe("BUSINESS_HOURS_CELL");
  });

  it("uses pure safe Seoul arithmetic and refreshes only Kakao compact presentation", () => {
    expect(
      formatSavedPlaceCardDetailSavedLabel("2025-12-31T15:00:00.000000Z"),
    ).toBe("저장일 26.01.01");
    expect(() =>
      formatSavedPlaceCardDetailSavedLabel("2025-12-31T15:00:00.000Z"),
    ).toThrowError(new RangeError("savedAt must be a valid instant"));
    expect(() =>
      formatSavedPlaceCardDetailSavedLabel("2025-02-30T15:00:00.000000Z"),
    ).toThrowError(new RangeError("savedAt must be a valid instant"));
    const before = projectSavedPlaceCardDetailSeoulDay(
      Date.parse("2026-09-06T14:59:59.999Z"),
    );
    const at = projectSavedPlaceCardDetailSeoulDay(
      Date.parse("2026-09-06T15:00:00.000Z"),
    );
    const after = projectSavedPlaceCardDetailSeoulDay(
      Date.parse("2026-09-06T15:00:00.001Z"),
    );
    expect(before.day).toBe("SUN");
    expect(before.nextSeoulMidnightEpochMs).toBe(
      Date.parse("2026-09-06T15:00:00.000Z"),
    );
    expect(at.day).toBe("MON");
    expect(after).toEqual({
      day: "MON",
      nextSeoulMidnightEpochMs: Date.parse("2026-09-07T15:00:00.000Z"),
    });
    expect(() =>
      projectSavedPlaceCardDetailSeoulDay(Number.MAX_SAFE_INTEGER),
    ).toThrowError(new RangeError(SAVED_PLACE_CARD_DETAIL_TIME_RANGE_ERROR));
    expect(() => projectSavedPlaceCardDetailSeoulDay(-1)).toThrowError(
      new RangeError(SAVED_PLACE_CARD_DETAIL_TIME_RANGE_ERROR),
    );
    for (const invalid of [
      Number.NaN,
      Number.POSITIVE_INFINITY,
      0.5,
      Number.MAX_SAFE_INTEGER - 32_400_000,
    ]) {
      expect(() => projectSavedPlaceCardDetailSeoulDay(invalid)).toThrowError(
        new RangeError(SAVED_PLACE_CARD_DETAIL_TIME_RANGE_ERROR),
      );
    }

    const week = Array.from(
      { length: 7 },
      (_, index) =>
        projectSavedPlaceCardDetailSeoulDay(mondayEpoch + index * 86_400_000)
          .day,
    );
    expect(week).toEqual(["MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN"]);

    const sunday = projectSavedPlaceCardDetailPresentation(
      parsed("detail-v2-ready.json"),
      { currentEpochMs: Date.parse("2026-09-06T14:59:59.999Z") },
    );
    const monday = projectSavedPlaceCardDetailPresentation(
      parsed("detail-v2-ready.json"),
      { currentEpochMs: Date.parse("2026-09-06T15:00:00.001Z") },
    );
    expect(sunday.infoGrid[1].value).toBe("오늘(일) 영업시간 정보 없음");
    expect(monday.infoGrid[1].value).toBe(
      "오늘(월) 10:00 – 20:00 · 휴게 14:00 – 15:00",
    );
    expect(monday.businessHours.nextSeoulMidnightEpochMs).toBe(
      Date.parse("2026-09-07T15:00:00.000Z"),
    );
    const delayedTuesday = refreshSavedPlaceCardDetailSeoulDay(
      monday,
      Date.parse("2026-09-07T15:00:00.250Z"),
    );
    expect(delayedTuesday.businessHours).toMatchObject({
      currentDay: "TUE",
      compactValue: "오늘(화) 휴무",
      nextSeoulMidnightEpochMs: Date.parse("2026-09-08T15:00:00.000Z"),
    });
    const caption = projectSavedPlaceCardDetailPresentation(
      parsed("detail-v2-failed.json"),
    );
    const absent = projectSavedPlaceCardDetailPresentation(
      parsed("detail-v2-null.json"),
    );
    expect(refreshSavedPlaceCardDetailSeoulDay(caption, mondayEpoch)).toBe(
      caption,
    );
    expect(refreshSavedPlaceCardDetailSeoulDay(absent, mondayEpoch)).toBe(
      absent,
    );
    expect(caption.businessHours.nextSeoulMidnightEpochMs).toBeNull();
    expect(absent.businessHours.nextSeoulMidnightEpochMs).toBeNull();
  });

  it("projects the shared maximum Kakao and four-line Caption inputs without truncation", () => {
    const { maximumKakao, maximumCaption } =
      createSavedPlaceCardDetailR26Fixtures();
    const collapsedKakao = projectSavedPlaceCardDetailPresentation(
      maximumKakao.response,
      { currentEpochMs: mondayEpoch },
    );
    const kakao = toggleSavedPlaceCardDetailDisclosure(
      collapsedKakao,
      "REPRESENTATIVE_MENU",
    );
    expect(kakao.hero.title).toBe("핀팝\r\n\t  최대 카페");
    expect(kakao.hero.location).toBe(maximumKakao.response.place.address.lot);
    expect(kakao.hero.keywords).toEqual([]);
    expect(kakao.sourceInformation).toHaveLength(20);
    expect(kakao.sourceInformation.map(({ summary }) => summary)).toEqual(
      maximumKakao.response.sourceContexts.map(({ summary }) => summary),
    );
    expect(kakao.sourceInformation[0]?.keywordLine).toBeNull();
    expect(kakao.webInformation.units).toHaveLength(15);
    expect(kakao.webInformation.units.map(({ text }) => text)).toEqual(
      maximumKakao.response.placeEnrichment!.summaryItems.map(
        ({ text }) => text,
      ),
    );
    expect(kakao.webInformation.keywordLine).toBeNull();
    expect(
      kakao.webInformation.units[0]?.citations.map(({ label }) => label),
    ).toEqual(Array.from({ length: 9 }, (_, index) => `웹 출처 ${index + 1}`));
    expect(kakao.menuItems).toHaveLength(8);
    expect(kakao.menuItems).toEqual(
      maximumKakao.response.placeEnrichment!.facts.flatMap((fact) =>
        fact.type === "REPRESENTATIVE_MENU" ? [fact.value.name] : [],
      ),
    );
    expect(kakao.infoGrid[4].disclosure).toMatchObject({
      expanded: true,
      overlayLines: kakao.menuItems,
    });
    expect(kakao.businessHours.fullLines).toEqual([
      "월 00:00 – 04:00, 08:00 – 12:00, 20:00 – 02:00 (+1일) · 휴게 01:00 – 02:00, 09:00 – 10:00, 23:00 – 01:00 (+1일)",
      "화 휴무",
      "수 24시간",
      "목 영업시간 정보 없음",
      "금 23:00 – 24:00",
      "토 24시간",
      "일 휴무",
      "공휴일 휴무",
      "공휴일 2026-01-01 24시간",
      "설날 휴무",
      "설날 2026-02-16~2026-02-18 10:00 – 18:00",
      "추석 휴무",
      "추석 9월 1일~9월 3일 24시간",
      "매월 첫째 월요일 휴무",
      "매월 마지막 수요일 9999-12-31~9999-12-31 휴무",
      "카카오맵에서 수집한 영업시간",
      "저장된 조사 결과이며 현재 영업시간과 다를 수 있어요.",
    ]);
    expect(
      kakao.infoGrid.flatMap((cell) => cell.disclosure?.overlayLines ?? []),
    ).not.toContain("웹 출처 1");

    const collapsedCaption = projectSavedPlaceCardDetailPresentation(
      maximumCaption.response,
    );
    const caption = toggleSavedPlaceCardDetailDisclosure(
      collapsedCaption,
      "BUSINESS_HOURS",
    );
    const captionLines =
      maximumCaption.response.sourceContexts[0]!.businessHours.map(
        ({ text }) => text,
      );
    expect(caption.hero.location).toBe("도로\r\n둘째\n셋째\r넷째\t  끝");
    expect(caption.businessHours).toMatchObject({
      kind: "CAPTION",
      compactValue: captionLines[0],
      fullLines: captionLines,
      disclosable: true,
    });
    expect(caption.infoGrid[1].disclosure).toMatchObject({
      expanded: true,
      overlayLines: captionLines,
    });
  });
});
