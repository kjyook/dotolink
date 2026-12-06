import type {
  PlaceCandidateResolutionResponseV3,
  SourcePresentationViewModel,
} from "./v3-types";

/** UI-neutral projection. Rendering, labels and endpoint switching remain client-owned. */
export function projectSourcePresentationV3(
  response: Pick<PlaceCandidateResolutionResponseV3, "sourcePresentation">,
): SourcePresentationViewModel {
  return {
    title: response.sourcePresentation?.title ?? null,
    tags: response.sourcePresentation?.tags ?? [],
  };
}
