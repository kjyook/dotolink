import { savedPlaceCardProblemTitle } from "./types";
import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

import * as shared from "../index";
import * as savedPlaceSubpath from "@pinpop/shared/saved-place-card";
import {
  SavedPlaceCardContractViolation,
  decodeSavedPlaceCardJson,
  parseSavedPlaceCardBatchRequest,
  parseSavedPlaceCardBatchResponse,
  parseSavedPlaceCardProblem,
} from "./parse";
import {
  SAVED_PLACE_CARD_MAX_REVISION,
  SAVED_PLACE_CARD_OUTCOMES,
  SAVED_PLACE_CARD_PROBLEM_CODES,
  SAVED_PLACE_CARD_PROBLEM_RETRYABLE,
  SAVED_PLACE_CARD_PROBLEM_STATUS,
  SAVED_PLACE_CARD_PROBLEM_TITLE,
  SAVED_PLACE_CARD_PROBLEM_TYPE,
  type SavedPlaceCardProblemCode,
} from "./types";

const FIXTURE_DIR = new URL(
  "../../../../../backend/src/test/resources/saved-place-card/contract/",
  import.meta.url,
);

const bytes = (name: string): Uint8Array =>
  readFileSync(new URL(name, FIXTURE_DIR));

const raw = (name: string): string =>
  readFileSync(new URL(name, FIXTURE_DIR), { encoding: "utf8" });

const request = (): Record<string, unknown> =>
  JSON.parse(raw("request-valid.json")) as Record<string, unknown>;

const response = (): Record<string, unknown> =>
  JSON.parse(raw("response-valid.json")) as Record<string, unknown>;

const clone = (value: unknown): Record<string, unknown> =>
  JSON.parse(JSON.stringify(value)) as Record<string, unknown>;

const ascii = (value: string): Uint8Array =>
  Uint8Array.from([...value].map((character) => character.charCodeAt(0)));

const OTHER_UUID = "30000000-0000-4000-8000-000000000148";

describe("saved-place canonical Backend fixtures", () => {
  it("accepts and byte-round-trips the request and response", () => {
    const parsedRequest = parseSavedPlaceCardBatchRequest(
      decodeSavedPlaceCardJson(bytes("request-valid.json"), "request"),
    );
    const parsedResponse = parseSavedPlaceCardBatchResponse(
      decodeSavedPlaceCardJson(bytes("response-valid.json"), "response"),
    );

    expect(JSON.stringify(parsedRequest)).toBe(
      raw("request-valid.json").trimEnd(),
    );
    expect(JSON.stringify(parsedResponse)).toBe(
      raw("response-valid.json").trimEnd(),
    );
  });

  it("accepts canonical terminal and retryable problems", () => {
    for (const [name, status] of [
      ["problem-proof-invalid.json", 422],
      ["problem-unavailable.json", 503],
    ] as const) {
      const parsed = parseSavedPlaceCardProblem(
        decodeSavedPlaceCardJson(bytes(name), "problem"),
        status,
      );
      expect(JSON.stringify(parsed)).toBe(raw(name).trimEnd());
    }
  });
});

