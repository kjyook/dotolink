import { codePointLength, codePointSlice, lowestOccurrenceStart } from "../extraction/code-points";
import type { PlaceResolutionCollectionContext, PlaceContextResolution, ResolutionEvidence, ResolutionStringField } from "./types";

type Reject = (path: string, message: string) => never;
type NameRange = { start: number; end: number };

/** Only the evidence policy differs from genuine v2; no fields are removed or shadowed. */
export function validateAssignedEvidenceV3(
  caption: string,
  collection: PlaceResolutionCollectionContext,
  places: readonly PlaceContextResolution[],
  path: string,
  reject: Reject,
): void {
  const captionEnd = codePointLength(caption);
  const names = places.map((place, index) =>
    nameRange(caption, place.placeName, captionEnd, `${path}.places[${index}].placeName`, reject));
  names.forEach((name, index) => {
    const previous = names[index - 1];
    if (previous && (previous.start >= name.start || previous.end > name.start))
      reject(`${path}.places`, "assigned name ranges must be ordered and non-overlapping");
  });
  const { entries, fences } = sourceEntries(caption, names);
  const headerEnd = names[0]?.start ?? captionEnd;
  copiedEvidence(caption, collection.regionText, { start: 0, end: headerEnd }, path, reject);
  exactEvidence(caption, collection.declaredPlaceCount.evidence, 0, headerEnd, path, reject);
  exactEvidence(caption, collection.multiPlaceIntent.evidence, 0, headerEnd, path, reject);
  places.forEach((place, index) => {
    const name = names[index]!;
    const beforeStart = Math.max(names[index - 1]?.end ?? 0, ...fences.filter(fence => fence <= name.start));
    const afterEnd = Math.min(names[index + 1]?.start ?? captionEnd, fences.find(fence => fence > name.start) ?? captionEnd);
    const entry = entries.find(owner => name.start >= owner.start && name.end <= owner.end);
    copiedEvidence(caption, place.placeName, entry ? { start: Math.max(entry.start, names[index - 1]?.end ?? 0), end: entry.end } : name, path, reject);
    copiedEvidence(caption, place.regionHint, entry ?? { start: Math.min(beforeStart, afterEnd), end: afterEnd }, path, reject);
    const owner = entry ?? { start: Math.min(name.start, afterEnd), end: afterEnd };
    copiedEvidence(caption, place.branchHint, owner, path, reject);
    copiedEvidence(caption, place.addressHint, owner, path, reject);
    copiedEvidence(caption, place.contextHint, owner, path, reject);
    const branch = place.branchHint.evidence;
    if (branch && !(branch.startCodePoint >= name.start && branch.endCodePoint <= name.end)) {
      const suffix = codePointSlice(caption, branch.endCodePoint, captionEnd);
      if (suffix === null) reject(path, "branch exceeds Caption bounds");
      if (suffix.startsWith("로") || suffix.startsWith("길")) reject(path, "road name alone cannot establish branch");
    }
  });
}

function nameRange(
  caption: string, name: ResolutionStringField, captionEnd: number, path: string, reject: Reject,
): NameRange {
  const evidence = name.evidence;
  if (name.value === null || evidence === null)
    reject(path, "assigned name requires value and evidence");
  exactEvidence(caption, evidence, 0, captionEnd, path, reject);
  if (evidence.quote !== name.value) reject(path, "assigned name requires minimal value evidence");
  const relative = lowestOccurrenceStart(evidence.quote, name.value);
  if (relative === null) reject(path, "assigned name must occur in its evidence");
  const start = evidence.startCodePoint + relative;
  return { start, end: start + codePointLength(name.value) };
}

function exactEvidence(
  caption: string, evidence: ResolutionEvidence | null,
  windowStart: number, windowEnd: number, path: string, reject: Reject,
): void {
  if (evidence === null) return;
  if (evidence.startCodePoint < windowStart || evidence.endCodePoint > windowEnd
      || codePointSlice(caption, evidence.startCodePoint, evidence.endCodePoint) !== evidence.quote)
    reject(path, "v3 evidence must retain its exact assigned Caption slice and window");
}

