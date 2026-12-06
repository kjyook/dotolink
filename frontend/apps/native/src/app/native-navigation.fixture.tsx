/** Test-only entry for a disposable, provider-off native app. Not imported by App/index. */
import { useEffect, useState, useSyncExternalStore } from 'react';
import { Button, SafeAreaView, ScrollView, Text, View } from 'react-native';
import { SafeAreaProvider } from 'react-native-safe-area-context';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { NativePageStack } from './native-page-stack';
import { usePageBack, type PageNavigation } from '../components/layout/page-navigation';
import { NativeAppSettingsScreen } from '../features/app-settings';
import { NotificationEducation, type NotificationEducationProps } from '../features/notification-education';
import { createNativeLocationUsageStore } from '../features/app-settings/location-usage-store';
import {
  NativeSavedPlaceCardDetailSession,
  type NativeDetailAuthPort,
} from '../features/saved-place-card-detail/saved-place-card-detail-feature';
import { createSavedPlaceCardDetailR26Fixtures } from '@pinpop/shared/saved-place-card-detail-client';
import { NativeMyHomeFeature } from '../features/my-home';
import { NativeMyHomeController, type MyHomePort } from '../features/my-home/home-controller';
import {
  MY_HOME_STARTER_ITEM_IDS,
  createDefaultMyHomeSelection,
} from '@pinpop/shared/my-home-customization';
import { MY_HOME_OFFERS } from '@pinpop/shared/my-home-economy';
import { NativeCoursePages } from '../features/execution-queue/execution-queue-screen';
import {
  NativeCourseController,
  type NativeCoursePort,
} from '../features/execution-queue/course-controller';

const noop = () => undefined;

/** Public feature composition shared by this fixture and its permission/onboarding regression. */
export function NativePermissionOnboardingFixture({ settings, education }: {
  settings?: Parameters<typeof NativeAppSettingsScreen>[0];
  education?: NotificationEducationProps;
}) {
  return <>
    {settings && <NativeAppSettingsScreen {...settings} />}
    {education && <NotificationEducation {...education} />}
  </>;
}
const denied = () => {
  throw new Error('External operation forbidden in navigation fixture');
};
const location = createNativeLocationUsageStore({
  getItem: async () => 'disabled',
  setItem: async () => undefined,
});
const originalResponse = createSavedPlaceCardDetailR26Fixtures().maximumKakao.response;
const response = {
  ...originalResponse,
  presentation: { ...originalResponse.presentation, thumbnail: null },
};
// Preview URLs remain inert text; the one image consumer above has no remote image.
const detailAuth: NativeDetailAuthPort = {
  state: { phase: 'authenticated', policyAcceptanceRequired: false },
  savedPlaceRuntimeActive: true,
  savedPlacePrincipalEpoch: 7,
  savedPlaceForegroundResult: null,
  savedPlaceDetailAuthCleanupMarker: null,
  currentSavedPlacePrincipalEpoch: () => 7,
  createSavedPlaceLibraryIdempotencyKey: denied,
  requestSavedPlaceCardDetail: async () => ({
    kind: 'detail',
    result: { kind: 'DETAIL_RESPONSE', response },
  }),
  requestSavedPlaceFavoriteState: async () => ({
    kind: 'success',
    value: {
      schemaVersion: 'pinpop-saved-place-library-favorite.v1',
      cardId: response.card.id,
      favorite: false,
      revision: 1,
    },
  }),
  requestSavedPlaceFavorite: denied,
  requestSavedPlaceVisitState: async () => ({
    kind: 'success',
    value: {
      schemaVersion: 'pinpop-saved-place-visit-state.v1',
      executionStatus: 'PENDING',
      visitCount: 0,
      lastVisitedAt: null,
      nextPlannedForDate: null,
      activePlan: null,
    },
  }),
  refreshSavedPlaceSession: denied,
  reloadSavedPlaceSession: denied,
  confirmSavedPlaceSession: denied,
  login: denied,
  prepareSavedPlacePolicyConsent: denied,
};
const homeValue = {
  serverTime: '2026-10-11T00:00:00Z',
  catalogVersion: 'my-home-v4',
  economyVersion: 'acorn-v1',
  customization: { revision: 0, selection: createDefaultMyHomeSelection() },
  wallet: { balance: 100 },
  ownedItemIds: [...MY_HOME_STARTER_ITEM_IDS],
  quests: [],
  syncPending: true,
  syncPendingReason: 'BALANCE_LIMIT',
};
const homePort: MyHomePort = {
  currentEpoch: () => 7,
  newId: async () => 'b1f4548c-0f1d-4e31-b273-000000000001',
  readCounts: async () => ({ saved: 4, visited: 2 }),
  readRecentVisits: async () => ({
    kind: 'success',
    value: { schemaVersion: 'pinpop-saved-place-recent-visits.v1', totalVisitCount: 0, visits: [] },
  }),
  request: async (wire) => ({
    kind: 'response',
    status: 200,
    bytes: new TextEncoder().encode(
      JSON.stringify(
        wire.path === '/catalog'
          ? { catalogVersion: 'my-home-v4', economyVersion: 'acorn-v1', offers: MY_HOME_OFFERS }
          : homeValue,
      ),
    ),
  }),
};