describe("saved-place strict request contract", () => {
  it("rejects unknown, missing, duplicate, wrong-type, and noncanonical values", () => {
    const hostile: unknown[] = [];
    hostile.push({ ...request(), userId: OTHER_UUID });
    const missing = request();
    delete missing["saveProof"];
    hostile.push(missing);
    hostile.push({ ...request(), saveProof: null });
    hostile.push({ ...request(), saveProof: "ppsp2.fixture.AAAA.AAAA" });
    hostile.push({
      ...request(),
      saveProof: "ppsp1.fixture.AAAAAAAAAAAAAAAA.A",
    });
    hostile.push({ ...request(), selectedCandidateIds: [] });
    hostile.push({
      ...request(),
      selectedCandidateIds: Array.from(
        { length: 11 },
        (_, index) => `kc-${String(index)}`,
      ),
    });
    hostile.push({ ...request(), selectedCandidateIds: ["kc-1", "kc-1"] });
    hostile.push({ ...request(), selectedCandidateIds: [" "] });
    for (const blank of ["\u00a0", "\u001c", "\u0085", "\ufeff"]) {
      hostile.push({ ...request(), selectedCandidateIds: [blank] });
    }
    hostile.push({ ...request(), selectedCandidateIds: [1] });
    hostile.push({
      ...request(),
      idempotencyKey: "01890F2E-B844-4E9F-A4D2-2F9A1A79C03B",
    });
    hostile.push({
      ...request(),
      idempotencyKey: "01890f2e-b844-5e9f-a4d2-2f9a1a79c03b",
    });

    for (const value of hostile) {
      expect(() => parseSavedPlaceCardBatchRequest(value)).toThrowError(
        SavedPlaceCardContractViolation,
      );
    }

    expect(
      parseSavedPlaceCardBatchRequest({
        ...request(),
        selectedCandidateIds: ["\u200b"],
      }).selectedCandidateIds,
    ).toEqual(["\u200b"]);
  });

  it("rejects duplicate raw JSON members and decoded-body overflow", () => {
    const duplicate = raw("request-valid.json").replace(
      '"saveProof":',
      '"saveProof":"ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA","saveProof":',
    );
    expect(() =>
      decodeSavedPlaceCardJson(ascii(duplicate), "request"),
    ).toThrowError(SavedPlaceCardContractViolation);
    const escapedDuplicate = raw("request-valid.json").replace(
      '"saveProof":',
      '"\\u0073aveProof":"duplicate","saveProof":',
    );
    expect(() =>
      decodeSavedPlaceCardJson(ascii(escapedDuplicate), "request"),
    ).toThrowError(SavedPlaceCardContractViolation);
    expect(() =>
      decodeSavedPlaceCardJson(new Uint8Array(139_265), "request"),
    ).toThrowError(SavedPlaceCardContractViolation);
    expect(() =>
      decodeSavedPlaceCardJson(new Uint8Array([0xff]), "request"),
    ).toThrowError(SavedPlaceCardContractViolation);
    expect(() =>
      decodeSavedPlaceCardJson(
        new Uint8Array([0xef, 0xbb, 0xbf, ...ascii(raw("request-valid.json"))]),
        "request",
      ),
    ).toThrowError(SavedPlaceCardContractViolation);
    expect(() =>
      decodeSavedPlaceCardJson(
        new Uint8Array(
          [...raw("request-valid.json")].flatMap((character) => [
            character.charCodeAt(0),
            0,
          ]),
        ),
        "request",
      ),
    ).toThrowError(SavedPlaceCardContractViolation);
  });
});

