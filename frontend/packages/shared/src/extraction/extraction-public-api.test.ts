import { describe, expect, it } from "vitest";

import * as shared from "../index";
import * as extraction from "./index";

/**
 * Guards both extraction public boundaries: the contract is re-exported from
 * the package root, while the extraction entry itself exposes no
 * edit/select/save/storage or manual-entry capability.
 */
describe("shared extraction public API", () => {
  it("re-exports the contract values and pure helpers from the package root", () => {
    expect(shared.EXTRACTION_PREVIEW_SCHEMA_VERSION).toBe("instagram-place-preview.v2");
    expect(shared.EXTRACTION_PROCESSING_POLICY).toBe("PUBLIC_URL_TRANSIENT_PREVIEW_V1");
    expect(shared.APIFY_ACTOR_ID).toBe("apify/instagram-scraper");
    expect(shared.APIFY_CAPTION_PROFILE_VERSION).toBe("apify-instagram-caption-v1");
    expect(shared.MAX_PLACE_CANDIDATES).toBe(10);
    expect(shared.CAPTION_MAX_BYTES).toBe(16384);
    expect(shared.parseExtractionPreviewRequest).toBeTypeOf("function");
    expect(shared.parseExtractionPreviewResponse).toBeTypeOf("function");
    expect(shared.parseExtractionProblemResponse).toBeTypeOf("function");
    expect(shared.projectPreviewResponse).toBeTypeOf("function");
    expect(shared.projectStageStatuses).toBeTypeOf("function");
    expect(shared.allowedPreviewActions).toBeTypeOf("function");
    expect(shared.beginPreviewRequest).toBeTypeOf("function");
    expect(shared.shouldCommitPreviewResult).toBeTypeOf("function");
    expect(shared.lowestOccurrenceStart).toBeTypeOf("function");
    expect(shared.isCanonicalInstagramPreviewUrl).toBeTypeOf("function");
  });

  it("offers no mutating capability exports", () => {
    const forbidden = /(edit|select|save|confirm|manual|restore|storage|persist)/i;
    for (const name of Object.keys(extraction)) {
      expect(name, name).not.toMatch(forbidden);
    }
    expect(shared.PREVIEW_ACTIONS).toHaveLength(5);
  });
});
