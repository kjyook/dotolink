import { isYoutubePreviewUrl, parseCanonicalYoutubeVideoUrl } from "../extraction/youtube-url";
import { parseHybridExtractionJob, type HybridExtractionJob } from "./completion";
import type { NeutralExtractionJob } from "./neutral";
import { readNaverSelection, type NeutralExtractionSelection } from "./neutral-selection";
import { extractionFieldReaders as read } from "./parse";
import { mapCap, mapExact } from "../map-place-search/wire";
import { isWellFormedUnicode, utf8ByteLength } from "../extraction/code-points";

export interface YoutubeExtractionSource {
  readonly platform: "YOUTUBE";
  readonly videoId: string;
  readonly canonicalUrl: string;
  readonly contentType: "VIDEO";
  readonly title: string | null;
  readonly previewUrl: string | null;
}

const SELECTION_VERSION = "extraction-job-selection.youtube.v1";

export interface YoutubeExtractionSelection extends Omit<NeutralExtractionSelection, "schemaVersion" | "source" | "job"> {
  readonly schemaVersion: typeof SELECTION_VERSION;
  readonly source: YoutubeExtractionSource;
  readonly job: NeutralExtractionJob | HybridExtractionJob;
}

export function parseYoutubeExtractionSource(value: unknown): YoutubeExtractionSource {
  const source = read.exact(value, "$.result.source", [
    "platform", "videoId", "canonicalUrl", "contentType", "title", "previewUrl",
  ]);
  const video = typeof source.canonicalUrl === "string" ? parseCanonicalYoutubeVideoUrl(source.canonicalUrl) : null;
  if (source.platform !== "YOUTUBE" || video === null || source.videoId !== video.videoId
      || source.contentType !== "VIDEO"
      || (source.title !== null && (typeof source.title !== "string" || !source.title.trim()
        || !isWellFormedUnicode(source.title) || utf8ByteLength(source.title) > 512))
      || (source.previewUrl !== null && !isYoutubePreviewUrl(source.previewUrl, video.videoId))) {
    throw new Error("Invalid YouTube extraction source");
  }
  return { platform: "YOUTUBE", ...video, contentType: "VIDEO", title: source.title, previewUrl: source.previewUrl };
}

export function parseYoutubeExtractionSelection(value: unknown): YoutubeExtractionSelection {
  mapCap(value, 262144);
  const wrapper = mapExact(value, ["schemaVersion", "profile", "dataEpoch", "job", "result"]);
  if (wrapper.schemaVersion !== SELECTION_VERSION) throw new Error("Invalid YouTube selection version");
  const job = wrapper.job;
  const hybrid = typeof job === "object" && job !== null && "schemaVersion" in job
    && job.schemaVersion === "extraction-job.v3" ? parseHybridExtractionJob(job) : null;
  let neutralJob = job;
  if (hybrid !== null) {
    const { completion, ...fields } = hybrid;
    neutralJob = { ...fields, schemaVersion: "extraction-job.v2" };
  }
  const parsed = readNaverSelection({ ...wrapper, job: neutralJob }, {
    outerVersion: SELECTION_VERSION,
    resultVersion: "extraction-job-result.youtube.v1",
    source: parseYoutubeExtractionSource,
  });
  return { ...parsed, schemaVersion: SELECTION_VERSION, job: hybrid ?? parsed.job };
}
