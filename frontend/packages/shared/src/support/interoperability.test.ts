import { readFileSync } from "node:fs";
import { createHash } from "node:crypto";
import { describe, expect, it } from "vitest";
import { canonicalSupportMutationPayload, communicationUtf8, decodeCommunicationJson, normalizeCommunicationText,
  decodeCommunicationCursor, classifySupportKeyTime, type SupportMutationAction, type CommunicationCursorKind } from "./index";
const fixtures = JSON.parse(readFileSync(new URL("./fixtures/wire-v1.json", import.meta.url), {encoding: "utf8"})) as {
  mutations: {name: string; action: SupportMutationAction; raw: string; accepted: boolean; canonical: string | null; sha256: string | null}[];
  decode: {name: string; hex: string; cap: number; accepted: boolean}[];
  texts: {name: string; value: string; field: "title" | "body"; limit: number; expected: string | null}[];
  cursors: {name: string; value: string; kind: CommunicationCursorKind; filters: Record<string,string|null>; accepted: boolean}[];
  keys: {name: string; key: string; now: number; receipt: boolean; expected: string}[];
};
describe("language-neutral support v1 interoperability", () => {
  for (const v of fixtures.mutations) it(`mutation ${v.name}`, () => {
    const run = () => canonicalSupportMutationPayload(v.action, decodeCommunicationJson(communicationUtf8(v.raw), 131072));
    if (!v.accepted) expect(run).toThrow();
    else { const result = run(); expect(result).toBe(v.canonical); expect(createHash("sha256").update(communicationUtf8(result)).digest("hex")).toBe(v.sha256); }
  });
  for (const v of fixtures.decode) it(`decode ${v.name}`, () => {
    const run = () => decodeCommunicationJson(Uint8Array.from(v.hex.match(/../gu)!.map(x => Number.parseInt(x,16))), v.cap);
    if (v.accepted) expect(run).not.toThrow(); else expect(run).toThrow();
  });
  for (const v of fixtures.texts) it(`text ${v.name}`, () => {
    const run = () => normalizeCommunicationText(v.value, v.field, v.limit);
    if (v.expected === null) expect(run).toThrow(); else expect(run()).toBe(v.expected);
  });
  for (const v of fixtures.cursors) it(`cursor ${v.name}`, () => {
    const run = () => decodeCommunicationCursor(v.value, v.kind, v.filters);
    if (v.accepted) expect(run).not.toThrow(); else expect(run).toThrow();
  });
  for (const v of fixtures.keys) it(`key ${v.name}`, () => {
    const run = () => classifySupportKeyTime(v.key, v.now, v.receipt);
    if (v.expected === "REJECTED") expect(run).toThrow(); else expect(run()).toBe(v.expected);
  });
});
