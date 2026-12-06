// Test/authoring only: transcribes the approved finite launch; not a runtime catalog.
export interface LaunchFixture {
  catalogVersion: string;
  specRef: string;
  bodies: string[];
  outfits: (string | null)[];
  /** Display names of the outfits a launch adds, in catalog order. */
  outfitNames?: Record<string, string>;
  furniture: { id: string; slot: string }[];
  themes: string[];
  retiredItemIds: string[];
  expectedAvatarCount: number;
}
export function* enumerateExpectedAvatars(f: LaunchFixture) {
  for (const bodyId of f.bodies)
    for (const outfitId of f.outfits) yield { bodyId, outfitId };
}
