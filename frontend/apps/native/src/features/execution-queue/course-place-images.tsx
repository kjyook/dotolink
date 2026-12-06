import { createContext, useContext, useRef, type ReactNode } from 'react';
import { StyleSheet, View } from 'react-native';
import { SavedPlaceImagesQuery } from '../auth';
import { ContentImage, ImageUnavailableIcon } from '../../components/ui/content-image';
import { CourseThumbnail } from './course-thumbnail';
import type { ComponentProps } from 'react';
import type { NativeCourseFlow } from './use-native-course-flow';

type Render = ComponentProps<typeof SavedPlaceImagesQuery>['children'];
type Photos = { images: Parameters<Render>[0]; failed: Parameters<Render>[1]; context: Parameters<Render>[2]; active: boolean };
const PhotoContext = createContext<Photos | null>(null);

/** The authenticated SUMMARY reader owns the current principal epoch; preference reads do not. */
export function CoursePlaceImages({ flow, cardIds, active = true, children }: {
  flow: NativeCourseFlow; cardIds: readonly string[]; active?: boolean; children: ReactNode;
}) {
  const current = active && flow.visible !== false && flow.available && flow.state.placeDetail === null;
  // Photos already loaded stay on screen instead of flashing placeholders: a covered page shows them without
  // requesting again, and a current page shows them until its reloaded set arrives. They reset when the owner changes.
  const retained = useRef<{ owner: number; images: Photos['images'] }>({ owner: flow.state.ownerGeneration, images: {} });
  if (retained.current.owner !== flow.state.ownerGeneration) retained.current = { owner: flow.state.ownerGeneration, images: {} };
  return <SavedPlaceImagesQuery cardIds={cardIds} generation={flow.state.ownerGeneration}
    active={current} projection="SUMMARY">
    {(images, failed, context) => {
      // Fresh results win; a photo already shown stays while a tab switch or page change reloads the set.
      if (current) retained.current.images = { ...retained.current.images, ...images };
      return <PhotoContext.Provider value={{ images: current ? { ...retained.current.images, ...images } : retained.current.images, failed, context, active: current }}>{children}</PhotoContext.Provider>;
    }}
  </SavedPlaceImagesQuery>;
}

export function CoursePlacePhoto({ cardId, fallbackUri, removed = false, size = 44 }: {
  cardId: string; fallbackUri: string | null; removed?: boolean; size?: number;
}) {
  const photos = useContext(PhotoContext), active = photos?.active === true && !removed;
  if (removed) return <CourseThumbnail url={null} removed size={size} />;
  const image = active ? photos.images[cardId]?.images[0] : undefined;
  const pending = active && photos?.context?.loadingCardIds?.includes(cardId) === true;
  const fallbackAllowed = active && photos?.context?.fallbackCardIds?.includes(cardId) === true;
  // A compact thumbnail has no room for the full-size reader's retry caption.
  if (!image && !pending && !fallbackAllowed) return <View testID="course-photo-unavailable" style={[styles.image, styles.unavailable, { width: size, height: size }]}><ImageUnavailableIcon size={24} /></View>;
  return <ContentImage uri={image?.url ?? null} fallbackUri={removed ? null : fallbackUri}
    active={active} pending={pending}
    fallbackAllowed={fallbackAllowed}
    fallbackMode="on-error" revision={photos?.context?.revisionByCardId[cardId]} accessible={false}
    style={[styles.image, { width: size, height: size }]}
    onError={() => { if (active && image) photos.failed?.(cardId, image.id); }} />;
}
const styles = StyleSheet.create({ image: { borderRadius: 12 }, unavailable: { alignItems: 'center', justifyContent: 'center' } });

/**
 * First photo among [cardId, source preview] entries, in order: the saved-place photo when loaded, else the preview.
 * Outside a CoursePlaceImages scope only previews apply.
 */
export function useCoursePhotoUrl(entries: readonly (readonly [cardId: string, fallback: string | null])[]): string | null {
  const photos = useContext(PhotoContext);
  for (const [id, fallback] of entries) {
    const url = photos?.images[id]?.images[0]?.url ?? fallback;
    if (url) return url;
  }
  return null;
}

export function CourseStopThumbnail({ cardId, fallbackUri, removed = false, size = 44 }: {
  cardId: string; fallbackUri: string | null; removed?: boolean; size?: number;
}) {
  const url = useCoursePhotoUrl(removed ? [] : [[cardId, fallbackUri]]);
  const pending = useCoursePhotosPending(removed || url !== null ? [] : [cardId]);
  return <CourseThumbnail url={url} removed={removed} pending={pending} size={size} />;
}

/**
 * True while any of these cards still waits for its saved-place photo. A covered page cannot look photos up,
 * so a card it never loaded keeps the skeleton rather than flashing the acorn until the page is current again.
 */
export function useCoursePhotosPending(cardIds: readonly string[]): boolean {
  const photos = useContext(PhotoContext);
  if (!photos) return false;
  if (!photos.active) return cardIds.length > 0 && cardIds.every(id => photos.images[id] === undefined);
  const loading = photos.context?.loadingCardIds;
  return loading !== undefined && cardIds.some(id => loading.includes(id));
}
