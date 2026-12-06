import { isWellFormedUnicode, utf8ByteLength } from "../extraction/code-points";
import { PlaceResolutionContractViolation, placeResolutionFieldReaders as read } from "./parse";

export interface PlaceSourceInformation {
  readonly summary: string | null;
  readonly keywords: readonly string[];
  readonly mentionedItems: readonly { readonly type: "MENU_ITEM" | "PRODUCT" | "SERVICE" | "AMENITY" | "OTHER"; readonly text: string }[];
}
const fail = (path: string): never => { throw new PlaceResolutionContractViolation(path, "invalid source information"); };
function text(value: unknown, cap: number, path: string): string {
  if (typeof value !== "string" || !isWellFormedUnicode(value) || value.includes("\0") || utf8ByteLength(value) < 1 || utf8ByteLength(value) > cap) return fail(path);
  return value;
}
export function parsePlaceSourceInformation(value: unknown, path = "$.sourceInformation"): PlaceSourceInformation | null {
  if (value === null) return null;
  const row = read.exact(value, path, ["summary", "keywords", "mentionedItems"]);
  const summary = row.summary === null ? null : text(row.summary, 600, path);
  if (!Array.isArray(row.keywords) || row.keywords.length > 5 || !Array.isArray(row.mentionedItems) || row.mentionedItems.length > 8) return fail(path);
  const keywords = row.keywords.map(value => text(value, 64, path));
  const mentionedItems = row.mentionedItems.map((value): PlaceSourceInformation["mentionedItems"][number] => {
    const item = read.exact(value, path, ["type", "text"]);
    if (!["MENU_ITEM", "PRODUCT", "SERVICE", "AMENITY", "OTHER"].includes(String(item.type))) return fail(path);
    return { type: item.type as PlaceSourceInformation["mentionedItems"][number]["type"], text: text(item.text, 128, path) };
  });
  if (summary === null && keywords.length === 0 && mentionedItems.length === 0) return fail(path);
  return { summary, keywords, mentionedItems };
}
/** Only the accepted description belonging to this exact row may initialize an editable note. */
export function sourceInformationNote(value: PlaceSourceInformation | null): string {
  return value === null ? "" : value.summary ?? [...new Set([...value.keywords, ...value.mentionedItems.map(item => item.text)])].join("\n");
}
