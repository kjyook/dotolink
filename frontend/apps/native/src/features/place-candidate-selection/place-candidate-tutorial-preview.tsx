import { useState } from 'react';
import { Image, Pressable, ScrollView, StyleSheet, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { nativePlaceCandidateTokens } from '@pinpop/design-system/native';
import { Surface, Text } from '../../components/ui';
import { PillAction } from '../../components/ui/pill-action';
import { ImageScrim } from '../../components/ui/image-scrim';
import eucalyptusTableThumbnail from './tutorial/assets/eucalyptus-table.jpg';
import greenBreadThumbnail from './tutorial/assets/green-bread-workshop.jpg';
import gardenCafeThumbnail from './tutorial/assets/seongsu-garden-cafe.jpg';
import type { TutorialSavedLinkPlace } from './tutorial/saved-link-preview';
import { PlaceCandidateReadOnlyCard } from './place-candidate-selection-screen';
// The same repository-owned source photo as Tutorial A, composed by the app as a fixture.
import tutorialPoster from './tutorial/assets/tutorial-source-hero.png';
import { translateText } from '../../components/ui/localization';

export interface PlaceCandidateTutorialFixture {
  readonly places: readonly TutorialSavedLinkPlace[];
  readonly source: 'repository-owned-tutorial-source';
}

const TUTORIAL_SOURCE_POST_TITLE = '성수의 느린 오후';

export const PLACE_CANDIDATE_TUTORIAL_FIXTURE: PlaceCandidateTutorialFixture = {
  places: [
    {
      address: '서울 성동구 연무장길 18',
      category: '카페',
      collection: '가보고 싶은 곳',
      imageSource: gardenCafeThumbnail,
      memo: '햇살 좋은 오후에 들르기',
      name: '느린 오후 카페',
      postTitle: TUTORIAL_SOURCE_POST_TITLE,
    },
    {
      address: '서울 성동구 성수이로 24',
      category: '베이커리',
      collection: '주말 브런치',
      imageSource: greenBreadThumbnail,
      memo: '오전 식빵 나오는 시간 확인',
      name: '그린 브레드 작업실',
      postTitle: TUTORIAL_SOURCE_POST_TITLE,
    },
    {
      address: '서울 성동구 서울숲길 11',
      category: '레스토랑',
      collection: '저녁 약속',
      imageSource: eucalyptusTableThumbnail,
      memo: '창가 좌석을 미리 예약하기',
      name: '유칼 테이블',
      postTitle: TUTORIAL_SOURCE_POST_TITLE,
    },
  ],
  source: 'repository-owned-tutorial-source',
};

export interface PlaceCandidateTutorialPreviewProps {
  readonly onTutorialShare: () => void;
}

/** Memory-only rehearsal over read-only cards: no production selection, provider links, or save. */
export function PlaceCandidateTutorialPreview({
  onTutorialShare,
}: PlaceCandidateTutorialPreviewProps) {
  const insets = useSafeAreaInsets();
  const places = PLACE_CANDIDATE_TUTORIAL_FIXTURE.places;
  const [selectedPlaces, setSelectedPlaces] = useState<readonly boolean[]>(() =>
    places.map((_, index) => index === 0),
  );
  const selectedCount = selectedPlaces.filter(Boolean).length;
  return (
    <Surface
      accessibilityLabel={translateText('DotoLink 정보 추출 연습 미리보기')}
      style={styles.root}
      testID="place-candidate-tutorial-preview"
      variant="canvas"
    >
      <ScrollView
        contentContainerStyle={styles.content}
        horizontal={false}
        directionalLockEnabled
        alwaysBounceHorizontal={false}
        showsVerticalScrollIndicator={false}
      >
        <View
          style={styles.hero}
          accessibilityRole="image"
          accessibilityLabel={translateText('연습용 릴스: 성수에서 찾은 카페와 맛집 3곳')}
        >
          <View style={StyleSheet.absoluteFill}>
            <Image
              cssInterop={false}
              source={tutorialPoster}
              resizeMode="cover"
              style={styles.heroPhoto}
            />
          </View>
          <ImageScrim />
          <Text style={styles.source}>▶ 인스타 릴스</Text>
          <Text style={styles.heroTitle}>{'성수에서 찾은\n카페와 맛집 3곳'}</Text>
        </View>
        <View style={styles.tags}>
          {['성수', '카페 · 맛집'].map((tag) => (
            <View style={styles.tag} key={tag}>
              <Text style={styles.tagText}>{tag}</Text>
            </View>
          ))}
        </View>
        <View style={styles.list}>
          <View style={styles.listHeader}>
            <Text style={styles.listTitle}>추출된 장소</Text>
            <Text style={styles.count}>3</Text>
            <Text style={styles.selection}>{selectedCount}곳 선택</Text>
          </View>
          {places.map((place, index) => (
            <Pressable
              key={place.name}
              cssInterop={false}
              accessible
              accessibilityRole="checkbox"
              accessibilityLabel={`${translateText(place.name)}, ${translateText(place.address)}. ${translateText('연습용 예시')}`}
              accessibilityHint={translateText('이 장소의 연습용 선택을 바꿉니다. 실제 장소는 저장되지 않습니다.')}
              accessibilityState={{ checked: selectedPlaces[index] }}
              onPress={() =>
                setSelectedPlaces((current) =>
                  current.map((selected, placeIndex) =>
                    placeIndex === index ? !selected : selected,
                  ),
                )
              }
            >
              <View
                accessibilityElementsHidden
                importantForAccessibility="no-hide-descendants"
                pointerEvents="none"
              >
                <PlaceCandidateReadOnlyCard
                  place={{ name: place.name, address: place.address, category: 'CAFE' }}
                  presentation="tutorial-candidate"
                  selected={selectedPlaces[index]}
                />
              </View>
            </Pressable>
          ))}
        </View>
      </ScrollView>
      <View style={[styles.footer, { paddingBottom: Math.max(insets.bottom - 11, 23) }]}>
        <PillAction
          accessibilityHint={translateText('실제 저장 없이 공유 연습 완료 화면으로 이동합니다.')}
          accessibilityLabel={translateText('공유 연습 완료하기')}
          label="선택하고 연습 완료"
          disabled={selectedCount === 0}
          onPress={() => {
            if (selectedCount > 0) onTutorialShare();
          }}
          testID="place-candidate-tutorial-share-action"
        />
        <Text style={styles.caption}>연습용 예시예요. 실제 장소는 저장되지 않아요.</Text>
      </View>
    </Surface>
  );
}
const styles = StyleSheet.create({
  root: { backgroundColor: nativePlaceCandidateTokens.page, flex: 1 },
  content: { paddingHorizontal: 16, paddingBottom: 16, gap: 20 },
  hero: {
    height: 184,
    borderRadius: 20,
    overflow: 'hidden',
    padding: 16,
    justifyContent: 'space-between',
  },
  // The absolute, unpadded parent fills the hero's padding box on iOS.
  heroPhoto: { width: '100%', height: '100%' },
  source: { color: 'white', fontSize: 12, lineHeight: 18 },
  heroTitle: { color: 'white', fontSize: 17, fontWeight: '700', lineHeight: 24 },
  tags: { flexDirection: 'row', gap: 8, flexWrap: 'wrap' },
  tag: {
    backgroundColor: nativePlaceCandidateTokens.borderSubtle,
    borderRadius: 999,
    paddingHorizontal: 12,
    paddingVertical: 6,
  },
  tagText: {
    color: nativePlaceCandidateTokens.textSecondary,
    fontSize: 12,
    lineHeight: 17,
    fontWeight: '700',
  },
  list: { gap: 12, marginTop: 1 },
  listHeader: { flexDirection: 'row', alignItems: 'flex-start', gap: 12, flexWrap: 'wrap' },
  listTitle: {
    color: nativePlaceCandidateTokens.textPrimary,
    fontSize: 18,
    lineHeight: 26,
    fontWeight: '700',
  },
  count: {
    color: nativePlaceCandidateTokens.brand,
    fontSize: 14,
    lineHeight: 20,
    fontWeight: '700',
  },
  selection: { color: nativePlaceCandidateTokens.textSecondary, fontSize: 12, lineHeight: 17 },
  footer: {
    backgroundColor: nativePlaceCandidateTokens.page,
    paddingHorizontal: 16,
    paddingTop: 16,
    gap: 8,
  },
  caption: {
    color: nativePlaceCandidateTokens.textSecondary,
    fontSize: 12,
    lineHeight: 17,
    textAlign: 'center',
  },
});
