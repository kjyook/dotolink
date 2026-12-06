export const PLACE_IMAGES_PATH = "/api/v2/saved-place-card-images/query" as const;
export const PLACE_IMAGES_SCHEMA = "pinpop-place-images.v1" as const;
export const PLACE_IMAGES_MAX_CARDS = 50;
export const PLACE_IMAGES_MAX_BYTES = { request: 4096, response: 131072, problem: 4096 } as const;
export type PlaceImagesStatus = "NOT_COLLECTED" | "READY" | "EMPTY" | "FAILED" | "SKIPPED" | "PENDING";
export type PlaceImage = Readonly<{ id: string; url: string; width: number; height: number; order: number; label: string }>;
export type PlaceImagesItem = Readonly<{ cardId: string; status: PlaceImagesStatus; images: readonly PlaceImage[] }>;
export type PlaceImagesResponse = Readonly<{ schemaVersion: typeof PLACE_IMAGES_SCHEMA; items: readonly PlaceImagesItem[] }>;
export type PlaceImagesProblemCode = "PLACE_IMAGES_QUERY_INVALID" | "PLACE_IMAGES_REQUEST_TOO_LARGE"
  | "PLACE_IMAGES_UNSUPPORTED_MEDIA_TYPE" | "PLACE_IMAGES_NOT_FOUND" | "PLACE_IMAGES_UNAVAILABLE";
export type PlaceImagesProblem = Readonly<{ type: "https://pinpop.example/problems/place-images"; title: "Place image query failed";
  status: number; code: PlaceImagesProblemCode; retryable: boolean }>;
