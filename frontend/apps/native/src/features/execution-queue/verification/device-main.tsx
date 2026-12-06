import { useEffect, useState, useSyncExternalStore } from 'react';
import { AccessibilityInfo, AppState, Pressable, Text, View } from 'react-native';
import { SafeAreaProvider, SafeAreaView } from 'react-native-safe-area-context';
import { GestureHandlerRootView } from 'react-native-gesture-handler';
import { NativePageStack } from '../../../app/native-page-stack';
import { NativeCoursePages, type CoursePlaceDetailRenderer } from '../execution-queue-screen';
import { createScheduleTransport, syntheticToken } from './synthetic-transport';
import { NativeSavedPlaceCardDetailController } from '../../saved-place-card-detail/saved-place-card-detail-controller';
import { AuthenticatedNativeSavedPlaceCardDetailRequester } from '../../auth/saved-place-card-detail-request';
import { SavedPlaceCardDetailScreen } from '../../saved-place-card-detail/saved-place-card-detail-screen';
import { nativePlaceCandidateTokens } from '@pinpop/design-system/native';
type Fixture = ReturnType<typeof createScheduleTransport>;
const no = () => {};
function Detail({ fixture, ...props }: Parameters<CoursePlaceDetailRenderer>[0] & { fixture: Fixture }) {
  const [controller] = useState(() => {
    const requester = new AuthenticatedNativeSavedPlaceCardDetailRequester(fixture.dependencies);
    return new NativeSavedPlaceCardDetailController(1, props.cardId, {
      request: async (dispatch, signal) => { const result = await requester.request(syntheticToken, dispatch.path, dispatch.fence.cardId, signal, fixture.dataEpoch); if (result.kind === 'detail') return result; throw new Error('Unexpected synthetic auth response'); },
      recoverAuth: async () => 'failed', confirmSession: async () => 'failed', handoffAuth: async () => {}, openExternal: async () => {}, now: Date.now, monotonicNow: () => performance.now(), setTimeout, clearTimeout, onBackToArchive: props.onClose, onPrincipalUnavailable: no,
    }, true, 'NAVER_V1');
  });
  const state = useSyncExternalStore(controller.subscribe, controller.snapshot);
  const [reduceMotion, setReduceMotion] = useState(false);
  useEffect(() => { void AccessibilityInfo.isReduceMotionEnabled().then(setReduceMotion); const sub = AccessibilityInfo.addEventListener('reduceMotionChanged', setReduceMotion); controller.start(1); return () => { sub.remove(); controller.dispose(); }; }, [controller]);
  return <SavedPlaceCardDetailScreen state={state} details={controller.presentationDetails()} reduceMotion={reduceMotion} navigation={props.navigation}
    onBack={props.onClose} onRetry={() => controller.retry()} onAuthAction={() => controller.activateAuth()} onToggle={target => controller.toggle(target)} onPlaceholder={target => controller.activatePlaceholder(target)} onExternal={target => controller.activateExternal(target)}
    auxiliaryActionsEnabled={false} favorite={{ phase: 'loading' }} onFavorite={no} visit={{ phase: 'loading' }} onVisitRetry={no} onCopyAddress={() => false} />;
}
function Session({ legacy }: { legacy: boolean }) {
  const [fixture] = useState(() => createScheduleTransport(legacy));
  const c = fixture.controller, state = useSyncExternalStore(c.subscribe, c.getSnapshot);
  const [active, setActive] = useState(true), [reducedMotion, setReducedMotion] = useState(false);
  useEffect(() => { void AccessibilityInfo.isReduceMotionEnabled().then(setReducedMotion); const sub = AccessibilityInfo.addEventListener('reduceMotionChanged', setReducedMotion); return () => sub.remove(); }, []);
  useEffect(() => { c.setContext(1, true, true); const sub = AppState.addEventListener('change', next => { const visible = next === 'active'; setActive(visible); c.setContext(1, visible, visible); }); return () => { sub.remove(); c.dispose(); }; }, [c]);
  return <View style={{ flex: 1 }}>
    <NativeCoursePages flow={{ controller: c, state, available: active, visible: active, authMode: 'authenticated' }} PageStack={NativePageStack} onOpenAuth={no}
      renderPlaceDetail={props => <Detail key={props.cardId} {...props} fixture={fixture} />} />
    <Text accessible testID="verification-state" accessibilityLabel="verification-state" accessibilityValue={{ text: JSON.stringify({ reducedMotion, view: state.view.kind, preference: state.preference.phase, ids: state.courseDraft?.cardIds, sheet: state.picker, detail: state.placeDetail?.cardId, course: Boolean(fixture.store.course), schedules: fixture.store.schedules.length, time: fixture.store.schedules.at(-1)?.startTime, date: state.scheduleDraft?.plannedForDate, operation: state.operation.phase, library: state.reads.library }) }} style={{ height: 1, fontSize: 1 }}>검증 상태</Text>
  </View>;
}
export default function ScheduleVerificationApp() {
  const [scenario, setScenario] = useState({ legacy: false, run: 0 });
  return <SafeAreaProvider><GestureHandlerRootView style={{ flex: 1 }}><SafeAreaView edges={['top']} style={{ flex: 1, backgroundColor: nativePlaceCandidateTokens.page }}>
    <View style={{ flexDirection: 'row', justifyContent: 'space-around' }}>{[false, true].map(legacy => <Pressable key={String(legacy)} accessibilityRole="button" accessibilityLabel={legacy ? 'verification-legacy' : 'verification-empty'} onPress={() => setScenario({ legacy, run: scenario.run + 1 })} style={{ minHeight: 28, justifyContent: 'center' }}><Text style={{ fontSize: 11 }}>{legacy ? '검증: 기존 취향' : '검증: 새 취향'}</Text></Pressable>)}</View>
    <Session key={scenario.run} legacy={scenario.legacy} />
  </SafeAreaView></GestureHandlerRootView></SafeAreaProvider>;
}
