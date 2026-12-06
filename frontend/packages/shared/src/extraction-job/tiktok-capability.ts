import { decodeExtractionJson } from "./strict-json";

export const TIKTOK_SOURCE_CONTRACT = "tiktok-v1";
export const TIKTOK_SOURCE_CONTRACT_HEADER = "X-PinPop-Source-Contract";

export function readTikTokAdmissionCapability(body: unknown): "ENABLED" | "DISABLED" {
  if (typeof body !== "object" || body === null || Array.isArray(body)) return "DISABLED";
  const fields = Object.keys(body);
  if (fields.length !== 2 || !fields.includes("schemaVersion") || !fields.includes("tiktokAdmission")) {
    return "DISABLED";
  }
  const capability = body as Record<string, unknown>;
  return capability.schemaVersion === "extraction-source-capabilities.v1" && capability.tiktokAdmission === "ENABLED"
    ? "ENABLED"
    : "DISABLED";
}

export function decodeTikTokAdmissionCapability(bytes: Uint8Array): "ENABLED" | "DISABLED" {
  try {
    return readTikTokAdmissionCapability(decodeExtractionJson(bytes, 1024, "TikTok admission capability"));
  } catch {
    return "DISABLED";
  }
}
