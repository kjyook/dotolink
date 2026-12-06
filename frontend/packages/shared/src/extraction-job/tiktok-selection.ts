import { isTikTokPreviewUrl, parseCanonicalTikTokPostUrl } from "../extraction/tiktok-url";
import { mapCap, mapExact } from "../map-place-search/wire";
import { parseHybridExtractionJob, type HybridExtractionJob } from "./completion";
import { extractionFieldReaders as read } from "./parse";
import type { NeutralExtractionJob } from "./neutral";
import { readNaverSelection, type NeutralExtractionSelection } from "./neutral-selection";

export interface TikTokExtractionSource {
  readonly platform: "TIKTOK";
  readonly postId: string;
  readonly canonicalUrl: string;
  readonly contentType: "VIDEO" | "PHOTO";
  readonly previewUrl: string | null;
  readonly observedAt: string;
}

export interface TikTokExtractionSelection extends Omit<NeutralExtractionSelection, "schemaVersion" | "source" | "job"> {
  readonly schemaVersion: "extraction-job-selection.tiktok.v1";
  readonly source: TikTokExtractionSource;
  readonly job: NeutralExtractionJob | HybridExtractionJob;
}

const OUTER_VERSION = "extraction-job-selection.tiktok.v1";
export function parseTikTokExtractionSource(value: unknown): TikTokExtractionSource {
  const source = read.exact(value, "$.result.source", [
    "platform", "postId", "canonicalUrl", "contentType", "previewUrl", "observedAt",
  ]);
  const post = typeof source.canonicalUrl === "string" ? parseCanonicalTikTokPostUrl(source.canonicalUrl) : null;
  const observedAt = read.timestamp(source.observedAt, "$.result.source.observedAt");
  if (source.platform !== "TIKTOK" || post === null || post.postId !== source.postId
    || (source.contentType !== "PHOTO" && (source.contentType !== "VIDEO" || post.route !== "video"))
    || (source.previewUrl !== null && !isTikTokPreviewUrl(source.previewUrl))
    || observedAt < "1970-01-01T00:00:00Z" || observedAt.includes(".")) {
    throw new Error("Invalid TikTok extraction source");
  }
  return {
    platform: "TIKTOK",
    postId: post.postId,
    canonicalUrl: post.normalizedUrl,
    contentType: source.contentType,
    previewUrl: source.previewUrl,
    observedAt,
  };
}

export function parseTikTokExtractionSelection(value: unknown): TikTokExtractionSelection {
  mapCap(value, 262144);
  const wrapper = mapExact(value, ["schemaVersion", "profile", "dataEpoch", "job", "result"]);
  if (wrapper.schemaVersion !== OUTER_VERSION) throw new Error("Invalid TikTok selection version");
  const job = wrapper.job;
  const hybrid = typeof job === "object" && job !== null && "schemaVersion" in job
    && job.schemaVersion === "extraction-job.v3" ? parseHybridExtractionJob(job) : null;
  let neutralJob = job;
  if (hybrid !== null) {
    const { completion, ...fields } = hybrid;
    neutralJob = { ...fields, schemaVersion: "extraction-job.v2" };
  }
  const parsed = readNaverSelection({ ...wrapper, job: neutralJob }, {
    outerVersion: OUTER_VERSION,
    resultVersion: "extraction-job-result.tiktok.v1",
    source: parseTikTokExtractionSource,
  });
  return { ...parsed, schemaVersion: OUTER_VERSION, job: hybrid ?? parsed.job };
}
