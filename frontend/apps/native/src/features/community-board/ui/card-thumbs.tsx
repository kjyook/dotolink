import { createContext, useContext, type ComponentProps, type ReactNode } from 'react';
import { StyleSheet, View, type StyleProp, type ViewStyle } from 'react-native';
import { SavedPlaceImagesQuery } from '../../auth';
import { ContentImage } from '../../../components/ui/content-image';
import { B } from './theme';

type Render = ComponentProps<typeof SavedPlaceImagesQuery>['children'];
type Photos = { images: Parameters<Render>[0]; failed: Parameters<Render>[1]; context: Parameters<Render>[2] };
const PhotoContext = createContext<Photos | null>(null);

/**
 * The viewer's own saved-card photos (attach sheet, composer, share sheet) through the existing authenticated summary
 * reader, scoped to the owner epoch. Other members' places use the post image route instead.
 */
export function CardThumbs({ cardIds, epoch, active = true, children }: {
  cardIds: readonly string[]; epoch: number; active?: boolean; children: ReactNode;
}) {
  return (
    <SavedPlaceImagesQuery cardIds={cardIds} generation={epoch} active={active && cardIds.length > 0} projection="SUMMARY">
      {(images, failed, context) => <PhotoContext.Provider value={{ images, failed, context }}>{children}</PhotoContext.Provider>}
    </SavedPlaceImagesQuery>
  );
}

export function CardThumb({ cardId, style, muted }: { cardId: string | null; style: StyleProp<ViewStyle>; muted?: boolean }) {
  const photos = useContext(PhotoContext);
  const image = cardId && !muted ? photos?.images[cardId]?.images[0] : undefined;
  const pending = !!cardId && photos?.context?.loadingCardIds?.includes(cardId) === true;
  if (!image) return <View style={[styles.empty, style]} accessible={false} />;
  return (
    <ContentImage uri={image.url} active pending={pending} fallbackAllowed={false} fallbackMode="on-error" accessible={false}
      revision={cardId ? photos?.context?.revisionByCardId[cardId] : undefined} style={[styles.empty, style]}
      onError={() => { if (cardId) photos?.failed?.(cardId, image.id); }} />
  );
}

const styles = StyleSheet.create({ empty: { backgroundColor: B.empty, overflow: 'hidden' } });
