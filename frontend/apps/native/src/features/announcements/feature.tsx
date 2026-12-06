import { useEffect, useMemo, useRef, useSyncExternalStore } from 'react';
import {
  AccessibilityInfo,
  AppState,
  BackHandler,
  findNodeHandle,
  Pressable,
  ScrollView,
  StyleSheet,
  View,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { Button, Surface, Text } from '../../components/ui';
import { DpIcon } from '../../components/ui/dp-icon';
import { myRoomColors } from '../../components/ui/my-room-colors';
import { ListSeparator } from '../../components/ui/list-separator';
import { FeatureHeader } from '../../components/layout/feature-header';
import {
  usePageBack,
  type PageNavigation,
  type PageStackComponent,
} from '../../components/layout/page-navigation';
import { useNativeAuth } from '../auth';
import { NativeAnnouncementsController } from './model';
import { translateText } from '../../components/ui/localization';

export const nativeAnnouncementsEnabled = () =>
  process.env.EXPO_PUBLIC_PINPOP_ANNOUNCEMENTS_ENABLED === 'true';
const labels: Record<string, string> = {
  GENERAL: '일반',
  UPDATE: '업데이트',
  MAINTENANCE: '점검 안내',
  INCIDENT: '장애 안내',
};

function Scene({
  controller,
  detail,
  navigation,
  onClose,
  onOpenSupport,
  active,
}: {
  controller: NativeAnnouncementsController;
  detail: boolean;
  navigation?: PageNavigation;
  onClose: () => void;
  onOpenSupport?: (entry: View | null) => void;
  active: boolean;
}) {
  const state = useSyncExternalStore(controller.subscribe, controller.snapshot, controller.snapshot);
  const heading = useRef<View | null>(null);
  const supportEntry = useRef<View | null>(null);
  const selected = state.detail ?? state.items.find((item) => item.id === state.id);
  const insets = useSafeAreaInsets();
  const back = usePageBack(navigation, {
    onBack: detail ? controller.back : onClose,
    disabled: !active || (!detail && state.id !== null),
  });
  useEffect(() => {
    if (navigation || !active) return;
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => {
      if (detail) controller.back();
      else onClose();
      return true;
    });
    return () => subscription.remove();
  }, [navigation, active, detail, controller, onClose]);
  useEffect(() => {
    if (!active) return;
    const timer = setTimeout(() => {
      try {
        const node = findNodeHandle(heading.current);
        if (node !== null) AccessibilityInfo.setAccessibilityFocus(node);
      } catch {
        // The page may detach during native Back.
      }
    }, 160);
    return () => clearTimeout(timer);
  }, [active, detail, state.detail?.id]);

  return (
    <Surface
      style={[styles.root, { paddingLeft: insets.left, paddingRight: insets.right }]}
      accessibilityElementsHidden={!active}
      importantForAccessibility={active ? 'auto' : 'no-hide-descendants'}
      pointerEvents={active ? 'auto' : 'none'}
    >
      <FeatureHeader
        appearance="my-room"
        title="공지사항"
        leading={
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={translateText(detail ? '공지 목록으로' : '공지사항 닫기')}
            onPress={back}
            style={styles.back}
          >
            <DpIcon name="back" />
          </Pressable>
        }
      />
      <View style={styles.toolbar}>
        <View
          ref={detail ? undefined : heading}
          accessible={!detail}
          accessibilityRole={detail ? undefined : 'header'}
          accessibilityLabel={detail ? undefined : translateText('공지사항 목록')}
        >
          <Text style={styles.sectionTitle}>{detail ? '' : '전체 공지'}</Text>
        </View>
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={translateText('공지사항 새로고침')}
          accessibilityState={{ disabled: state.loading, busy: state.loading }}
          disabled={state.loading}
          onPress={() => void controller.refresh()}
          style={styles.refresh}
        >
          <Text style={styles.action}>새로고침</Text>
        </Pressable>
      </View>
      <ScrollView
        contentContainerStyle={[
          styles.content,
          !detail && state.items.length === 0 && styles.emptyList,
          { paddingBottom: 24 + insets.bottom },
        ]}
        showsVerticalScrollIndicator={false}
        scrollIndicatorInsets={{ bottom: insets.bottom }}
        contentInsetAdjustmentBehavior="never"
      >
        {state.error && (
          <View accessibilityRole="alert" accessibilityLiveRegion="polite" style={styles.error}>
            <Text style={styles.muted}>{state.error}</Text>
          </View>
        )}
        {detail ? (
          <View style={styles.detail}>
            <View
              ref={heading}
              accessible
              accessibilityRole="header"
              accessibilityLabel={selected?.title ?? translateText('공지사항')}
            >
              {selected && <Text style={styles.detailTitle} translate={false}>{selected.title}</Text>}
            </View>
            {selected && (
              <Text style={styles.muted}>
                {labels[selected.category]} · {selected.publishedAt.slice(0, 10)}
              </Text>
            )}
            {state.detail && (
              <Text selectable style={styles.body} translate={false}>{state.detail.body}</Text>
            )}
          </View>
        ) : (
          <>
            {!state.loading && !state.error && state.items.length === 0 && (
              <View style={styles.empty}>
                <View style={styles.emptyIcon}><DpIcon name="announcement" size={28} /></View>
                <Text style={styles.emptyTitle}>아직 등록된 공지사항이 없어요.</Text>
              </View>
            )}
            {state.items.map((item, index) => (
              <View key={item.id}>
                {index > 0 && <ListSeparator />}
                <Pressable
                  cssInterop={false}
                  style={({ pressed }) => [styles.row, pressed && styles.pressed]}
                  accessibilityRole="button"
                  accessibilityLabel={`${item.pinned ? translateText('중요, ') : ''}${item.title}`}
                  onPress={() => controller.open(item.id)}
                >
                  <View style={styles.iconWell}><DpIcon name="announcement" size={18} /></View>
                  <View style={styles.copy}>
                    <Text style={styles.rowTitle} translate={false}>{item.title}</Text>
                    <View style={styles.meta}>
                      {item.pinned && <Text style={styles.important}>중요</Text>}
                      <Text style={styles.muted}>
                        {labels[item.category]} · {item.publishedAt.slice(0, 10)}
                      </Text>
                    </View>
                  </View>
                  <View style={styles.chevron}><DpIcon name="chevron" size={16} /></View>
                </Pressable>
              </View>
            ))}
            {state.cursor && (
              <View style={styles.footer}>
                <Button label="공지 더 보기" variant="secondary" disabled={state.loading} onPress={controller.next} />
              </View>
            )}
          </>
        )}
      </ScrollView>
      {!detail && onOpenSupport && (
        <View style={[styles.supportFooter, { paddingBottom: Math.max(24, insets.bottom) }]}>
          <Text style={styles.muted}>궁금한 점이나 불편한 점이 있나요?</Text>
          <Button
            label="문의하기"
            variant="primary"
            buttonRef={supportEntry}
            onPress={() => onOpenSupport(supportEntry.current)}
          />
        </View>
      )}
    </Surface>
  );
}

