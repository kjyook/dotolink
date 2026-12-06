/** Test-only device entry. Never imported by a production entry point.
 * The caller supplies a bundled synthetic WebP URI after wire/parser tests;
 * this transport substitution does not widen the production HTTPS origin contract.
 */
import { useState } from 'react';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { Pressable, Text, View } from 'react-native';
import {
  completeSavedPlaceCardDetail,
  createSavedPlaceCardDetailClientState,
  createSavedPlaceCardDetailR26Fixtures,
  startSavedPlaceCardDetail,
} from '@pinpop/shared/saved-place-card-detail-client';
import { imageTestPhotos } from '../auth/place-images-test-fixtures';
import { SavedPlaceCardDetailScreen } from './saved-place-card-detail-screen';
import { projectNativeDetailPresentation } from './native-detail-presentation';

const response = createSavedPlaceCardDetailR26Fixtures().maximumKakao.response;
const started = startSavedPlaceCardDetail(createSavedPlaceCardDetailClientState(7), {
  cardId: response.card.id,
  principalEpoch: 7,
});
const state = completeSavedPlaceCardDetail(started.state, {
  fence: started.state.activeRequest!.fence,
  result: { kind: 'DETAIL_RESPONSE', response },
  completedAtEpochMs: Date.parse('2026-10-13T00:00:00Z'),
  presentation: { reduceMotion: true },
}).state;
const noop = () => undefined;
export function PlaceImagesDeviceFixture({ imageUri }: { readonly imageUri: string }) {
  const insets = useSafeAreaInsets();
  const [selection, setSelection] = useState<number | null>(null);
  const [notice, setNotice] = useState('사진 확인 준비');
  if (selection === null)
    return (
      <View style={{ flex: 1, padding: 30, paddingTop: 80, gap: 16, backgroundColor: '#fff' }}>
        <Text style={{ fontSize: 22, color: '#111' }}>장소 사진 기기 검증</Text>
        <Text accessibilityLiveRegion="polite" style={{ fontSize: 16, color: '#111' }}>
          {notice}
        </Text>
        {[0, 1, 2, 3, 4].map((count) => (
          <Pressable
            key={count}
            accessibilityRole="button"
            accessibilityLabel={count === 4 ? '사진 로딩 실패' : `사진 ${count}장`}
            onPress={() => setSelection(count)}
            style={{ minHeight: 48, padding: 12, backgroundColor: '#e7f4ed' }}
          >
            <Text style={{ fontSize: 18, color: '#123' }}>
              {count === 4 ? '사진 로딩 실패' : `사진 ${count}장`}
            </Text>
          </Pressable>
        ))}
      </View>
    );
  const images = imageTestPhotos(selection === 4 ? 1 : selection).map((image) => ({
    ...image,
    url: selection === 4 ? 'data:image/webp;base64,AA==' : imageUri,
  }));
  return (
    <View style={{ flex: 1, paddingTop: insets.top, paddingBottom: insets.bottom }}>
      <SavedPlaceCardDetailScreen
        key={selection}
        placeImages={images}
        state={state}
        details={projectNativeDetailPresentation(response)}
        reduceMotion
        onBack={() => {
          setNotice('목록으로 돌아옴');
          setSelection(null);
        }}
        onRetry={noop}
        onAuthAction={noop}
        onToggle={noop}
        onPlaceholder={noop}
        onExternal={() => setNotice('원본 보기 실행')}
        onDirections={() => setNotice('길찾기 실행')}
        auxiliaryActionsEnabled
        favorite={{ phase: 'ready', value: false, revision: 1 }}
        onFavorite={noop}
        visit={{ phase: 'ready', value: 0 }}
        onVisitRetry={noop}
        onCopyAddress={() => true}
      />
      <Text
        accessibilityLiveRegion="polite"
        style={{ fontSize: 12, color: '#111', backgroundColor: '#fff' }}
      >
        {notice}
      </Text>
    </View>
  );
}
