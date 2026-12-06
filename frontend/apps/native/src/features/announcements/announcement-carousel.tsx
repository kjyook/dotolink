import { useEffect, useRef } from 'react';
import {
  AccessibilityInfo, FlatList, Image, Modal, Pressable, ScrollView, StyleSheet, View,
  findNodeHandle, useWindowDimensions, type ListRenderItemInfo,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import type { AnnouncementSummary } from '@pinpop/shared/announcements';
import { Text } from '../../components/ui/text';
import type { AutomaticAnnouncementSnapshot } from './automatic-controller';
import { announcementPaginationWindow, publicationKey } from './publication';
import { announcementFrameSvg, announcementRopeSvg } from './signboard-art';
import { translateText } from '../../components/ui/localization';

const category: Record<string, string> = { GENERAL: '일반', UPDATE: '업데이트', MAINTENANCE: '점검 안내', INCIDENT: '장애 안내' };
export interface AnnouncementCarouselProps {
  readonly snapshot: AutomaticAnnouncementSnapshot;
  readonly visible: boolean;
  readonly reducedMotion: boolean;
  readonly onSelect: (index: number) => void;
  readonly onConfirm: () => void;
  readonly onRetry: () => void;
  readonly onClose: () => void;
  readonly onModalDismissed: () => void;
  readonly onModalShown?: () => void;
  readonly canAct: () => boolean;
}

/** Native text and paging over a vector signboard; no bitmap frame or body image. */
export function AnnouncementCarousel(props: AnnouncementCarouselProps) {
  const { snapshot, visible } = props;
  const { width, height, fontScale } = useWindowDimensions();
  const insets = useSafeAreaInsets();
  const boardWidth = Math.max(180, Math.min(340, width - insets.left - insets.right - 40));
  const paperWidth = boardWidth - 30;
  const scale = Math.max(1, fontScale);
  const headerHeight = Math.max(44, 44 * scale);
  const actionHeight = Math.max(48, 20 * scale + 28);
  const minimumHeight = headerHeight + actionHeight + 160 + 12 + 38 + 36 + (snapshot.items.length > 1 ? 48 : 0);
  const boardHeight = Math.max(minimumHeight, Math.min(600, height - insets.top - insets.bottom - 96));
  const current = snapshot.items[snapshot.index];
  const key = current ? publicationKey(current) : '';
  const single = snapshot.items.length <= 1;
  const paperHeight = Math.max(160, boardHeight - headerHeight - actionHeight - 50 - (single ? 36 : 84));
  const pager = useRef<FlatList<AnnouncementSummary>>(null);
  const heading = useRef<View>(null);
  const shown = useRef(false);
  const focusedKey = useRef<string | null>(null);
  const live = useRef(props);
  live.current = props;
  const currentEvent = () => live.current.visible && props.canAct()
    && publicationKey(live.current.snapshot.items[live.current.snapshot.index] ?? { id: '', publishedAt: '' }) === key;
  const focus = () => {
    if (!shown.current || !currentEvent() || focusedKey.current === key) return;
    const handle = findNodeHandle(heading.current);
    if (handle !== null) { focusedKey.current = key; AccessibilityInfo.setAccessibilityFocus(handle); }
  };
  useEffect(() => {
    if (!visible) { shown.current = false; focusedKey.current = null; return; }
    pager.current?.scrollToOffset({ offset: paperWidth * snapshot.index, animated: false });
    if (shown.current) focus();
  }, [key, snapshot.index, paperWidth, visible]); // A removed preceding candidate can shift the same publication.
  const select = (index: number, animate: boolean) => {
    if (!currentEvent() || snapshot.confirming) return;
    const next = Math.max(0, Math.min(snapshot.items.length - 1, index));
    props.onSelect(next);
    if (animate) pager.current?.scrollToOffset({ offset: next * paperWidth, animated: !props.reducedMotion });
    if (next !== snapshot.index) AccessibilityInfo.announceForAccessibility(translateText(`공지 ${next + 1}, 총 ${snapshot.items.length}개`));
  };
  const renderSlide = ({ item, index }: ListRenderItemInfo<AnnouncementSummary>) => {
    const selected = index === snapshot.index;
    const detail = snapshot.details[publicationKey(item)];
    const failed = snapshot.contentErrors[publicationKey(item)];
    return (
      <View style={[styles.slide, { width: paperWidth, height: paperHeight - 2 }]} accessibilityElementsHidden={!selected}
        importantForAccessibility={selected ? 'auto' : 'no-hide-descendants'} pointerEvents={selected ? 'auto' : 'none'}>
        <ScrollView key={publicationKey(item)} style={styles.bodyScroller} nestedScrollEnabled directionalLockEnabled bounces={false}
          testID={selected ? 'announcement-body-scroll' : undefined} contentContainerStyle={styles.paperContent}>
          <View testID={selected ? 'announcement-metadata' : undefined} style={styles.metadata}
            accessible={false} accessibilityElementsHidden importantForAccessibility="no-hide-descendants">
            <View testID={selected ? 'announcement-category' : undefined} style={styles.chip}>
              <Text style={styles.chipText}>{category[item.category]}</Text>
            </View>
            <Text style={styles.date}>{item.publishedAt.slice(0, 10).replaceAll('-', '.')}</Text>
          </View>
          <View ref={selected ? heading : undefined} onLayout={selected ? focus : undefined} accessible accessibilityRole="header" accessibilityLabel={`${item.title}. ${translateText(String(category[item.category]))}. ${translateText(`발행일 ${item.publishedAt.slice(0, 10)}.`)}`}>
            <Text testID={selected ? 'announcement-title' : undefined} style={styles.title} translate={false}>{item.title}</Text>
          </View>
          {detail ? <Text selectable translate={false} testID={selected ? 'announcement-body' : undefined} style={styles.body}
            accessibilityLabel={`${detail.body}\n${translateText(`공지 ${index + 1}, 총 ${snapshot.items.length}개`)}`}>{detail.body}</Text> :
            <View accessibilityLiveRegion="polite" style={styles.contentStatus}>
              <Text style={styles.body}>{failed ? '공지 내용을 불러오지 못했어요. 다시 시도해 주세요.' : '공지 내용을 불러오고 있어요.'}</Text>
              {failed && selected ? <Pressable style={styles.retry} accessibilityRole="button" accessibilityLabel={translateText('공지 내용 다시 불러오기')}
                onPress={() => { if (currentEvent()) props.onRetry(); }}><Text style={styles.retryText}>다시 시도</Text></Pressable> : null}
            </View>}
        </ScrollView>
      </View>
    );
  };
  const { SvgXml } = require('react-native-svg') as typeof import('react-native-svg');
  const enabled = !!current && !!snapshot.details[key] && !snapshot.confirming;
  return (
    <Modal visible={visible} transparent presentationStyle="overFullScreen" animationType="none" statusBarTranslucent
      onShow={() => { if (currentEvent()) { shown.current = true; props.onModalShown?.(); focus(); } }} onRequestClose={() => { if (currentEvent()) props.onClose(); }} onDismiss={props.onModalDismissed}>
      <View style={styles.overlay} testID="announcement-modal" accessibilityViewIsModal
        onAccessibilityEscape={() => { if (currentEvent()) props.onClose(); }}>
        <ScrollView bounces={false} contentContainerStyle={[styles.viewport, {
          paddingTop: insets.top + 12, paddingBottom: insets.bottom + 12,
          paddingLeft: insets.left + 20, paddingRight: insets.right + 20,
        }]} testID="announcement-board-scroll">
          <View style={{ width: boardWidth, paddingTop: 64 }}>
            <View pointerEvents="none" accessible={false} accessibilityElementsHidden style={styles.rope}>
              <SvgXml xml={announcementRopeSvg} width={boardWidth} height={108} />
            </View>
            <View testID="announcement-board" style={[styles.board, { minHeight: boardHeight }]}>
              <View pointerEvents="none" accessible={false} accessibilityElementsHidden style={StyleSheet.absoluteFill}>
                <SvgXml xml={announcementFrameSvg} width={boardWidth} height="100%" />
              </View>
              <View style={[styles.header, { minHeight: headerHeight }]}>
                <Image source={require('../../../assets/map-theme/pinpop-saved-place-acorn-round-badge.png')}
                  resizeMode="contain" accessible={false} style={styles.acorn} />
                <View style={styles.headerText}>
                  <Text style={styles.heading}>도토링크 소식</Text>
                  <Text style={styles.subtitle}>새로운 소식을 만나보세요</Text>
                </View>
                <Pressable style={styles.close} testID="announcement-close" accessibilityRole="button" accessibilityLabel={translateText('공지 닫기')}
                  onPress={() => { if (currentEvent()) props.onClose(); }}>
                  <Text allowFontScaling={false} style={styles.closeText}>×</Text>
                </Pressable>
              </View>
              <View style={[styles.paper, { height: paperHeight }]}>
                <FlatList ref={pager} data={snapshot.items} renderItem={renderSlide} keyExtractor={publicationKey}
                  horizontal pagingEnabled directionalLockEnabled nestedScrollEnabled bounces={false}
                  showsHorizontalScrollIndicator={false} scrollEnabled={visible && !single && !snapshot.confirming}
                  initialNumToRender={3} maxToRenderPerBatch={3} windowSize={3} extraData={snapshot}
                  getItemLayout={(_data, index) => ({ length: paperWidth, offset: paperWidth * index, index })}
                  testID="announcement-carousel" style={styles.pager}
                  accessibilityLabel={translateText('공지 캐러셀')} accessibilityRole={single ? undefined : 'adjustable'}
                  accessibilityValue={snapshot.items.length ? { min: 1, max: snapshot.items.length, now: snapshot.index + 1 } : undefined}
                  accessibilityActions={single ? undefined : [{ name: 'increment', label: translateText('다음 공지') }, { name: 'decrement', label: translateText('이전 공지') }]}
                  onAccessibilityAction={event => {
                    if (event.nativeEvent.actionName === 'increment') select(snapshot.index + 1, true);
                    if (event.nativeEvent.actionName === 'decrement') select(snapshot.index - 1, true);
                  }}
                  onMomentumScrollEnd={event => select(Math.round(event.nativeEvent.contentOffset.x / paperWidth), false)} />
              </View>
              {!single ? <View testID="announcement-indicators" pointerEvents="none" accessible={false} accessibilityElementsHidden
                importantForAccessibility="no-hide-descendants" style={styles.indicators}>
                {announcementPaginationWindow(snapshot.index, snapshot.items.length).map(index =>
                  <View key={index} testID={`announcement-indicator-${index}`} style={[styles.dot, index === snapshot.index && styles.dash]} />)}
              </View> : null}
              {snapshot.confirmationError ? <Text accessibilityLiveRegion="polite" style={styles.confirmationError}>
                확인 기록을 저장하지 못했어요. 다시 눌러 주세요.
              </Text> : null}
              <Pressable testID="announcement-confirm" accessibilityRole="button" accessibilityLabel={translateText('확인했어요')}
                accessibilityState={{ disabled: !enabled, busy: snapshot.confirming }} disabled={!enabled}
                style={[styles.confirm, { minHeight: actionHeight }, !enabled && styles.disabled]}
                onPress={() => { if (enabled && currentEvent()) props.onConfirm(); }}>
                <Text style={styles.confirmText} accessibilityLiveRegion="polite">{snapshot.confirming ? '확인 기록 저장 중' : '확인했어요'}</Text>
              </Pressable>
            </View>
          </View>
        </ScrollView>
      </View>
    </Modal>
  );
}
const styles = StyleSheet.create({
  overlay: { flex: 1, backgroundColor: 'rgba(38,51,41,0.62)' },
  viewport: { flexGrow: 1, alignItems: 'center', justifyContent: 'flex-start' },
  rope: { position: 'absolute', top: 0, left: 0 },
  board: { width: '100%', paddingTop: 12, paddingHorizontal: 14, paddingBottom: 38, gap: 12 },
  header: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  acorn: { width: 36, height: 36 }, headerText: { flex: 1, gap: 2 },
  heading: { fontSize: 20, lineHeight: 28, fontWeight: '700', color: '#4B342A' },
  subtitle: { fontSize: 11, lineHeight: 16, color: '#4B342A' },
  close: { width: 44, minHeight: 44, alignItems: 'center', justifyContent: 'center' },
  closeText: { fontSize: 30, lineHeight: 32, color: '#4B342A', textAlign: 'center', includeFontPadding: false },
  paper: { minHeight: 160, borderRadius: 12, backgroundColor: '#FFFDF8', borderColor: '#E6CEAA', borderWidth: 1, overflow: 'hidden' },
  pager: { flex: 1 }, slide: {}, bodyScroller: { flex: 1 }, paperContent: { padding: 20, gap: 12 },
  metadata: { flexDirection: 'row', alignItems: 'center', flexWrap: 'wrap', gap: 8 },
  chip: { minHeight: 24, paddingHorizontal: 12, paddingVertical: 3, borderRadius: 6, backgroundColor: '#EAEDE2', alignItems: 'center', justifyContent: 'center' },
  chipText: { fontSize: 12, lineHeight: 18, fontWeight: '700', color: '#4B342A', textAlign: 'center', textAlignVertical: 'center', includeFontPadding: false },
  date: { fontSize: 12, lineHeight: 18, color: '#8A7664' },
  title: { fontSize: 22, lineHeight: 30, fontWeight: '700', color: '#4B342A' },
  body: { fontSize: 16, lineHeight: 25, color: '#4B342A' }, contentStatus: { gap: 16 },
  retry: { minHeight: 44, minWidth: 44, padding: 12, alignItems: 'center', justifyContent: 'center', borderRadius: 9, backgroundColor: '#F2EDE3' },
  retryText: { color: '#4B342A', textAlign: 'center', includeFontPadding: false },
  indicators: { height: 36, flexDirection: 'row', justifyContent: 'center', alignItems: 'center', gap: 8 },
  dot: { width: 6, height: 6, borderRadius: 3, backgroundColor: '#8B8377' }, dash: { width: 24, backgroundColor: '#6B4632' },
  confirm: { borderRadius: 12, backgroundColor: '#4B342A', alignItems: 'center', justifyContent: 'center', paddingHorizontal: 12, paddingVertical: 14 },
  confirmText: { fontSize: 15, lineHeight: 20, fontWeight: '700', color: '#FFFDF8', textAlign: 'center', textAlignVertical: 'center', includeFontPadding: false },
  disabled: { opacity: 0.6 }, confirmationError: { color: '#4B342A', fontSize: 13, lineHeight: 20 },
});