describe("saved-place strict response and problem contracts", () => {
  it("rejects response drift, unsafe revision, wrong order, and private fields", () => {
    const cases: Record<string, unknown>[] = [];
    cases.push({ ...response(), schemaVersion: "saved-place-card-batch.v2" });
    cases.push({ ...response(), requestId: OTHER_UUID });

    for (const [key, value] of [
      ["selectionIndex", 1],
      ["cardId", "ABCDEF00-0000-4000-8000-000000000148"],
      ["outcome", "UPDATED"],
      ["revision", 0],
      ["revision", SAVED_PLACE_CARD_MAX_REVISION + 1],
      ["revision", 1.5],
      ["userId", OTHER_UUID],
    ] as const) {
      const candidate = clone(response());
      (candidate["items"] as Record<string, unknown>[])[0]![key] = value;
      cases.push(candidate);
    }

    for (const value of cases) {
      expect(() => parseSavedPlaceCardBatchResponse(value)).toThrowError(
        SavedPlaceCardContractViolation,
      );
    }
  });

  it("closes every problem status/code/retryable tuple", () => {
    for (const code of SAVED_PLACE_CARD_PROBLEM_CODES) {
      const canonical = {
        type: SAVED_PLACE_CARD_PROBLEM_TYPE,
        title: savedPlaceCardProblemTitle(code),
        status: SAVED_PLACE_CARD_PROBLEM_STATUS[code],
        code,
        retryable: SAVED_PLACE_CARD_PROBLEM_RETRYABLE[code],
      };
      expect(parseSavedPlaceCardProblem(canonical, canonical.status)).toEqual(
        canonical,
      );
      expect(() =>
        parseSavedPlaceCardProblem(
          { ...canonical, retryable: !canonical.retryable },
          canonical.status,
        ),
      ).toThrowError(SavedPlaceCardContractViolation);
      expect(() =>
        parseSavedPlaceCardProblem(canonical, canonical.status + 1),
      ).toThrowError(SavedPlaceCardContractViolation);
    }
  });

  it("rejects unknown, missing, and wrong-type problem fields", () => {
    const canonical = {
      type: SAVED_PLACE_CARD_PROBLEM_TYPE,
      title: SAVED_PLACE_CARD_PROBLEM_TITLE,
      status: 503,
      code: "SAVED_PLACE_CARD_UNAVAILABLE",
      retryable: true,
    } as const;
    const missing = { ...canonical } as Record<string, unknown>;
    delete missing["title"];
    for (const hostile of [
      { ...canonical, detail: "private" },
      missing,
      { ...canonical, status: "503" },
      { ...canonical, code: "UNKNOWN" },
      { ...canonical, retryable: "true" },
    ]) {
      expect(() => parseSavedPlaceCardProblem(hostile, 503)).toThrowError(
        SavedPlaceCardContractViolation,
      );
    }
  });

  it("rejects duplicate members before object parsing on response and problem", () => {
    const duplicateResponse = raw("response-valid.json").replace(
      '"schemaVersion":',
      '"schemaVersion":"saved-place-card-batch.v1","schemaVersion":',
    );
    const duplicateProblem = raw("problem-unavailable.json").replace(
      '"retryable":',
      '"retryable":false,"retryable":',
    );
    expect(() =>
      decodeSavedPlaceCardJson(ascii(duplicateResponse), "response"),
    ).toThrowError(SavedPlaceCardContractViolation);
    expect(() =>
      decodeSavedPlaceCardJson(ascii(duplicateProblem), "problem"),
    ).toThrowError(SavedPlaceCardContractViolation);
    const nestedDuplicate = raw("response-valid.json").replace(
      '"revision":1',
      '"revision":2,"revision":1',
    );
    expect(() =>
      decodeSavedPlaceCardJson(ascii(nestedDuplicate), "response"),
    ).toThrowError(SavedPlaceCardContractViolation);
  });
});

describe("saved-place public exports", () => {
  it("exports only the approved closed contract through the root barrel", () => {
    expect(SAVED_PLACE_CARD_OUTCOMES).toEqual([
      "CREATED",
      "SOURCE_ATTACHED",
      "ALREADY_SAVED",
    ]);
    expect(SAVED_PLACE_CARD_PROBLEM_CODES).toHaveLength(11);
    expect(shared.placeCardBatchContract.parseSavedPlaceCardBatchRequest).toBe(
      parseSavedPlaceCardBatchRequest,
    );
    expect(shared.placeCardBatchContract.parseSavedPlaceCardBatchResponse).toBe(
      parseSavedPlaceCardBatchResponse,
    );
    expect(shared.placeCardBatchContract.parseSavedPlaceCardProblem).toBe(
      parseSavedPlaceCardProblem,
    );
    expect(savedPlaceSubpath.parseSavedPlaceCardBatchRequest).toBe(
      parseSavedPlaceCardBatchRequest,
    );
  });

  it("keeps the problem code type closed", () => {
    const code: SavedPlaceCardProblemCode = "SAVED_PLACE_CARD_UNAVAILABLE";
    expect(SAVED_PLACE_CARD_PROBLEM_STATUS[code]).toBe(503);
  });
});
