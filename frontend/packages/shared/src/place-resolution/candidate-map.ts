import { utf8ByteLength } from "../extraction/code-points";

/** This projection is the entire third-party display boundary, not a search DTO. */
export type CandidateMapMarker = { id: string; latitude: number; longitude: number };
export type CandidateMapEvent = {
  version: 1;
  type: "ready" | "failed" | "select";
  session: string;
  revision: number;
  markerId?: string;
};
export const CANDIDATE_MAP_MAX_BYTES = 4096;

export function projectCandidateMapMarkers(
  candidates: readonly { latitude: number; longitude: number }[],
): readonly CandidateMapMarker[] {
  if (candidates.length > 5) return [];
  return candidates.map((candidate, index) => ({
    id: `m${index}`, latitude: candidate.latitude, longitude: candidate.longitude,
  }));
}

export function candidateMapRender(
  session: string, revision: number, markers: readonly CandidateMapMarker[], selected: string | null,
): string {
  return JSON.stringify({ version: 1, type: "render", session, revision, markers, selected });
}

export function parseCandidateMapEvent(
  raw: unknown, session: string, revision: number, markerIds: readonly string[],
): CandidateMapEvent | null {
  if (typeof raw !== "string" || raw.length > CANDIDATE_MAP_MAX_BYTES ||
      utf8ByteLength(raw) > CANDIDATE_MAP_MAX_BYTES) return null;
  try {
    const v = JSON.parse(raw);
    if (!v || Array.isArray(v) || v.version !== 1 || v.session !== session ||
        !["ready", "failed", "select"].includes(v.type)) return null;
    const keys = v.type === "select"
      ? ["version", "type", "session", "revision", "markerId"]
      : ["version", "type", "session", "revision"];
    if (Object.keys(v).length !== keys.length || keys.some(key => !Object.hasOwn(v, key))) return null;
    if (v.type === "ready" ? v.revision !== 0 : v.revision !== revision) return null;
    if (v.type === "select" && !markerIds.includes(v.markerId)) return null;
    return v;
  } catch { return null; }
}
