import {
  PLACE_IMAGES_PATH,
  PLACE_IMAGES_SCHEMA,
  type PlaceImagesStatus,
} from '@pinpop/shared/place-images';
// Synthetic non-user values. No provider, credential or production response is captured here.
export const imageTestOrigin = 'https://images.pinpop.test';
export const imageTestApiOrigin = 'https://api.pinpop.test';
export const imageTestId = (index: number) =>
  `30000000-0000-4000-8000-${String(index).padStart(12, '0')}`;
export const imageTestPhotos = (count = 3) =>
  Array.from({ length: count }, (_, index) => ({
    id: imageTestId(1000 + index),
    url: `${imageTestOrigin}/place-images/v1/${imageTestId(1000 + index)}.webp`,
    width: 480,
    height: 360,
    order: index + 1,
    label: `장소 사진 ${index + 1}`,
  }));
export const imageTestValue = (
  ids = [imageTestId(1)],
  status: PlaceImagesStatus = 'READY',
  count = 3,
) => ({
  schemaVersion: PLACE_IMAGES_SCHEMA,
  items: ids.map((cardId) => ({ cardId, status, images: imageTestPhotos(count) })),
});
export function imageTestResponse(
  value: unknown = imageTestValue(),
  status = 200,
  contentType = status === 200 ? 'application/json' : 'application/problem+json',
) {
  const response = new Response(JSON.stringify(value), {
    status,
    headers: { 'Content-Type': contentType, 'Cache-Control': 'no-store' },
  });
  Object.defineProperty(response, 'url', {
    configurable: true,
    value: imageTestApiOrigin + PLACE_IMAGES_PATH,
  });
  return response;
}
export const imageTestAuthProblem = (
  code = 'AUTH_ACCESS_EXPIRED',
  status = 401,
  retryable = true,
) => ({
  type: 'https://pinpop.example/problems/auth',
  title: 'Authentication request failed',
  code,
  status,
  retryable,
});
