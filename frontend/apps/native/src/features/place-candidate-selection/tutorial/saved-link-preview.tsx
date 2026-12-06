import { Image, StyleSheet, View, type ImageSourcePropType } from 'react-native';
import { nativeLightTokens } from '@pinpop/design-system/native';

import { Text } from '../../../components/ui';
import { translateText } from '../../../components/ui/localization';

export interface TutorialSavedLinkPlace {
  readonly address: string;
  readonly category: string;
  readonly collection: string;
  readonly imageSource: ImageSourcePropType;
  readonly memo: string;
  readonly name: string;
  readonly postTitle: string;
}

const styles = StyleSheet.create({
  card: {
    backgroundColor: 'rgb(255, 255, 255)',
    borderRadius: 24,
    overflow: 'hidden',
    shadowColor: 'rgb(0, 0, 0)',
    shadowOffset: { height: 8, width: 0 },
    shadowOpacity: 0.1,
    shadowRadius: 18,
  },
  cardBody: {
    gap: 2,
    paddingBottom: 18,
    paddingHorizontal: 20,
    paddingTop: 18,
  },
  cardTitle: {
    color: 'rgb(23, 23, 25)',
    fontSize: 22,
    fontWeight: '700',
    letterSpacing: -0.35,
    lineHeight: 29,
  },
  detailCopy: {
    flex: 1,
    gap: 1,
  },
  detailIcon: {
    alignItems: 'center',
    backgroundColor: 'rgb(232, 248, 244)',
    borderRadius: 11,
    height: 36,
    justifyContent: 'center',
    width: 36,
  },
  detailIconText: {
    color: 'rgb(42, 156, 139)',
    fontSize: 16,
    fontWeight: '800',
    lineHeight: 20,
  },
  detailLabel: {
    color: 'rgb(139, 140, 144)',
    fontSize: 11,
    lineHeight: 15,
  },
  detailRow: {
    alignItems: 'center',
    flexDirection: 'row',
    gap: 12,
    minHeight: 52,
    paddingVertical: 4,
  },
  detailValue: {
    color: 'rgb(42, 43, 46)',
    fontSize: 14,
    fontWeight: '700',
    lineHeight: 20,
  },
  divider: {
    backgroundColor: 'rgb(236, 236, 234)',
    height: 1,
    marginBottom: 6,
    marginTop: 14,
  },
  hero: {
    backgroundColor: 'rgb(20, 20, 21)',
    height: 214,
    position: 'relative',
  },
  heroImage: {
    height: '100%',
    width: '100%',
  },
  heroScrim: {
    backgroundColor: 'rgba(0, 0, 0, 0.16)',
    bottom: 0,
    left: 0,
    position: 'absolute',
    right: 0,
    top: 0,
  },
  indexChip: {
    alignItems: 'center',
    backgroundColor: 'rgba(15, 15, 18, 0.72)',
    borderRadius: nativeLightTokens.radius.full,
    justifyContent: 'center',
    minHeight: 30,
    minWidth: 50,
    paddingHorizontal: 10,
    paddingVertical: 6,
    position: 'absolute',
    right: 14,
    top: 14,
  },
  indexText: {
    color: 'rgb(255, 255, 255)',
    fontSize: 11,
    fontWeight: '700',
    lineHeight: 14,
  },
  meta: {
    color: 'rgb(118, 119, 124)',
    fontSize: 12,
    lineHeight: 17,
    marginTop: 2,
  },
  sourceChip: {
    alignItems: 'center',
    backgroundColor: 'rgba(15, 15, 18, 0.74)',
    borderRadius: nativeLightTokens.radius.full,
    bottom: 14,
    flexDirection: 'row',
    gap: 7,
    left: 16,
    minHeight: 32,
    paddingHorizontal: 10,
    paddingVertical: 5,
    position: 'absolute',
  },
  sourceMark: {
    alignItems: 'center',
    backgroundColor: 'rgb(209, 48, 119)',
    borderRadius: 7,
    height: 20,
    justifyContent: 'center',
    width: 20,
  },
  sourceMarkText: {
    color: 'rgb(255, 255, 255)',
    fontSize: 13,
    fontWeight: '800',
    lineHeight: 16,
  },
  sourceText: {
    color: 'rgb(255, 255, 255)',
    fontSize: 11,
    fontWeight: '700',
    lineHeight: 15,
  },
});

function SavedLinkDetailRow({
  glyph,
  label,
  value,
}: {
  readonly glyph: string;
  readonly label: string;
  readonly value: string;
}) {
  return (
    <View style={styles.detailRow}>
      <View accessibilityElementsHidden style={styles.detailIcon}>
        <Text style={styles.detailIconText}>{glyph}</Text>
      </View>
      <View style={styles.detailCopy}>
        <Text style={styles.detailLabel}>{label}</Text>
        <Text style={styles.detailValue}>{value}</Text>
      </View>
    </View>
  );
}

export interface SavedLinkPreviewProps {
  readonly index: number;
  readonly place: TutorialSavedLinkPlace;
  readonly total: number;
  readonly width: number;
}

/** Figma `Saved Link Preview`, projected as one inert tutorial place result. */
export function SavedLinkPreview({ index, place, total, width }: SavedLinkPreviewProps) {
  return (
    <View
      accessible
      accessibilityLabel={translateText(`${total}개 중 ${index + 1}번째 장소. Instagram 연습용 콘텐츠, ${place.postTitle}. 장소 ${place.name}, ${place.address}. 메모 ${place.memo}. 컬렉션 ${place.collection}.`)}
      style={[styles.card, { width }]}
      testID={`saved-link-preview-${index + 1}`}
    >
      <View style={styles.hero}>
        <Image resizeMode="cover" source={place.imageSource} style={styles.heroImage} />
        <View accessibilityElementsHidden style={styles.heroScrim} />
        <View style={styles.indexChip}>
          <Text style={styles.indexText}>
            {index + 1} / {total}
          </Text>
        </View>
        <View style={styles.sourceChip}>
          <View accessibilityElementsHidden style={styles.sourceMark}>
            <Text style={styles.sourceMarkText}>◎</Text>
          </View>
          <Text style={styles.sourceText}>Instagram · 연습용</Text>
        </View>
      </View>
      <View style={styles.cardBody}>
        <Text style={styles.cardTitle}>{place.postTitle}</Text>
        <Text style={styles.meta}>instagram.com · 연습용 콘텐츠</Text>
        <View accessibilityElementsHidden style={styles.divider} />
        <SavedLinkDetailRow glyph="⌖" label="장소" value={place.name} />
        <SavedLinkDetailRow glyph="✎" label="메모" value={place.memo} />
        <SavedLinkDetailRow glyph="♡" label="컬렉션" value={place.collection} />
      </View>
    </View>
  );
}
