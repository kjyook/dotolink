import { decodeExtractionJson } from "./strict-json";
import { readTikTokAdmissionCapability, TIKTOK_SOURCE_CONTRACT } from "./tiktok-capability";

export const SOCIAL_SOURCE_CONTRACT = "social-v2";

type Admission = "ENABLED" | "DISABLED";
export interface SourceCapabilities {
  readonly selector: typeof SOCIAL_SOURCE_CONTRACT | typeof TIKTOK_SOURCE_CONTRACT | null;
  readonly tiktokAdmission: Admission;
  readonly youtubeAdmission: Admission;
}

const UNAVAILABLE: SourceCapabilities = {
  selector: null,
  tiktokAdmission: "DISABLED",
  youtubeAdmission: "DISABLED",
};

function validAdmission(value: unknown): value is Admission {
  return value === "ENABLED" || value === "DISABLED";
}

export function decodeSocialSourceCapabilities(bytes: Uint8Array, echoedSelector: string | null): SourceCapabilities {
  try {
    const value = decodeExtractionJson(bytes, 1024, "Social source capabilities");
    if (typeof value !== "object" || value === null || Array.isArray(value)) return UNAVAILABLE;
    const body = value as Record<string, unknown>;
    if (echoedSelector === SOCIAL_SOURCE_CONTRACT) {
      if (Object.keys(body).length !== 3 || body.schemaVersion !== "extraction-source-capabilities.v2"
          || !validAdmission(body.tiktokAdmission) || !validAdmission(body.youtubeAdmission)) return UNAVAILABLE;
      return {
        selector: SOCIAL_SOURCE_CONTRACT,
        tiktokAdmission: body.tiktokAdmission,
        youtubeAdmission: body.youtubeAdmission,
      };
    }
    if ((echoedSelector === null || echoedSelector === TIKTOK_SOURCE_CONTRACT)
        && body.schemaVersion === "extraction-source-capabilities.v1"
        && Object.keys(body).length === 2 && validAdmission(body.tiktokAdmission)) {
      return {
        selector: TIKTOK_SOURCE_CONTRACT,
        tiktokAdmission: readTikTokAdmissionCapability(body),
        youtubeAdmission: "DISABLED",
      };
    }
    return UNAVAILABLE;
  } catch {
    return UNAVAILABLE;
  }
}
