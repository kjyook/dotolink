import { isWellFormedUnicode, utf8ByteLength } from "../extraction/code-points";
import { requireUniqueJsonMembers } from "../extraction-job/strict-json";

export type LocationMapPoint = Readonly<{ longitude: number; latitude: number }>;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
function point(value: unknown): value is LocationMapPoint {
  if (!value || typeof value !== "object" || Array.isArray(value)) return false;
  const v = value as Record<string, unknown>;
  return Object.keys(v).length === 2 && typeof v.longitude === "number" && typeof v.latitude === "number"
    && Number.isFinite(v.longitude) && Number.isFinite(v.latitude) && Math.abs(v.longitude) <= 180 && Math.abs(v.latitude) <= 90;
}
/** A display center is never confirmation of a place or location. */
export function locationMapCommand(sessionId: string, revision: number, center: LocationMapPoint | null): string {
  if (!UUID.test(sessionId) || !Number.isSafeInteger(revision) || revision < 0 || center !== null && !point(center))
    throw new Error("Invalid location map command");
  return JSON.stringify({ schemaVersion: 2, sessionId, revision, mode: "PICK_LOCATION", center });
}
export function parseLocationMapEvent(raw: unknown, sessionId: string, revision: number): LocationMapPoint | null {
  if (typeof raw !== "string" || raw.length > 4096 || utf8ByteLength(raw) > 4096 || !isWellFormedUnicode(raw)) return null;
  try {
    const value: unknown = JSON.parse(raw);
    requireUniqueJsonMembers(raw, "Location map event");
    if (!value || typeof value !== "object" || Array.isArray(value)) return null;
    const v = value as Record<string, unknown>;
    const keys = ["schemaVersion", "sessionId", "revision", "type", "longitude", "latitude"];
    if (Object.keys(v).length !== keys.length || keys.some(k => !Object.hasOwn(v, k))
      || v.schemaVersion !== 2 || v.sessionId !== sessionId || v.revision !== revision || v.type !== "LOCATION_SELECTED") return null;
    const candidate = { longitude: v.longitude, latitude: v.latitude };
    return point(candidate) ? candidate : null;
  } catch { return null; }
}
