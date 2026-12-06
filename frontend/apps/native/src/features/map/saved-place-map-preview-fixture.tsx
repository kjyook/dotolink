import { useEffect, useRef, useState } from 'react';
import { AppState, Pressable, StyleSheet, View } from 'react-native';
import type { SavedPlaceMapPreviewV2Response } from '@pinpop/shared/saved-place-map-preview';
import { NativeSavedPlaceMapHost } from './saved-place-map-host';
import type { RenderMapPlaceDetail } from './map-place-sheet';
import { LocalMapCanvas } from './local-map-canvas';
import { createNativeMapPresentation } from './native-map-model';
import { Text } from '../../components/ui';
import { createSavedPlacePreviewStyle } from './saved-place-preview-style';

const previewStyle = createSavedPlacePreviewStyle();

export function SavedPlaceMapPreviewFixture({
  onExit,
  renderDetail,
  onExpandedChange,
  onSheetOpenChange,
}: {
  readonly onExit: () => void;
  readonly renderDetail?: RenderMapPlaceDetail;
  readonly onExpandedChange?: (expanded: boolean) => void;
  readonly onSheetOpenChange?: (open: boolean) => void;
}) {
  const [active, setActive] = useState(AppState.currentState === 'active');
  const [epoch, setEpoch] = useState(7);
  const [foreground, setForeground] = useState<{
    generation: number;
    outcome: 'SAME';
    principalEpoch: number;
  } | null>(null);
  const [generation, setGeneration] = useState(0);
  const [requests, setRequests] = useState(0);
  const [zoom, setZoom] = useState(17);
  const epochRef = useRef(epoch);
  epochRef.current = epoch;
  const activeRef = useRef(active);
  activeRef.current = active;
  useEffect(() => {
    const subscription = AppState.addEventListener('change', (next) => {
      const foregroundActive = next === 'active';
      if (foregroundActive === activeRef.current) return;
      activeRef.current = foregroundActive;
      if (!foregroundActive) {
        epochRef.current++;
        setEpoch(epochRef.current);
      } else
        setForeground((previous) => ({
          generation: (previous?.generation ?? 0) + 1,
          outcome: 'SAME',
          principalEpoch: epochRef.current,
        }));
      setActive(foregroundActive);
    });
    return () => subscription.remove();
  }, []);
  if (!__DEV__ || process.env.EXPO_PUBLIC_PINPOP_DEV_VALIDATION_SURFACE !== 'MAP') return null;
  return (
    <View style={{ flex: 1 }}>
      <View style={styles.toolbar}>
        <Pressable accessibilityRole="button" style={styles.control} onPress={onExit}>
          <Text>검증 닫기</Text>
        </Pressable>
        <Text>지도 조회 {requests} · provider 0</Text>
        <Pressable
          accessibilityRole="button"
          style={styles.control}
          onPress={() => setGeneration((value) => value + 1)}
        >
          <Text>스타일 재등록</Text>
        </Pressable>
      </View>
      <View style={styles.toolbar}>
        {[14, 15, 17].map((value) => (
          <Pressable
            key={value}
            accessibilityRole="button"
            style={styles.control}
            accessibilityState={{ selected: zoom === value }}
            onPress={() => setZoom(value)}
          >
            <Text>확대 {value}</Text>
          </Pressable>
        ))}
      </View>

      <NativeSavedPlaceMapHost
        renderDetail={renderDetail}
        onExpandedChange={onExpandedChange}
        onSheetOpenChange={onSheetOpenChange}
        port={{
          settled: true,
          authenticated: true,
          active,
          principalEpoch: epoch,
          currentPrincipalEpoch: () => epochRef.current,
          foreground,
          request: async () => {
            setRequests((value) => value + 1);
            const items = Array.from({ length: 5 }, (_, index) => ({
              cardId: `10000000-0000-4000-8000-${String(149 + index).padStart(12, '0')}`,
              displayName: ['느린오후', '초록 카페', '동네 전시', '주말 팝업', '목록 전용 장소'][
                index
              ]!,
              longitude: (126.978 + index * 0.0015).toFixed(15),
              latitude: (index === 4 ? 86 : 37.5665 + index * 0.001).toFixed(15),
              libraryCategory: (['FOOD', 'CAFE', 'EXHIBITION', 'POPUP', 'OTHER'] as const)[index]!,
              displayCategoryLabel: ['음식점 · 양식', '카페', '전시', '팝업', '기타'][index]!,
              displayKeywords: ['햇살맛집', '파스타', '우드톤'] as const,
              displayAddress: index === 4 ? null : `서울 성동구 가상길 ${index + 1}`, // Synthetic.
            }));
            return {
              kind: 'success',
              response: {
                schemaVersion: 'pinpop-saved-place-map-preview.v2',
                items,
                page: { limit: 100, nextCursor: null },
              } satisfies SavedPlaceMapPreviewV2Response,
            };
          },
        }}
      >
        {(collection, onSelect, covered) => (
          <View
            style={{ flex: 1 }}
            accessibilityElementsHidden={covered}
            importantForAccessibility={covered ? 'no-hide-descendants' : 'auto'}
          >
            <LocalMapCanvas
              validation={{ style: previewStyle, zoom }}
              key={generation}
              product
              savedPlaceCollection={collection}
              onSavedPlaceSelect={onSelect}
              presentation={createNativeMapPresentation('ready')}
              rendererRevision={generation}
              onReady={() => undefined}
              onRendererError={() => undefined}
            />
          </View>
        )}
      </NativeSavedPlaceMapHost>
    </View>
  );
}
const styles = StyleSheet.create({
  toolbar: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    backgroundColor: '#fff',
  },
  control: { minHeight: 44, justifyContent: 'center', paddingHorizontal: 8 },
});