type Bounds = { start: number; end: number };
type Header = { start: number; end: number; text: string; ordinal: number; marker: string; nonPlaceList: boolean; menuGroup: number };
const NUMBER_HEADER = /^[\t ]*(?:([➊➋➌➍➎➏➐➑➒➓❶❷❸❹❺❻❼❽❾❿])|([1-9][0-9]?)[.)、:])[\t ]*([^\r\n\u0085\u2028\u2029]+)(?![\s\S])/;
const PLACE_HEADER = /^[\t ]*(?:📍[\t\x0B\f \u00A0\u1680\u2000-\u200A\u202F\u205F\u3000\uFEFF]*|(?:상호|상호명|장소|매장명|가게)[\t ]*[:：][\t\x0B\f \u00A0\u1680\u2000-\u200A\u202F\u205F\u3000\uFEFF]*)([^\r\n\u0085\u2028\u2029]+)(?![\s\S])/;
const LOCATION_CONTEXT = /(?:[가-힣]+(?:역|구|군|읍|면|동)(?:[\t\n\x0B\f\r \u00A0\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000\uFEFF/·,]|(?![\s\S]))|[가-힣]+(?:로|길)[\t ]*[0-9]|(?:위치|주소|지역)[\t ]*[:：])/;
function containsLocationName(text: string, value: string): boolean {
  const separators = "\t /·,";
  for (let start = text.indexOf(value); start >= 0; start = text.indexOf(value, start + 1)) {
    const end = start + value.length;
    if ((start === 0 || separators.includes(text[start - 1]!))
      && (end === text.length || separators.includes(text[end]!))) return true;
  }
  return false;
}

const LOCATION_ONLY = /^(?:[가-힣0-9]+(?:역|시|도|구|군|읍|면|동|리)|서울|부산|대구|인천|광주|대전|울산|세종|경기|강원|충북|충남|전북|전남|경북|경남|제주)(?:[\t /·,]+(?:[가-힣0-9]+(?:역|시|도|구|군|읍|면|동|리)|[0-9]+번?[\t ]*출구))*[\t ]*(?![\s\S])/;
const NON_PLACE_HEADER = /(?:https?:\/\/|www\.|@|[0-9][\t ,]*원|[0-9]:[0-9]|^(?:메뉴|가격|영업|운영|시간|주소|위치)[\t ]*[:：])/;

function addressLine(text: string): boolean {
  if (!/^(?:서울|부산|대구|인천|광주|대전|울산|세종|경기|강원|충북|충남|전북|전남|경북|경남|제주|[가-힣0-9]+[시도군구읍면동리]|[가-힣]+[동로][0-9]+가)[\t\x0B\f \u00A0\u1680\u2000-\u200A\u202F\u205F\u3000\uFEFF,/·]+.*/.test(text)) return false;
  return /(?:[가-힣0-9]+(?:로|길)[\t\x0B\f \u00A0\u1680\u2000-\u200A\u202F\u205F\u3000\uFEFF,/·]*[0-9]+(?:-[0-9]+)?(?=[\t\x0B\f \u00A0\u1680\u2000-\u200A\u202F\u205F\u3000\uFEFF,/·]|[.!?;:。！？](?=[\t\x0B\f \u00A0\u1680\u2000-\u200A\u202F\u205F\u3000\uFEFF]|$)|$)|[가-힣0-9]+(?:동|리|[0-9]+가)[\t\x0B\f \u00A0\u1680\u2000-\u200A\u202F\u205F\u3000\uFEFF,/·]+[0-9]+(?:-[0-9]+)?(?=[\t\x0B\f \u00A0\u1680\u2000-\u200A\u202F\u205F\u3000\uFEFF,/·]|[.!?;:。！？](?=[\t\x0B\f \u00A0\u1680\u2000-\u200A\u202F\u205F\u3000\uFEFF]|$)|$))/.test(text);
}

