/** Secret-free, disposable Native QA host. Never imported by production App/index. */
import { useCallback, useEffect, useMemo, useState } from 'react';
import { Button, Platform, ScrollView, Text, View } from 'react-native';
import { SafeAreaProvider, SafeAreaView } from 'react-native-safe-area-context';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import {
  NativeMyHomeController,
  NativeMyHomeFeature,
  NativeMyHomeMotionPreviewFixture,
  type MyHomePort,
  type MotionInspectionMode,
} from '../features/my-home';
import {
  MY_HOME_CATALOG,
  createDefaultMyHomeSelection,
  type MyHomeSelection,
} from '@pinpop/shared/my-home-customization';
import { MY_HOME_OFFERS } from '@pinpop/shared/my-home-economy';
import { NativePageStack } from './native-page-stack';

const noop = () => undefined;
const queryClient = new QueryClient();
function Home({ selection, active }: { selection: MyHomeSelection; active: boolean }) {
  const port = useMemo<MyHomePort>(() => {
    let customization = { revision: 0, selection };
    const home = () => ({
      serverTime: '2026-10-12T00:00:00Z',
      catalogVersion: 'my-home-v4',
      economyVersion: 'acorn-v1',
      customization,
      wallet: { balance: 100 },
      ownedItemIds: MY_HOME_CATALOG.map((item) => item.id),
      quests: [],
      syncPending: false,
      syncPendingReason: 'NONE',
    });
    return {
      currentEpoch: () => 7,
      newId: async () => 'b1f4548c-0f1d-4e31-b273-000000000001',
      readCounts: async () => ({ saved: 4, visited: 2 }),
      readRecentVisits: async () => ({
        kind: 'success',
        value: {
          schemaVersion: 'pinpop-saved-place-recent-visits.v1',
          totalVisitCount: 0,
          visits: [],
        },
      }),
      request: async (wire) => {
        let value: unknown = home();
        if (wire.path === '/catalog')
          value = {
            catalogVersion: 'my-home-v4',
            economyVersion: 'acorn-v1',
            offers: MY_HOME_OFFERS,
          };
        if (wire.path === '/attendance')
          value = {
            requestId: JSON.parse(wire.body!).requestId,
            outcome: 'ALREADY_GRANTED',
            amount: 0,
            home: home(),
          };
        if (wire.path === '/customization') {
          const body = JSON.parse(wire.body!);
          customization = { revision: customization.revision + 1, selection: body.selection };
          value = { requestId: body.requestId, outcome: 'SAVED', customization };
        }
        if (wire.path === '/purchases' || wire.path === '/quest-claims')
          throw new Error('External/economy mutation forbidden in motion fixture');
        return {
          kind: 'response',
          status: 200,
          bytes: new TextEncoder().encode(JSON.stringify(value)),
        };
      },
    };
  }, [selection]);
  const controller = useMemo(() => new NativeMyHomeController(7, port), [port]);
  useEffect(() => {
    void controller.activate(true);
    return () => controller.dispose();
  }, [controller]);
  return (
    <NativeMyHomeFeature
      key={JSON.stringify(selection)}
      epoch={7}
      port={port}
      controller={controller}
      active={active}
      fallback={<Text>로컬 마이룸 준비 중</Text>}
      onOpenAuth={noop}
      onGuide={noop}
      onLogout={noop}
      PageStack={NativePageStack}
    />
  );
}

const inspectionFrames = [
  'body.acorn',
  'body.milk-cream',
  'body.cookie-patches',
  'body.starry-night',
].flatMap((bodyId) =>
  [null, 'outfit.cloud-bunny', 'outfit.moonlight-pajamas', 'outfit.honey-bear'].flatMap(
    (outfitId) =>
      ['neutral', 'blink', 'tail', 'breath', 'drowsy'].map((mode) => ({
        bodyId: bodyId as MyHomeSelection['bodyId'],
        outfitId: outfitId as MyHomeSelection['outfitId'],
        mode: mode as MotionInspectionMode,
      })),
  ),
);

