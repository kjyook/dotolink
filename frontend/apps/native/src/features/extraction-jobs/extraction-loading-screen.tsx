import { useEffect, useRef } from 'react';
import {
  AccessibilityInfo,
  findNodeHandle,
  Pressable,
  ScrollView,
  StyleSheet,
  useWindowDimensions,
  View,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { nativePlaceCandidateTokens as c } from '@pinpop/design-system/native';
import { Button, SquirrelProgress, Text, useSquirrelReducedMotion } from '../../components/ui';
import { extractionJobStatusCopy } from './extraction-job-model';
import { extractionStageCopy, type ExtractionLoadingState } from './extraction-loading-model';
import { translateText } from '../../components/ui/localization';

export function ExtractionLoadingScreen({
  state,
  onClose,
  onReload,
  onRetry,
  announce = AccessibilityInfo.announceForAccessibility,
  focus = AccessibilityInfo.setAccessibilityFocus,
}: {
  state: ExtractionLoadingState;
  onClose(): void;
  onReload(): void;
  onRetry(): void;
  announce?(message: string): void;
  focus?(tag: number): void;
}) {
  const insets = useSafeAreaInsets();
  const viewport = useWindowDimensions();
  const reduced = useSquirrelReducedMotion();
  const heading = useRef<View>(null);
  const announcements = useRef(new Set<string>());
  const error =
    state.phase === 'error' || state.phase === 'projection-invalid' || state.phase === 'terminal';
  const title =
    state.phase === 'checking'
      ? '작업을 확인하고 있어요'
      : state.phase === 'transferring'
        ? '후보를 불러오는 중'
        : state.phase === 'projection-invalid'
          ? '이 결과는 표시할 수 없어요'
          : state.phase === 'error'
            ? '잠시 확인을 멈췄어요'
            : state.phase === 'terminal' && state.job
              ? extractionJobStatusCopy(state.job).title
              : extractionStageCopy[state.stage];
  useEffect(() => {
    const frame = requestAnimationFrame(() => {
      const tag = findNodeHandle(heading.current);
      if (tag !== null) focus?.(tag);
    });
    return () => cancelAnimationFrame(frame);
  }, [state.generation, focus]);
  useEffect(() => {
    if (!error && state.phase !== 'complete') return;
    const key = `${state.generation}:${error ? 'error' : 'complete'}`;
    if (!announcements.current.has(key)) {
      announcements.current.add(key);
      announce?.(translateText(title));
    }
  }, [announce, error, state.generation, state.phase, title]);
  const stages = ['게시물에서 단서 모으기', '장소 정보 정리하기', '지도에서 위치 확인하기'];
  const activeStage =
    state.stage === 'COLLECTING_SOURCE'
      ? 0
      : state.stage === 'ORGANIZING_PLACES'
        ? 1
        : state.stage === 'CHECKING_LOCATIONS'
          ? 2
          : -1;
  return (
    <View
      testID="extraction-loading-screen"
      accessibilityViewIsModal
      style={[
        styles.root,
        {
          paddingTop: insets.top,
          paddingBottom: insets.bottom,
          paddingLeft: insets.left,
          paddingRight: insets.right,
        },
      ]}
    >
      <View style={styles.header}>
        <View ref={heading} accessible accessibilityRole="header" style={{ flex: 1 }}>
          <Text style={styles.heading}>장소 찾는 중</Text>
        </View>
        <Pressable
          testID="extraction-loading-close"
          accessibilityRole="button"
          accessibilityLabel={translateText('닫기')}
          onPress={onClose}
          style={styles.close}
        >
          <Text style={styles.closeLabel}>×</Text>
        </Pressable>
      </View>
      <ScrollView
        testID="extraction-loading-scroll"
        contentContainerStyle={[
          styles.content,
          {
            paddingTop: Math.max(32, Math.min(116, viewport.height * 0.135)),
          },
        ]}
      >
        <Text testID="extraction-loading-title" style={styles.title}>
          {title}
        </Text>
        <Text style={styles.description}>
          {error
            ? '알림에서 다시 확인할 수 있어요.'
            : state.phase === 'transferring'
              ? '확인된 장소 후보를 가져오고 있어요.'
              : state.stage === 'COLLECTING_SOURCE'
                ? '게시물에서 장소를 찾을 단서를 살펴봐요.'
                : state.stage === 'ORGANIZING_PLACES'
                  ? '찾은 단서를 장소 정보로 정리해요.'
                  : state.stage === 'CHECKING_LOCATIONS'
                    ? '장소 후보와 위치를 확인해요.'
                    : '확인한 처리 상태를 알려드릴게요.'}
        </Text>
        <View style={styles.journey}>
          <SquirrelProgress
            position={state.position}
            reducedMotion={reduced}
            active={!error && state.phase !== 'complete'}
          />
        </View>
        <View style={styles.stages}>
          {stages.map((label, index) => (
            <View key={label} style={styles.stage}>
              <Text
                style={[styles.number, index === activeStage && styles.current]}
              >{`0${index + 1}`}</Text>
              <Text style={[styles.stageLabel, index === activeStage && styles.activeLabel]}>
                {label}
              </Text>
            </View>
          ))}
        </View>
        <View style={styles.footer}>
          {state.phase === 'error' ? (
            <Button
              label={state.job?.status === 'READY' ? '후보 다시 불러오기' : '다시 확인'}
              onPress={onReload}
            />
          ) : null}
          {state.phase === 'terminal' && state.job?.retryable ? (
            <Button label="다시 시도" onPress={onRetry} />
          ) : null}
          {!error ? <Text style={styles.hint}>완료되면 장소 후보 화면이 열려요.</Text> : null}
          <Pressable accessibilityRole="button" onPress={onClose} style={styles.later}>
            <Text style={styles.laterLabel}>나중에 알림에서 확인하기</Text>
          </Pressable>
        </View>
      </ScrollView>
    </View>
  );
}
const styles = StyleSheet.create({
  root: { flex: 1, backgroundColor: c.page },
  header: {
    minHeight: 72,
    paddingLeft: 24,
    paddingRight: 12,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    gap: 8,
  },
  heading: { fontSize: 22, lineHeight: 32, fontWeight: '700', color: c.textPrimary },
  close: { width: 48, minHeight: 48, alignItems: 'center', justifyContent: 'center' },
  closeLabel: { fontSize: 28, lineHeight: 41, color: c.textSecondary },
  content: { flexGrow: 1, paddingHorizontal: 24, paddingBottom: 16 },
  title: { fontSize: 30, lineHeight: 44, fontWeight: '700', color: c.textPrimary, maxWidth: 300 },
  description: { marginTop: 14, fontSize: 14, lineHeight: 20, color: c.textSecondary },
  journey: { marginTop: 44, paddingTop: 44, marginBottom: 39 },
  stages: {
    backgroundColor: c.surface,
    borderRadius: 24,
    paddingHorizontal: 20,
    paddingVertical: 18,
    gap: 16,
  },
  stage: { flexDirection: 'row', alignItems: 'flex-start', gap: 12 },
  number: { fontSize: 14, lineHeight: 20, fontWeight: '700', color: c.textSecondary },
  stageLabel: { flex: 1, fontSize: 14, lineHeight: 20, color: c.textSecondary },
  activeLabel: { color: c.textPrimary, fontWeight: '700' },
  current: { color: c.cta },
  footer: { marginTop: 48, gap: 12 },
  hint: { color: c.textSecondary, fontSize: 13, lineHeight: 19, textAlign: 'center' },
  later: { minHeight: 48, paddingVertical: 12, justifyContent: 'center' },
  laterLabel: {
    color: c.cta,
    fontSize: 14,
    lineHeight: 20,
    fontWeight: '700',
    textAlign: 'center',
  },
});
