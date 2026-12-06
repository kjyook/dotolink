/** Additive, public iOS policy contract. No platform, network or persistence dependency. */
export const IOS_APP_STORE_URL =
  "https://apps.apple.com/app/id6819843090" as const;
export const IOS_RELEASE_POLICY_PATH =
  "/api/v1/client-release-policy/ios" as const;
export interface ClientReleasePolicy {
  readonly schemaVersion: 1;
  readonly platform: "IOS";
  readonly enabled: boolean;
  readonly revision: number;
  readonly minimumSupportedVersion: string;
  readonly recommendedVersion: string;
  readonly storeUrl: typeof IOS_APP_STORE_URL;
}
export type ClientReleaseDecision = "allowed" | "recommended" | "required";
const maximum = 2147483647;
export function parseReleaseVersion(value: unknown): readonly number[] | null {
  if (
    typeof value !== "string" ||
    value.length > 32 ||
    value.trim() !== value ||
    !/^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$/.test(value)
  )
    return null;
  const parts = value.split(".").map(Number);
  return parts.every((part) => Number.isInteger(part) && part <= maximum)
    ? parts
    : null;
}
export function compareReleaseVersions(left: string, right: string): number {
  const a = parseReleaseVersion(left),
    b = parseReleaseVersion(right);
  if (!a || !b) throw new Error("invalid_version");
  for (let index = 0; index < 3; index++) {
    if (a[index] !== b[index]) return a[index]! < b[index]! ? -1 : 1;
  }
  return 0;
}
export function parseClientReleasePolicy(
  value: unknown,
): ClientReleasePolicy | null {
  if (typeof value !== "object" || value === null || Array.isArray(value))
    return null;
  const p = value as Record<string, unknown>;
  if (
    p.schemaVersion !== 1 ||
    p.platform !== "IOS" ||
    typeof p.enabled !== "boolean" ||
    typeof p.revision !== "number" ||
    !Number.isInteger(p.revision) ||
    p.revision < 0 ||
    p.revision > maximum ||
    (p.enabled && p.revision === 0) ||
    !parseReleaseVersion(p.minimumSupportedVersion) ||
    !parseReleaseVersion(p.recommendedVersion) ||
    p.storeUrl !== IOS_APP_STORE_URL
  )
    return null;
  const minimumSupportedVersion = p.minimumSupportedVersion as string;
  const recommendedVersion = p.recommendedVersion as string;
  if (compareReleaseVersions(minimumSupportedVersion, recommendedVersion) > 0)
    return null;
  // Project only known fields: extension fields and JSON ordering cannot cause revision conflicts.
  return Object.freeze({
    schemaVersion: 1,
    platform: "IOS",
    enabled: p.enabled,
    revision: p.revision,
    minimumSupportedVersion,
    recommendedVersion,
    storeUrl: IOS_APP_STORE_URL,
  });
}
export function decideClientRelease(
  policy: ClientReleasePolicy,
  installed: unknown,
): ClientReleaseDecision {
  if (!policy.enabled || !parseReleaseVersion(installed)) return "allowed";
  const version = installed as string;
  if (compareReleaseVersions(version, policy.minimumSupportedVersion) < 0)
    return "required";
  return compareReleaseVersions(version, policy.recommendedVersion) < 0
    ? "recommended"
    : "allowed";
}