export function NativeAnnouncementsFeature({
  onClose,
  onOpenSupport,
  navigation,
  PageStack,
  active = true,
}: {
  onClose: () => void;
  onOpenSupport?: (entry: View | null) => void;
  navigation?: PageNavigation;
  PageStack: PageStackComponent;
  active?: boolean;
}) {
  const auth = useNativeAuth(), latest = useRef(auth);
  latest.current = auth;
  const controller = useMemo(() => new NativeAnnouncementsController({
    request: (request, signal) => latest.current.requestCommunication(request, signal, latest.current.notificationPrincipalEpoch),
  }), []);
  const state = useSyncExternalStore(controller.subscribe, controller.snapshot, controller.snapshot);
  useEffect(() => {
    const update = (phase: string) => controller.setActive(active && phase === 'active');
    update(AppState.currentState);
    const sub = AppState.addEventListener('change', update);
    return () => { sub.remove(); controller.setActive(false); };
  }, [controller, active]);
  useEffect(() => () => controller.dispose(), [controller]);
  return <PageStack active={active} pages={[
    { id: 'notice-list', render: () => <Scene controller={controller} detail={false} navigation={navigation} onClose={onClose} onOpenSupport={onOpenSupport} active={active && state.id === null} /> },
    ...(state.id ? [{ id: 'notice-detail', render: (detailNavigation?: PageNavigation) => <Scene controller={controller} detail navigation={detailNavigation} onClose={onClose} active={active} /> }] : []),
  ]} />;
}

const styles = StyleSheet.create({
  root: { flex: 1, backgroundColor: myRoomColors.paper },
  back: { width: 48, height: 48, alignItems: 'center', justifyContent: 'center' },
  toolbar: { paddingHorizontal: 24, paddingTop: 12, flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', gap: 12 },
  sectionTitle: { fontSize: 12, lineHeight: 18, fontWeight: '700', color: myRoomColors.muted },
  refresh: { minHeight: 44, minWidth: 64, alignItems: 'flex-end', justifyContent: 'center' },
  action: { color: '#BC724B', fontSize: 12, lineHeight: 18 },
  content: { paddingTop: 0 },
  emptyList: { flexGrow: 1 },
  row: { minHeight: 76, flexDirection: 'row', alignItems: 'center', paddingHorizontal: 24, paddingVertical: 12, gap: 12 },
  iconWell: { width: 32, height: 32, borderRadius: 16, backgroundColor: myRoomColors.page, alignItems: 'center', justifyContent: 'center' },
  copy: { flex: 1, minWidth: 0, gap: 2 },
  rowTitle: { fontSize: 15, lineHeight: 22, fontWeight: '700', color: myRoomColors.ink },
  meta: { flexDirection: 'row', alignItems: 'center', flexWrap: 'wrap', gap: 8, minHeight: 18 },
  important: { fontSize: 12, lineHeight: 18, fontWeight: '700', color: '#BC724B' },
  muted: { color: myRoomColors.muted, fontSize: 12, lineHeight: 18 },
  chevron: { justifyContent: 'center' },
  pressed: { opacity: 0.75 },
  detail: { paddingHorizontal: 24, paddingVertical: 19, gap: 16 },
  detailTitle: { color: myRoomColors.ink, fontSize: 20, lineHeight: 30, fontWeight: '700' },
  body: { color: myRoomColors.ink, fontSize: 15, lineHeight: 25 },
  error: { marginHorizontal: 24, padding: 16, borderRadius: 16, backgroundColor: myRoomColors.page },
  empty: { flex: 1, justifyContent: 'center', alignItems: 'center', gap: 16, padding: 24 },
  emptyIcon: { width: 64, height: 64, borderRadius: 32, backgroundColor: myRoomColors.page, alignItems: 'center', justifyContent: 'center' },
  emptyTitle: { color: myRoomColors.ink, fontSize: 18, lineHeight: 26, fontWeight: '700', textAlign: 'center' },
  footer: { padding: 24 },
  supportFooter: { paddingHorizontal: 24, paddingTop: 16, gap: 12, borderTopWidth: 1, borderTopColor: myRoomColors.line },
});
