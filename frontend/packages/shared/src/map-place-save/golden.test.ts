import { readFileSync } from "node:fs";
import { createHash } from "node:crypto";
import { expect, it } from "vitest";
import { mapPlaceSaveDigestFrame } from "./index";
import { savedPlaceLocationVisitDigestFrame } from "../saved-place-visit-v2";
const f = JSON.parse(readFileSync(new URL("../../../../../backend/src/test/resources/saved-place-card-query/map-visit-digest-golden.json", import.meta.url), { encoding: "utf8" }));
it("matches frozen server/client UTF-8 length framing, proof hash, exponent and -0 golden values", () => {
  expect(createHash("sha256").update(mapPlaceSaveDigestFrame(f.ownerId, {selectionProof:f.proof,resultId:f.resultId},f.proofSha256)).digest("hex")).toBe(f.mapSaveSha256);
  expect(createHash("sha256").update(savedPlaceLocationVisitDigestFrame(f.ownerId,f.cardId,{completionMethod:"LOCATION",location:{latitude:-0,longitude:127.5,accuracyMeters:1e-7,capturedAt:"2026-10-05T14:59:59.999Z"}})).digest("hex")).toBe(f.visitSha256);
});
