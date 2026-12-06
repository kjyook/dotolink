/** Test-only entry: production sheet/host/summary/detail with in-memory ports and a synthetic map.
 * Never imported by a production entry point. No provider, account, GPS or phone package is used.
 */
import { useMemo, useRef, useState } from 'react';
import { Pressable, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { createSavedPlaceCardDetailR26Fixtures } from '@pinpop/shared/saved-place-card-detail-client';
import {
  NativeSavedPlaceMapHost,
  type NativeSavedPlaceMapPort,
} from '../features/map/saved-place-map-host';
import { SavedPlacePinSummary } from '../features/saved-place-card-detail/visit-stamp';
import {
  NativeSavedPlaceCardDetailSession,
  type NativeDetailAuthPort,
} from '../features/saved-place-card-detail/saved-place-card-detail-feature';
import { NativeLocationVisitSession } from '../features/saved-place-card-detail/location-visit-controller';
import { imageTestPhotos } from '../features/auth/place-images-test-fixtures';
import { AndroidNativeMapSheet, AndroidNativeMapControlPosition } from './native-map-sheet-android';
import { NativePageStack } from './native-page-stack';
import type {
  NativeMapSheetComponent,
  NativeMapSheetProps,
} from '../components/layout/map-sheet-presentation';

const ids = ['19500000-0000-4000-8000-000000000001', '19500000-0000-4000-8000-000000000002'];
const noop = () => undefined;
const ObservedSheet: NativeMapSheetComponent = Object.assign(
  function ObservedSheet(props: NativeMapSheetProps) {
    return (
      <AndroidNativeMapSheet {...props}>
        {props.children}
        <Text
          accessibilityLabel={`요약 상태 ${props.selected ? (props.expanded ? '펼침' : '접힘') : '없음'}`}
          style={{ position: 'absolute', top: 8, left: 12, color: '#111', backgroundColor: '#fff' }}
        >
          요약 상태 {props.selected ? (props.expanded ? '펼침' : '접힘') : '없음'}
        </Text>
      </AndroidNativeMapSheet>
    );
  },
  { ControlPosition: AndroidNativeMapControlPosition },
);

export function AndroidMapSummarySheetDeviceFixture({ imageUri }: { imageUri: string }) {
  const insets = useSafeAreaInsets();
  const counts = useRef({ previews: 0, details: 0, mutations: 0, mapPans: 0 });
  const [, refreshCounts] = useState(0);
  const [long, setLong] = useState(false);
  const [mapPans, setMapPans] = useState(0);
  const [full, setFull] = useState(false);
  const port = useMemo<NativeSavedPlaceMapPort>(
    () => ({
      settled: true,
      authenticated: true,
      active: true,
      principalEpoch: 7,
      currentPrincipalEpoch: () => 7,
      foreground: null,
      request: async () => {
        counts.current.previews++;
        refreshCounts((n) => n + 1);
        return {
          kind: 'success',
          response: {
            schemaVersion: 'pinpop-saved-place-map-preview.v2',
            page: { limit: 100, nextCursor: null },
            items: ids.map((cardId, i) => ({
              cardId,
              displayName: `합성 장소 ${i + 1}`,
              displayAddress: '서울 합성길 1',
              longitude: '126.978000000000000',
              latitude: '37.566500000000000',
              libraryCategory: 'CAFE',
              displayCategoryLabel: '카페',
              displayKeywords: ['브런치', '공간', '커피'],
            })),
          },
        };
      },
    }),
    [],
  );
  const visit = useMemo(
    () =>
      new NativeLocationVisitSession(7, {
        currentEpoch: () => 7,
        newKey: async () => ids[0]!,
        now: () => Date.parse('2026-10-24T00:00:00Z'),
        read: async () => ({
          kind: 'success',
          value: {
            schemaVersion: 'pinpop-saved-place-visit-state.v2',
            executionStatus: 'PENDING',
            visitCount: 0,
            lastVisitedAt: null,
            nextPlannedForDate: null,
            activePlan: null,
            visitDay: '2026-10-24',
            todayRecorded: false,
            nextEligibleAt: null,
            canRequestLocationVisit: true,
          },
        }),
        acquire: async () => ({ kind: 'failure', reason: 'app-off' }),
        request: async () => {
          counts.current.mutations++;
          refreshCounts((n) => n + 1);
          return { kind: 'transport' };
        },
        settings: noop,
        changed: noop,
      }),
    [],
  );
  const auth = useMemo(
    () =>
      ({
        state: { phase: 'authenticated', policyAcceptanceRequired: false },
        savedPlaceRuntimeActive: true,
        savedPlacePrincipalEpoch: 7,
        savedPlaceForegroundResult: null,
        savedPlaceDetailAuthCleanupMarker: null,
        placeImagesEnabled: false,
        sharedEnrichment: null,
        placeProjectionContext: 'fixture',
        currentPlaceProjectionContext: () => 'fixture',
        currentSavedPlacePrincipalEpoch: () => 7,
        naverVisibility: undefined,
        currentNaverVisibility: () => undefined,
        requestSavedPlaceCardDetail: async (_path: unknown, cardId: string) => {
          counts.current.details++;
          refreshCounts((n) => n + 1);
          const original = createSavedPlaceCardDetailR26Fixtures().maximumKakao.response;
          // The real detail renderer may decode source previews independently of image queries.
          // Keep every media input local/absent while retaining the production detail session.
          const response = {
            ...original,
            card: { ...original.card, id: cardId },
            presentation: { ...original.presentation, thumbnail: null },
            representativeSource: { ...original.representativeSource, preview: null },
            sources: {
              ...original.sources,
              items: original.sources.items.map((source) => ({ ...source, preview: null })),
            },
          };
          return { kind: 'detail', result: { kind: 'DETAIL_RESPONSE', response } };
        },
        requestSavedPlaceFavoriteState: async (cardId: string) => ({
          kind: 'success',
          value: {
            schemaVersion: 'pinpop-saved-place-library-favorite.v1',
            cardId,
            favorite: false,
            revision: 1,
          },
        }),
        requestSavedPlaceVisitState: async (cardId: string) => ({
          kind: 'success',
          value: {
            schemaVersion: 'pinpop-saved-place-visit-state.v1',
            cardId,
            visitCount: 0,
            lastVisitedAt: null,
            nextPlannedForDate: null,
            planId: null,
            planRevision: null,
          },
        }),
        requestSavedPlaceFavorite: async () => {
          counts.current.mutations++;
          refreshCounts((n) => n + 1);
          return { kind: 'transport', outcomeUnknown: false };
        },
        requestSavedPlaceImages: async () => {
          throw new Error('Unexpected image request in offline fixture');
        },
        createSavedPlaceLibraryIdempotencyKey: async () => ids[0]!,
        confirmSavedPlaceSession: async () => 'completed',
        refreshSavedPlaceSession: async () => 'completed',
        reloadSavedPlaceSession: async () => 'completed',
        login: async () => {
          throw new Error('Unexpected fixture login');
        },
        prepareSavedPlacePolicyConsent: async () => false,
      }) as unknown as NativeDetailAuthPort,
    [],
  );
  return (
    <View style={{ flex: 1, paddingTop: insets.top, paddingBottom: insets.bottom }}>
      <View style={{ flex: 1 }}>
        <NativeSavedPlaceMapHost
          port={port}
          NativeSheet={ObservedSheet}
          nativeSheetMode="summary-only"
          PageStack={NativePageStack}
          onExpandedChange={setFull}
          renderSummary={(p) => (
            <SavedPlacePinSummary
              key={p.cardId}
              {...p}
              nativeSheet={p.nativeSheet}
              nativeSheetExpanded={p.nativeSheetExpanded}
              cardId={p.cardId}
              category="카페"
              session={visit}
              active={p.visible !== false}
              name={
                long
                  ? `아주 길고 긴 합성 장소 이름 ${p.preview.displayName}`
                  : p.preview.displayName
              }
              address={
                long
                  ? '서울특별시 합성구 합성로 아주 긴 건물 주소와 여러 층의 상세 주소 확인'
                  : '서울 합성길 1'
              }
              keywords={p.preview.displayKeywords}
              bottomInset={0}
              renderImages={({ children }) => (
                <>
                  {children({ images: imageTestPhotos(3).map((photo) => ({ ...photo, url: imageUri })) })}
                  {long ? <Text accessibilityLabel="요약 본문 끝">요약 본문 끝</Text> : null}
                </>
              )}
            />
          )}
          renderDetail={(p) => (
            <View style={{ flex: 1, backgroundColor: '#fff' }}>
              <Text accessibilityLabel="전체 상세 테스트 화면" style={{ color: '#111' }}>
                전체 상세 테스트 화면
              </Text>
              <NativeSavedPlaceCardDetailSession
                cardId={p.cardId}
                initialPrincipalEpoch={7}
                onClose={p.onClose}
                onOpenArchiveAuth={noop}
                auth={auth}
                returnTarget="map"
                active
              />
            </View>
          )}
        >
          {(
            collection,
            select,
            _covered,
            _walking,
            _failure,
            _overlay,
            _loading,
            _focus,
            _frameRecovery,
            reportHeight,
            _list,
            interaction,
          ) => (
            <View
              style={{ flex: 1, backgroundColor: '#E7EEE7' }}
              accessibilityLabel="합성 지도 입력 영역"
              onLayout={(e) => reportHeight?.(e.nativeEvent.layout.height)}
              onTouchStart={() => interaction?.onMapTouchChange(true)}
              onTouchEnd={() => interaction?.onMapTouchChange(false)}
              onTouchMove={() => {
                counts.current.mapPans++;
                setMapPans(counts.current.mapPans);
              }}
            >
              <View
                style={{
                  flexDirection: 'row',
                  flexWrap: 'wrap',
                  gap: 12,
                  marginTop: 50,
                  marginHorizontal: 16,
                }}
              >
                {collection &&
                  ids.map((id, i) => (
                    <Pressable
                      key={id}
                      accessibilityRole="button"
                      accessibilityLabel={`도토리 핀 ${i + 1}`}
                      style={{
                        padding: 12,
                        minHeight: 48,
                        backgroundColor: '#fff',
                        borderRadius: 12,
                      }}
                      onPress={() => select(id)}
                    >
                      <Text style={{ color: '#111' }}>도토리 핀 {i + 1}</Text>
                    </Pressable>
                  ))}
                <Pressable
                  accessibilityRole="button"
                  accessibilityLabel="긴 내용 전환"
                  style={{ minHeight: 48, padding: 8 }}
                  onPress={() => setLong((v) => !v)}
                >
                  <Text style={{ color: '#111' }}>긴 내용</Text>
                </Pressable>
              </View>
              <Text
                accessibilityLabel={`합성 지도 이동 ${mapPans}`}
                style={{ marginTop: 16, marginLeft: 16, color: '#111' }}
              >
                합성 지도 이동 {mapPans}
              </Text>
            </View>
          )}
        </NativeSavedPlaceMapHost>
      </View>
      <Text
        accessibilityLabel={`검증 장부 조회 ${counts.current.previews} 상세 ${counts.current.details} 쓰기 ${counts.current.mutations}`}
        style={{ color: '#111', fontSize: 12 }}
      >
        검증 장부 조회 {counts.current.previews} 상세 {counts.current.details} 쓰기{' '}
        {counts.current.mutations} {full ? '전체 상세' : '지도'}
      </Text>
    </View>
  );
}