/** Same bounded source grammar as the Backend inbound policy; no generated fields exist here. */
function sourceEntries(caption: string, names: readonly NameRange[]): { entries: Bounds[]; fences: number[] } {
  const headers: Header[] = [];
  let offset = 0;
  let nonPlaceList = false;
  let menuGroup = -1;
  for (const sourceLine of caption.split("\n")) {
    const line = sourceLine.endsWith("\r") ? sourceLine.slice(0, -1) : sourceLine;
    if (/^[\t ]*(?:메뉴|가격|운영시간|시간|계정)[\t ]*[:：]?[\t ]*(?![\s\S])/.test(line)) { nonPlaceList = true; menuGroup = offset; }
    const numbered = NUMBER_HEADER.exec(line);
    const explicit = PLACE_HEADER.exec(line);
    if (numbered) {
      const token = numbered[1];
      let ordinal = token === undefined ? Number(numbered[2]) : "➊➋➌➍➎➏➐➑➒➓".indexOf(token) + 1;
      if (ordinal === 0) ordinal = "❶❷❸❹❺❻❼❽❾❿".indexOf(token!) + 1;
      headers.push({ start: offset, end: offset + codePointLength(line), text: numbered[3]!, ordinal,
        marker: token === undefined ? line.trimStart()[numbered[2]!.length]! : ("➊➋➌➍➎➏➐➑➒➓".includes(token) ? "➊" : "❶"), nonPlaceList, menuGroup: nonPlaceList ? menuGroup : -1 });
    } else if (explicit && !addressLine(explicit[1]!)) {
      const previous = headers[headers.length - 1];
      const nestedNumbered = previous !== undefined && previous.ordinal > 0;
      const pinStart = offset;
      const pinEnd = offset + codePointLength(line);
      const groundedPin = names.some(name => {
        const value = codePointSlice(caption, name.start, name.end);
        return name.start >= pinStart && name.end <= pinEnd && value !== null && containsLocationName(explicit[1]!, value) && (!nestedNumbered || !previous.text.includes(value));
      });
      const locationPin = /^[\t ]*📍/.test(line) && LOCATION_ONLY.test(explicit[1]!);
      if (!(nestedNumbered && locationPin && !groundedPin)) {
        nonPlaceList = false;
        headers.push({ start: offset, end: offset + codePointLength(line), text: explicit[1]!, ordinal: 0, marker: "", nonPlaceList: false, menuGroup: -1 });
      }
    }
    offset += codePointLength(sourceLine) + 1;
  }
  const end = codePointLength(caption);
  let outerOrdinal = 0;
  let outerMarker = "";
  let activeMenu = -1;
  let nestedMarker = "";
  let resumedOuter = false;
  for (let index = 0; index < headers.length; index++) {
    const header = headers[index]!;
    const grounded = names.some(name => name.start >= header.start && name.end <= header.end);
    if (header.nonPlaceList) {
      if (header.menuGroup !== activeMenu) {
        activeMenu = header.menuGroup;
        nestedMarker = header.marker;
        resumedOuter = false;
      }
      const explicitOuterReturn = outerOrdinal > 0 && header.ordinal === outerOrdinal + 1
        && header.marker === outerMarker && header.marker !== nestedMarker;
      if (header.ordinal > 0 && (resumedOuter || grounded || explicitOuterReturn)
        && !NON_PLACE_HEADER.test(header.text) && !addressLine(header.text)) {
        resumedOuter = true;
        headers[index] = { ...header, nonPlaceList: false, menuGroup: -1 };
      }
    }
    if (!headers[index]!.nonPlaceList) {
      outerOrdinal = header.ordinal;
      outerMarker = header.marker;
    }
  }
  const numbers = headers.filter(header => header.ordinal > 0 && !header.nonPlaceList);
  const consecutive = numbers.every((header, index) => header.ordinal === index + 1);
  const groundedNumberedList = numbers.some(header => names.some(name => name.start >= header.start && name.end <= header.end));
  const fences: number[] = [];
  const accepted = headers.filter((header, index) => {
    if (header.nonPlaceList || NON_PLACE_HEADER.test(header.text) || addressLine(header.text)) return false;
    const next = headers[index + 1]?.start ?? end;
    const grounded = names.some(name => {
      const value = codePointSlice(caption, name.start, name.end);
      return (name.start >= header.start && name.end <= header.end) || (value !== null && header.text.includes(value));
    });
    const context = codePointSlice(caption, header.start, next);
    const location = context !== null && LOCATION_CONTEXT.test(context);
    const unresolvedSequential = header.ordinal > 0 && consecutive
      && (groundedNumberedList || (names.length > 0 && header.start > names[0]!.start));
    if (header.ordinal === 0 || location || unresolvedSequential) fences.push(header.start);
    return header.ordinal === 0 ? grounded || location : consecutive && location;
  });
  const entries = accepted.map(header => ({ start: header.start,
    end: fences.find(fence => fence > header.start) ?? end,
  }));
  return { entries, fences };
}

function copiedEvidence(caption: string, field: ResolutionStringField, owner: Bounds, path: string, reject: Reject): void {
  exactEvidence(caption, field.evidence, owner.start, owner.end, path, reject);
  if (field.evidence !== null && field.evidence.quote !== field.value)
    reject(path, "v3 copied evidence must be the exact value span");
  if (field.evidence !== null) {
    const ownerText = codePointSlice(caption, owner.start, owner.end);
    if (ownerText === null) reject(path, "owner exceeds Caption bounds");
    const first = lowestOccurrenceStart(ownerText, field.value!);
    if (first === null || owner.start + first !== field.evidence.startCodePoint)
      reject(path, "v3 copied field must use earliest owned value");
  }
}
