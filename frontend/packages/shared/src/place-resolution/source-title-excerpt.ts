import {
  PLACE_RESOLUTION_V3_SCHEMA_VERSION,
  type PlaceCandidateResolutionResponseV3,
} from "./v3-types";

/** Display-only plain text. Never use this value as source evidence or a save title. */
export function extractSourceTitleExcerpt(
  caption: string | null,
): string | null {
  if (caption === null || typeof Intl.Segmenter !== "function") return null;
  const segmenter = new Intl.Segmenter("ko", { granularity: "grapheme" });
  // Protect dots and assigned query parameters inside URLs/accounts, not sentence punctuation.
  const tokens =
    /[\p{L}\p{N}_.+-]+@[\p{L}\p{N}_.-]+|\+?\d[\d ().-]{5,}\d|(?:https?:\/\/|www\.)[^\s!?]+(?:\?(?=[^\s!?]*=)[^\s!?]+)?|@[\p{L}\p{N}_]+(?:\.[\p{L}\p{N}_]+)*|[.!?\r\n]/gu;
  let start = 0;
  function content(sentence: string): string | null {
    let value = sentence.trim();
    // Only closed ad labels and leading standalone decorative graphemes are discarded.
    for (;;) {
      const label = value.match(/^\[#?광고\]\s*/u);
      if (label) {
        value = value.slice(label[0].length);
        continue;
      }
      const first = segmenter.segment(value)[Symbol.iterator]().next()
        .value?.segment;
      const keycap =
        first !== undefined && /^[#*0-9]\uFE0F?\u20E3$/u.test(first);
      if (
        first &&
        (keycap ||
          (/[\p{Extended_Pictographic}\p{Regional_Indicator}]/u.test(first) &&
            !/[\p{L}\p{N}]/u.test(first)))
      ) {
        value = value.slice(first.length).trimStart();
        continue;
      }
      break;
    }
    value = value.replace(/\s+/gu, " ").trim();
    const meaningful = value
      .replace(
        /(?:https?:\/\/|www\.)\S+|[\p{L}\p{N}_.+-]+@[\p{L}\p{N}_.-]+|@[\p{L}\p{N}_.]+/gu,
        "",
      )
      .replace(/\+?\d[\d\s().-]{5,}\d/gu, "");
    if (!/[\p{L}\p{N}]/u.test(meaningful)) return null;
    const clusters: string[] = [];
    for (const { segment } of segmenter.segment(value)) {
      if (clusters.length === 120) return clusters.slice(0, 119).join("") + "…";
      clusters.push(segment);
    }
    return clusters.join("");
  }
  for (const match of caption.matchAll(tokens)) {
    const token = match[0];
    let end = match.index + token.length;
    if (token.length > 1) {
      if (!/[.!?]$/u.test(token)) continue;
      // A URL's trailing punctuation can terminate the surrounding sentence.
    } else if (
      token === "." &&
      /[0-9]/u.test(caption[match.index - 1] ?? "") &&
      /[0-9]/u.test(caption[end] ?? "")
    )
      continue;
    if (token === "\r" || token === "\n") end = match.index;
    const excerpt = content(caption.slice(start, end));
    if (excerpt !== null) return excerpt;
    start = match.index + token.length;
  }
  return content(caption.slice(start));
}

/** The caller supplies the existing strict parser's v3 result; no response is mutated. */
export function projectSourceTitleExcerpt(
  response: Omit<
    PlaceCandidateResolutionResponseV3,
    "schemaVersion" | "places" | "processingPolicy" | "reasonCode"
  > & { schemaVersion: string },
): string | null {
  if (
    ![
      PLACE_RESOLUTION_V3_SCHEMA_VERSION,
      "instagram-place-candidate-resolution.v4",
    ].includes(response.schemaVersion) ||
    response.sourcePresentation === null ||
    response.sourcePresentation.title !== null ||
    !["SUCCEEDED", "PARTIAL", "NO_CANDIDATE"].includes(
      response.contextExtraction.status,
    ) ||
    response.document?.caption.status !== "COLLECTED"
  )
    return null;
  return extractSourceTitleExcerpt(response.document.caption.text);
}