function Detail({
  navigation,
  onBack,
  onSettings,
}: {
  navigation?: PageNavigation;
  onBack: () => void;
  onSettings: () => void;
}) {
  return (
    <View style={{ flex: 1 }}>
      <Button title="상세에서 설정 열기" onPress={onSettings} />
      <NativeSavedPlaceCardDetailSession
        cardId={response.card.id}
        initialPrincipalEpoch={7}
        auth={detailAuth}
        navigation={navigation}
        onClose={onBack}
        onOpenArchiveAuth={denied}
        openExternal={denied}
      />
    </View>
  );
}

function Home() {
  const [controller] = useState(() => new NativeMyHomeController(7, homePort));
  useEffect(() => {
    void controller.activate(true);
    return () => controller.dispose();
  }, [controller]);
  return (
    <NativeMyHomeFeature
      epoch={7}
      port={homePort}
      controller={controller}
      active
      fallback={null}
      onOpenAuth={denied}
      onGuide={noop}
      onLogout={noop}
      PageStack={NativePageStack}
    />
  );
}
function Course() {
  const [controller] = useState(
    () =>
      new NativeCourseController({
        ownerGeneration: () => 7,
        isAvailable: () => true,
        now: () => Date.parse('2026-10-11T00:00:00Z'),
        key: async () => '19500000-0000-4000-8000-000000000501',
        mutate: denied,
        library: async () => ({
          kind: 'success',
          value: {
            schemaVersion: 'pinpop-saved-place-library.v1',
            query: {
              category: 'ALL',
              favoriteOnly: false,
              execution: 'ALL',
              sort: 'RECENT',
              timeZone: 'Asia/Seoul',
              weekStart: '2026-10-05',
              weekEndExclusive: '2026-10-12',
            },
            library: { activeTotal: 1 },
            counts: { total: 1, pending: 1, thisWeek: 0, visited: 0 },
            items: [
              {
                cardId: '19500000-0000-4000-8000-000000000011',
                displayName: '검증 장소',
                region: { status: 'AVAILABLE', code: 'SEOUL', label: '서울', reason: null },
                address: { displayLabel: '합성 주소', road: '합성 주소', lot: null },
                category: {
                  displayLabel: '카페',
                  name: '카페',
                  groupCode: 'CE7',
                  groupName: '카페',
                },
                lastSavedAt: '2026-10-11T00:00:00Z',
                thumbnail: null,
                libraryCategory: 'CAFE',
                displayCategoryLabel: '카페',
                displayKeywords: [],
                executionStatus: 'PENDING',
                visitCount: 0,
                lastVisitedAt: null,
                nextPlannedForDate: null,
                favorite: false,
                keywordCount: 0,
                hasAdditionalKeywords: false,
                revision: 1,
              },
            ],
            page: { limit: 20, nextCursor: null },
          },
        }),
        read: (async (request: { kind: string; weekStart?: string; plannedForDate?: string }) => ({
          kind: 'success',
          value:
            request.kind === 'calendar'
              ? {
                  schemaVersion: 'pinpop-saved-place-schedule-calendar.v1',
                  timeZone: 'Asia/Seoul',
                  weekStart: request.weekStart,
                  days: [],
                }
              : {
                  schemaVersion:
                    request.kind === 'courses'
                      ? 'pinpop-saved-place-courses.v1'
                      : 'pinpop-saved-place-schedules.v1',
                  plannedForDate: request.plannedForDate,
                  timeZone: 'Asia/Seoul',
                  items: [],
                  page: { limit: 20, nextCursor: null },
                },
        })) as NativeCoursePort['read'],
      }),
  );
  const state = useSyncExternalStore(
    controller.subscribe,
    controller.getSnapshot,
    controller.getSnapshot,
  );
  useEffect(() => {
    controller.setContext(7, true, true, true);
    return () => controller.dispose();
  }, [controller]);
  return (
    <NativeCoursePages
      flow={{ controller, state, authMode: 'authenticated', available: true }}
      PageStack={NativePageStack}
      onOpenAuth={denied}
    />
  );
}
function FixturePage({
  navigation,
  onBack,
  children,
}: {
  navigation?: PageNavigation;
  onBack: () => void;
  children: React.ReactNode;
}) {
  const back = usePageBack(navigation, { onBack });
  return (
    <View style={{ flex: 1 }}>
      <Button title="검증 메뉴로" onPress={back} />
      {children}
    </View>
  );
}
export function NativeNavigationFixture() {
  const [query] = useState(() => new QueryClient());
  const [page, setPage] = useState<'detail' | 'home' | 'course' | null>(null);
  const [settings, setSettings] = useState(false);
  const [owner, setOwner] = useState(0);
  useEffect(() => {
    void location.initialize();
  }, []);
  return (
    <SafeAreaProvider>
      <QueryClientProvider client={query}>
        <SafeAreaView style={{ flex: 1, backgroundColor: '#FFFDF7' }}>
          <NativePageStack
            key={owner}
            active
            pages={[
              {
                id: 'root',
                render: () => (
                  <ScrollView>
                    <Text>Provider-off navigation verification</Text>
                    <Button title="상세 열기" onPress={() => setPage('detail')} />
                    <Button title="설정 열기" onPress={() => setSettings(true)} />
                    <Button title="마이페이지 열기" onPress={() => setPage('home')} />
                    <Button title="일정 열기" onPress={() => setPage('course')} />
                    <Button
                      title="소유자 종료"
                      onPress={() => {
                        setPage(null);
                        setSettings(false);
                        setOwner((value) => value + 1);
                      }}
                    />
                  </ScrollView>
                ),
              },
              ...(page
                ? [
                    {
                      id: page,
                      render: (navigation?: PageNavigation) =>
                        page === 'detail' ? (
                          <Detail
                            navigation={navigation}
                            onBack={() => setPage(null)}
                            onSettings={() => setSettings(true)}
                          />
                        ) : (
                          <FixturePage navigation={navigation} onBack={() => setPage(null)}>
                            {page === 'home' ? <Home /> : <Course />}
                          </FixturePage>
                        ),
                    },
                  ]
                : []),
              ...(settings
                ? [
                    {
                      id: 'settings',
                      render: (navigation?: PageNavigation) => (
                        <NativePermissionOnboardingFixture settings={{
                          navigation,
                          extraction: { status: 'unavailable', enable: denied, disable: denied },
                          permissions: {
                            readPushPermission: async () => 'denied',
                            readLocationPermission: async () => 'denied-settings-required',
                            openSettings: denied,
                          },
                          onClose: () => setSettings(false),
                        }} />
                      ),
                    },
                  ]
                : []),
            ]}
          />
        </SafeAreaView>
      </QueryClientProvider>
    </SafeAreaProvider>
  );
}
