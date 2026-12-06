import { parseCanonicalYoutubeVideoUrl } from "../extraction/youtube-url";
import { isWellFormedUnicode, utf8ByteLength } from "../extraction/code-points";
import { parseCanonicalTikTokPostUrl } from "../extraction/tiktok-url";
import { parseCanonicalInstagramUrl } from "../extraction/url";
import { parseSavedPlaceCardBatchRequest, SavedPlaceCardContractViolation } from "./parse";

export interface SavedPlaceSourceInformation {
  readonly sourceUrl: string;
  readonly summary: string | null;
  readonly displayTexts: readonly string[];
}
export type SourceInformationAction = "NEW" | "ALREADY_LINKED" | "FILL_EMPTY" | "KEEP_EXISTING" | "ATTACH_ONLY" | "CHOOSE";
export type SourceInformationDecision = "AUTO" | "KEEP_EXISTING" | "USE_INCOMING";
export interface SourceInformationChoice {
  readonly expectedCardId: string | null;
  readonly expectedRevision: number | null;
  readonly decision: SourceInformationDecision;
}
export interface SourceInformationComparisonItem {
  readonly candidateId: string;
  readonly expectedCardId: string | null;
  readonly expectedRevision: number | null;
  readonly action: SourceInformationAction;
  readonly existingInformation: SavedPlaceSourceInformation | null;
  readonly incomingInformation: SavedPlaceSourceInformation | null;
}
export interface SourceInformationComparison {
  readonly schemaVersion: "saved-place-source-information-comparison.v1";
  readonly items: readonly SourceInformationComparisonItem[];
}
export interface SourceInformationComparisonRequest {
  readonly url: string;
  readonly saveProof: string;
  readonly selectedCandidateIds: readonly string[];
}
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const invalid = (): never => { throw new SavedPlaceCardContractViolation("Invalid source information contract"); };
function exact(value: unknown, keys: readonly string[]): Record<string, unknown> {
  if (value === null || typeof value !== "object" || Array.isArray(value)) return invalid();
  const row = value as Record<string, unknown>;
  if (Object.keys(row).length !== keys.length || keys.some(key => !Object.hasOwn(row, key))) return invalid();
  return row;
}
function text(value: unknown, cap: number): string {
  if (typeof value !== "string" || !isWellFormedUnicode(value) || value.includes("\0") || utf8ByteLength(value) < 1 || utf8ByteLength(value) > cap) return invalid();
  return value;
}
function sourceUrl(value: unknown): string {
  const url = text(value, 2048);
  return parseCanonicalInstagramUrl(url) === null ? invalid() : url;
}
export function parseSavedPlaceSourceSummary(value: unknown) {
  if (value === null) return null;
  const row = exact(value, ["platform", "url"]);
  if (row.platform === "PINPOP_MAP" && row.url === null) return { platform: row.platform, url: null };
  const url = text(row.url, 2048);
  if (row.platform === "INSTAGRAM" && parseCanonicalInstagramUrl(url) !== null) return { platform: row.platform, url };
  if (row.platform === "TIKTOK" && parseCanonicalTikTokPostUrl(url) !== null) return { platform: row.platform, url };
  return invalid();
}
export function parseSocialSavedPlaceSourceSummary(value: unknown) {
  if (value !== null && typeof value === "object" && "platform" in value && value.platform === "YOUTUBE") {
    const row = exact(value, ["platform", "url"]);
    const video = parseCanonicalYoutubeVideoUrl(text(row.url, 2048));
    if (video === null) return invalid();
    return { platform: "YOUTUBE" as const, url: video.canonicalUrl };
  }
  return parseSavedPlaceSourceSummary(value);
}
function pair(id: unknown, revision: unknown): void {
  if (id === null && revision === null) return;
  if (typeof id !== "string" || !UUID.test(id) || typeof revision !== "number" || !Number.isSafeInteger(revision) || revision < 1) invalid();
}
export function parseSavedPlaceSourceInformation(value: unknown): SavedPlaceSourceInformation | null {
  return readSavedPlaceSourceInformation(value, false);
}
export function parseTikTokCompatibleSourceInformation(value: unknown): SavedPlaceSourceInformation | null {
  return readSavedPlaceSourceInformation(value, true);
}
export function parseSocialSavedPlaceSourceInformation(value: unknown): SavedPlaceSourceInformation | null {
  return readSavedPlaceSourceInformation(value, true, true);
}
function readSavedPlaceSourceInformation(value: unknown, tiktok: boolean, youtube = false): SavedPlaceSourceInformation | null {
  if (value === null) return null;
  const row = exact(value, ["sourceUrl", "summary", "displayTexts"]);
  const summary = row.summary === null ? null : text(row.summary, 600);
  if (!Array.isArray(row.displayTexts) || row.displayTexts.length > (summary === null ? 13 : 5)) return invalid();
  const displayTexts = row.displayTexts.map(value => text(value, summary === null ? 128 : 64));
  if (new Set(displayTexts).size !== displayTexts.length || displayTexts.reduce((n, value) => n + utf8ByteLength(value), 0) > (summary === null ? 1344 : 320)
      || summary === null && displayTexts.length === 0) return invalid();
  const url = text(row.sourceUrl, 2048);
  return { sourceUrl: (tiktok && parseCanonicalTikTokPostUrl(url) !== null || youtube && parseCanonicalYoutubeVideoUrl(url) !== null) ? url : sourceUrl(url), summary, displayTexts };
}
export function sameSourceInformation(left: SavedPlaceSourceInformation | null, right: SavedPlaceSourceInformation | null): boolean {
  return left === null || right === null ? left === right
    : left.summary === right.summary && left.displayTexts.length === right.displayTexts.length && left.displayTexts.every((value, index) => value === right.displayTexts[index]);
}
export function parseSourceInformationChoice(value: unknown): SourceInformationChoice {
  const row = exact(value, ["expectedCardId", "expectedRevision", "decision"]);
  pair(row.expectedCardId, row.expectedRevision);
  if (!["AUTO", "KEEP_EXISTING", "USE_INCOMING"].includes(String(row.decision))) return invalid();
  return { expectedCardId: row.expectedCardId as string | null, expectedRevision: row.expectedRevision as number | null, decision: row.decision as SourceInformationDecision };
}
export function createSourceInformationComparisonRequest(url: string, saveProof: string, selectedCandidateIds: readonly string[]): SourceInformationComparisonRequest {
  const validated = parseSavedPlaceCardBatchRequest({ saveProof, selectedCandidateIds, idempotencyKey: "00000000-0000-4000-8000-000000000210" });
  const result = { url: sourceUrl(url), saveProof: validated.saveProof, selectedCandidateIds: validated.selectedCandidateIds };
  if (utf8ByteLength(JSON.stringify(result)) > 196608) return invalid();
  return result;
}
export function parseSourceInformationComparison(value: unknown, request: SourceInformationComparisonRequest): SourceInformationComparison {
  return readSourceInformationComparison(value, request, parseSavedPlaceSourceInformation);
}
export function readTikTokSourceInformationComparison(value: unknown, request: SourceInformationComparisonRequest): SourceInformationComparison {
  return readSourceInformationComparison(value, request, parseTikTokCompatibleSourceInformation);
}
export function readSocialSourceInformationComparison(value: unknown, request: SourceInformationComparisonRequest): SourceInformationComparison {
  return readSourceInformationComparison(value, request, parseSocialSavedPlaceSourceInformation);
}
function readSourceInformationComparison(value: unknown, request: SourceInformationComparisonRequest,
    parseInformation: typeof parseSavedPlaceSourceInformation): SourceInformationComparison {
  const root = exact(value, ["schemaVersion", "items"]);
  if (root.schemaVersion !== "saved-place-source-information-comparison.v1" || !Array.isArray(root.items)
      || root.items.length !== request.selectedCandidateIds.length || root.items.length < 1 || root.items.length > 10
      || utf8ByteLength(JSON.stringify(value)) > 262144) return invalid();
  const items = root.items.map((value, index): SourceInformationComparisonItem => {
    const row = exact(value, ["candidateId", "expectedCardId", "expectedRevision", "action", "existingInformation", "incomingInformation"]);
    if (row.candidateId !== request.selectedCandidateIds[index]) return invalid();
    pair(row.expectedCardId, row.expectedRevision);
    const existingInformation = parseInformation(row.existingInformation);
    const incomingInformation = parseInformation(row.incomingInformation);
    if (incomingInformation !== null && incomingInformation.sourceUrl !== request.url) return invalid();
    if (row.action === "NEW") {
      if (row.expectedCardId !== null || existingInformation !== null) return invalid();
    } else {
      if (row.expectedCardId === null) return invalid();
      switch (row.action) {
        case "ALREADY_LINKED": break;
        case "FILL_EMPTY": if (existingInformation !== null || incomingInformation === null) return invalid(); break;
        case "KEEP_EXISTING": if (incomingInformation !== null) return invalid(); break;
        case "ATTACH_ONLY": if (existingInformation === null || incomingInformation === null || !sameSourceInformation(existingInformation, incomingInformation)) return invalid(); break;
        case "CHOOSE": if (existingInformation === null || incomingInformation === null || sameSourceInformation(existingInformation, incomingInformation)) return invalid(); break;
        default: return invalid();
      }
    }
    return { candidateId: row.candidateId as string, expectedCardId: row.expectedCardId as string | null,
      expectedRevision: row.expectedRevision as number | null, action: row.action as SourceInformationAction, existingInformation, incomingInformation };
  });
  return { schemaVersion: "saved-place-source-information-comparison.v1", items };
}
/** Starts with no chosen side. Only a complete decision set may become the frozen batch submission. */
export function completeSourceInformationChoices(comparison: SourceInformationComparison, decisions: Readonly<Record<string, SourceInformationDecision>>): readonly SourceInformationChoice[] | null {
  const choices: SourceInformationChoice[] = [];
  for (const item of comparison.items) {
    const decision = item.action === "CHOOSE" ? decisions[item.candidateId] : "AUTO";
    if (decision === undefined || item.action === "CHOOSE" && decision === "AUTO") return null;
    choices.push({ expectedCardId: item.expectedCardId, expectedRevision: item.expectedRevision, decision });
  }
  return choices;
}