/** The optional callback belongs to a disposable QA host, never the product app. */
export function NativeMyHomeMotionFixture({
  automatedInspection = false,
  onInspectionFrame,
  autoArtworkAudit = false,
  initialHome = Platform.OS !== 'android',
  onPlaybackPhase,
}: {
  automatedInspection?: boolean;
  autoArtworkAudit?: boolean;
  initialHome?: boolean;
  onPlaybackPhase?: (phase: string) => void;
  onInspectionFrame?: (frame: {
    index: number;
    total: number;
    bodyId: string;
    outfitId: string | null;
    mode: MotionInspectionMode;
    platform: string;
  }) => Promise<void>;
} = {}) {
  const [selection, setSelection] = useState(createDefaultMyHomeSelection);
  const [page, setPage] = useState(initialHome && !autoArtworkAudit);
  const [active, setActive] = useState(true);
  const [mode, setMode] = useState<MotionInspectionMode>('live');
  const [audited, setAudited] = useState(false);
  const [inspectionIndex, setInspectionIndex] = useState(0);
  const [inspectionError, setInspectionError] = useState<string | null>(null);
  const frame = automatedInspection ? inspectionFrames[inspectionIndex] : undefined;
  const inspectionSelection = useMemo(
    () =>
      frame
        ? {
            ...createDefaultMyHomeSelection(),
            bodyId: frame.bodyId,
            outfitId: frame.outfitId,
          }
        : selection,
    [frame, selection],
  );
  const inspect = useCallback(() => {
    if (!frame || !onInspectionFrame) return;
    let cancelled = false;
    // Wait for the actual Canvas commit before the host captures the OS screen.
    const timer = setTimeout(() => {
      void onInspectionFrame({
        ...frame,
        index: inspectionIndex,
        total: inspectionFrames.length,
        platform: Platform.OS,
      })
        .then(() => {
          if (!cancelled) setInspectionIndex((current) => current + 1);
        })
        .catch(() => {
          if (!cancelled) setInspectionError('Native 화면 캡처 실패');
        });
    }, 350);
    return () => {
      cancelled = true;
      clearTimeout(timer);
    };
  }, [frame, inspectionIndex, onInspectionFrame]);
  useEffect(() => {
    if (!frame) return;
    const timer = setTimeout(
      () => setInspectionError('Native 동작 준비 또는 캡처 시간 초과'),
      20000,
    );
    return () => clearTimeout(timer);
  }, [frame]);
  // The disposable host exercises both Native renderers without product routing.
  useEffect(() => {
    if (!audited) return;
    const stages = [
      [0, 'default', () => setMode('live')],
      [13000, 'idle-breath', noop],
      [32000, 'idle-drowsy', noop],
      [37000, 'idle-return', noop],
      [40000, 'inactive', () => setActive(false)],
      [45000, 'resume', () => setActive(true)],
      [50000, 'decode-fallback', () => setMode('failure')],
      [55000, 'static', () => setMode('static')],
      [60000, 'home', () => setPage(true)],
    ] as const;
    const timers = stages.map(([delay, phase, apply]) =>
      setTimeout(() => {
        apply();
        console.info('PINPOP_MOTION_PLAYBACK_PHASE', phase);
        onPlaybackPhase?.(phase);
      }, delay),
    );
    return () => timers.forEach(clearTimeout);
  }, [audited, onPlaybackPhase]);
  return (
    <SafeAreaProvider>
      <QueryClientProvider client={queryClient}>
        <SafeAreaView style={{ flex: 1, backgroundColor: '#F7F3EC' }}>
          <View style={{ flexDirection: 'row', flexWrap: 'wrap' }}>
            <Button
              title={page ? '원화·동작 비교' : '실제 마이페이지'}
              onPress={() => setPage(!page)}
            />
            <Button
              title={active ? '화면 비활성' : '화면 복귀'}
              onPress={() => setActive(!active)}
            />
          </View>
          {automatedInspection ? (
            <ScrollView contentContainerStyle={{ padding: 16, gap: 12 }}>
              <Text>
                대표 Native 동작 검사 {Math.min(inspectionIndex + 1, inspectionFrames.length)}/
                {inspectionFrames.length}
              </Text>
              <Text>
                {frame
                  ? `${frame.bodyId} · ${frame.outfitId ?? '기본'} · ${frame.mode}`
                  : '전체 화면 캡처 완료'}
              </Text>
              {inspectionError ? (
                <Text accessibilityRole="alert">{inspectionError}</Text>
              ) : (
                frame && (
                  <NativeMyHomeMotionPreviewFixture
                    key={inspectionIndex}
                    selection={inspectionSelection}
                    mode={frame.mode}
                    active
                    onSampleReady={inspect}
                  />
                )
              )}
            </ScrollView>
          ) : page ? (
            <Home selection={selection} active={active} />
          ) : (
            <ScrollView contentContainerStyle={{ padding: 16, gap: 12 }}>
              <Text>로컬 검증 화면 · 계정/API 연결 없음</Text>
              <ScrollView horizontal>
                {MY_HOME_CATALOG.filter((item) => item.category === 'BODY').map((item) => (
                  <Button
                    key={item.id}
                    title={item.name}
                    onPress={() =>
                      setSelection((current) => ({
                        ...current,
                        bodyId: item.id as MyHomeSelection['bodyId'],
                      }))
                    }
                  />
                ))}
              </ScrollView>
              <ScrollView horizontal>
                <Button
                  title="기본 다람쥐"
                  onPress={() => setSelection((current) => ({ ...current, outfitId: null }))}
                />
                {MY_HOME_CATALOG.filter((item) => item.category === 'OUTFIT').map((item) => (
                  <Button
                    key={item.id}
                    title={item.name}
                    onPress={() =>
                      setSelection((current) => ({
                        ...current,
                        outfitId: item.id as MyHomeSelection['outfitId'],
                      }))
                    }
                  />
                ))}
              </ScrollView>
              <ScrollView horizontal>
                {(
                  [
                    ['live', '자동 재생'],
                    ['static', '원화'],
                    ['neutral', '중립 shader'],
                    ['blink', '눈 깜빡임'],
                    ['tail', '꼬리'],
                    ['breath', '숨쉬기'],
                    ['drowsy', '졸기'],
                    ['failure', '실패 fallback'],
                  ] as const
                ).map(([id, title]) => (
                  <Button key={id} title={title} onPress={() => setMode(id)} />
                ))}
              </ScrollView>
              <Text>
                {selection.bodyId} · {selection.outfitId ?? '기본'} · {mode}
              </Text>
              <NativeMyHomeMotionPreviewFixture
                {...{ selection, mode, active }}
                autoAudit={autoArtworkAudit || Platform.OS === 'android'}
                onAuditComplete={() => setAudited(true)}
                interactionEpoch={audited ? 1 : 0}
              />
            </ScrollView>
          )}
        </SafeAreaView>
      </QueryClientProvider>
    </SafeAreaProvider>
  );
}
