import { CheckboxMark } from '../../components/ui/checkbox-mark';
import { useEffect, useRef, useState, useSyncExternalStore } from 'react';
import {
  AccessibilityInfo, Clipboard, FlatList, KeyboardAvoidingView, Modal, Platform,
  Pressable, ScrollView, StyleSheet, TextInput, View, findNodeHandle, useWindowDimensions,
} from 'react-native';
import { Image } from 'expo-image';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { nativeLightTokens, resolveNativeKakaoOtfFamily } from '@pinpop/design-system/native';
import type { naverBookmarkImportContract } from '@pinpop/shared';
import { Button, Text } from '../../components/ui';
import type { NaverImportController } from './import-controller';
import { displayLocale, translateText } from '../../components/ui/localization';

const icons = {
  close: { source: () => require('../../../assets/naver-bookmark-import/close.svg'), size: 22 },
  link: { source: () => require('../../../assets/naver-bookmark-import/link.svg'), size: 20 },
  largeLink: { source: () => require('../../../assets/naver-bookmark-import/link-large.svg'), size: 28 },
  pin: { source: () => require('../../../assets/naver-bookmark-import/pin.svg'), size: 18 },
  disabledPin: { source: () => require('../../../assets/naver-bookmark-import/pin-disabled.svg'), size: 18 },
  check: { source: () => require('../../../assets/naver-bookmark-import/check.svg'), size: 15 },
} as const;

const colors = nativeLightTokens.color;
// Keep one extra code unit so validation can reject an oversized paste.
const inputCaptureLimit = 2048 + 1;
const shareLinkExample = '[네이버지도] 목록이름 https://naver.me/…';
const palette = {
  warm: '#F5F1E9',
  soft: '#EDE7DD',
  outline: '#DCCFC0',
  success: '#237566',
  scrim: 'rgba(30, 27, 24, 0.32)',
};

function Icon({ name }: { name: keyof typeof icons }) {
  const icon = icons[name];
  return (
    <View accessible={false} style={[styles.icon, { width: icon.size, height: icon.size }]}>
      <Image
        accessible={false}
        source={icon.source()}
        contentFit="contain"
        style={{ width: icon.size, height: icon.size }}
      />
    </View>
  );
}

function Checkbox({ selected, disabled, mixed }: { selected: boolean; disabled?: boolean; mixed?: boolean }) {
  return (
    <CheckboxMark checked={selected} mixed={mixed} disabled={disabled} />
  );
}

/** 행의 둘째 줄. 주소는 콘텐츠라서 그대로 두고 안내 문구만 표시 언어로 바꾼다. */
function itemReason(item: naverBookmarkImportContract.NaverImportItem) {
  switch (item.reason) {
    case 'ADDRESS_ONLY': return translateText('주소로만 저장된 핀이에요');
    case 'UNAVAILABLE': return translateText('현재 가져올 수 없는 장소예요');
    case 'FIELD_UNVERIFIED':
    case 'MISMATCHED':
    case 'NO_UNIQUE_MATCH': return translateText('장소를 다시 확인해야 해요');
    default: return item.address ?? translateText('주소를 확인하지 못했어요');
  }
}

const statusLabels: Record<string, string> = {
  SAVED: '저장됨', ALREADY_SAVED: '이미 저장됨', NEEDS_CHECK: '확인 필요',
  REJECTED: '재시도', NOT_ATTEMPTED: '미시작', UNKNOWN: '결과 확인 필요',
};

function PlaceRow({ item, selected, selecting, locked, status, onPress }: {
  item: naverBookmarkImportContract.NaverImportItem; selected: boolean; selecting: boolean; locked: boolean;
  status?: string; onPress(): void;
}) {
  const disabled = item.itemToken === null || locked;
  const saved = status === '저장됨' || status === '이미 저장됨';
  return (
    <Pressable
      accessibilityRole={selecting ? 'checkbox' : undefined}
      accessibilityState={selecting ? { checked: selected, disabled } : undefined}
      accessibilityLabel={selecting ? `${item.name}, ${itemReason(item)}` : undefined}
      disabled={!selecting || disabled}
      onPress={onPress}
      style={[styles.row, selecting && selected && styles.selectedRow]}
    >
      <View style={styles.pin}><Icon name={item.itemToken === null ? 'disabledPin' : 'pin'} /></View>
      <View style={styles.rowBody}>
        <Text textRole="label" style={item.itemToken === null && styles.meta} translate={false}>{item.name}</Text>
        <Text style={styles.meta} translate={false}>{itemReason(item)}</Text>
        {selecting && status && <Text style={styles.meta}>{status}</Text>}
      </View>
      {selecting ? <Checkbox selected={selected} disabled={item.itemToken === null} /> :
        <Text style={[styles.status, saved && styles.success]}>{status ?? '미시작'}</Text>}
    </Pressable>
  );
}

export function NaverImportSheet({ controller, onViewArchive, restoreFocus }: {
  controller: NaverImportController; onViewArchive(): void; restoreFocus(): void;
}) {
  const view = useSyncExternalStore(controller.subscribe, controller.getSnapshot, controller.getSnapshot);
  const inputEmpty = view.input === '';
  const insets = useSafeAreaInsets();
  const window = useWindowDimensions();
  const titleRef = useRef<View>(null);
  const [clock, setClock] = useState(Date.now);
  useEffect(() => {
    if (view.retryAt === null) return;
    setClock(Date.now());
    const handle = setTimeout(() => setClock(Date.now()), Math.max(0, view.retryAt - Date.now()));
    return () => clearTimeout(handle);
  }, [view.retryAt]);

  const retryLocked = view.retryAt !== null && view.retryAt > clock;
  const snapshot = view.snapshot;
  const partial = snapshot?.selectionScope === 'OBSERVED_ROWS';
  const hasList = snapshot !== null && snapshot.selectionScope !== 'NONE';
  const selecting = view.phase === 'list' || (view.phase === 'loading' && hasList);
  const saving = view.phase === 'saving';
  const result = view.phase === 'result';
  const selected = new Set(view.selected);
  const count = (status: string) => view.selected.filter((id) => view.outcomes[id] === status).length;
  const created = count('SAVED');
  const existing = count('ALREADY_SAVED');
  const saved = created + existing;
  const unknown = view.selected.some((id) => view.outcomes[id] === 'UNKNOWN');
  const unstarted = count('NOT_ATTEMPTED');
  const failed = count('REJECTED');
  const retryCount = failed + unstarted;
  const complete = result && saved === view.selected.length;
  const eligible = snapshot?.items.filter((item) => item.itemToken !== null).length ?? 0;
  const rows = selecting ? snapshot?.items ?? [] : snapshot?.items.filter((item) => selected.has(item.itemId)) ?? [];
  const partialCount = snapshot?.reportedCount === null
    ? `${snapshot?.collectedCount ?? 0}곳을 불러왔어요`
    : `${snapshot?.reportedCount ?? 0}곳 중 ${snapshot?.collectedCount ?? 0}곳을 불러왔어요`;
  const partialExplanation = snapshot?.reportedCount === null ? '전체 개수는 확인하지 못했어요.' : '일부 장소가 빠져 있어요.';
  const title = view.phase === 'entry' ? '네이버 장소 가져오기'
    : view.phase === 'error' ? '이 목록을 열 수 없어요'
    : saving ? '보관함에 담고 있어요'
    : result ? `${saved}곳을 보관함에 담았어요`
    : selecting ? '가져올 장소를 골라주세요' : '목록을 불러오고 있어요';
  // 목록 이름은 사용자가 지은 콘텐츠라서 그대로 두고 나머지만 표시 언어로 바꾼다.
  const subtitle = view.phase === 'entry' ? translateText('모아둔 장소를 보관함으로 가져와요.')
    : view.phase === 'error' ? view.message && translateText(view.message)
    : selecting ? [snapshot?.listTitle, partial ? null : translateText(`전체 ${snapshot?.collectedCount ?? 0}곳`)].filter(Boolean).join(' · ')
    : translateText(saving ? `선택한 ${view.selected.length}곳 중 ${saved}곳 저장 완료`
    : result ? complete ? '보관함에서 바로 확인할 수 있어요.'
      : unknown ? '저장 결과를 먼저 확인해 주세요.' : `${view.selected.length - saved}곳은 저장하지 못했어요.`
    : '불러온 장소에서 원하는 곳을 고를 수 있어요.');
  const layoutHeight = selecting ? (partial ? 780 : 730) : saving || (result && !complete) ? 650
    : result ? 580 : view.phase === 'loading' ? 540 : view.phase === 'error' ? 520 : 500;
  const close = () => {
    controller.close();
    requestAnimationFrame(restoreFocus);
  };
  const paste = async () => {
    const captured = controller.getSnapshot();
    try {
      const value = await Clipboard.getString();
      if (controller.getSnapshot() === captured) controller.editInput(value.slice(0, inputCaptureLimit));
    } catch { /* The input remains available for manual paste. */ }
  };

  return (
    <Modal
      transparent visible={view.open} animationType="slide" onRequestClose={close}
      onShow={() => {
        const handle = findNodeHandle(titleRef.current);
        if (handle !== null) AccessibilityInfo.setAccessibilityFocus(handle);
      }}
      onDismiss={restoreFocus}
    >
      <KeyboardAvoidingView style={styles.scrim} behavior={Platform.OS === 'ios' ? 'padding' : 'height'}>
        <Pressable accessibilityElementsHidden importantForAccessibility="no-hide-descendants" accessible={false} onPress={close} style={StyleSheet.absoluteFill} />
        <View
          accessibilityViewIsModal
          style={[styles.sheet, {
            height: Math.min(layoutHeight + Math.max(0, insets.bottom - 24), window.height - Math.max(12, insets.top + 12)),
            paddingBottom: Math.max(24, insets.bottom),
          }]}
        >
          <View style={styles.handle} accessible={false} />
          <View style={styles.header}>
            <View ref={titleRef} accessible accessibilityRole="header" accessibilityLabel={translateText(title)} style={styles.headerTitle}>
              <Text style={styles.title} lineBreakStrategyIOS="hangul-word" textBreakStrategy="balanced">{title}</Text>
            </View>
            <Pressable accessibilityRole="button" accessibilityLabel={translateText('닫기')} onPress={close} style={styles.close}>
              <Icon name="close" />
            </Pressable>
          </View>
          {!!subtitle && <Text style={styles.subtitle} accessibilityLiveRegion="polite" translate={false}>{subtitle}</Text>}

          {partial && (selecting || saving || result) && (
            <View style={styles.partial}>
              <Text textRole="label" style={styles.brand}>{partialCount}</Text>
              <Text style={styles.meta}>{partialExplanation}</Text>
              {selecting && (
                <View style={styles.reload}>
                  <Button variant="secondary" label="목록 다시 불러오기"
                    disabled={view.phase === 'loading' || retryLocked} onPress={() => void controller.load()} />
                </View>
              )}
            </View>
          )}
          {selecting && rows.length > 0 && (
            <View style={styles.selectionBar}>
              <Pressable
                accessibilityRole="checkbox"
                accessibilityState={{ checked: selected.size > 0 && selected.size < eligible ? 'mixed' : eligible > 0 && selected.size === eligible,
                  disabled: view.phase !== 'list' || eligible === 0 }}
                disabled={view.phase !== 'list' || eligible === 0}
                onPress={() => controller.toggleAll()}
                style={styles.selectAll}
              >
                <Checkbox selected={eligible > 0 && selected.size === eligible} mixed={selected.size > 0 && selected.size < eligible} />
                <Text style={styles.selectLabel}>{partial ? '불러온 곳 전체 선택' : '전체 선택'}</Text>
              </Pressable>
              <Text textRole="label" style={styles.selectionCount} accessibilityLiveRegion="polite">{selected.size}곳 선택</Text>
            </View>
          )}
          {saving && (
            <View style={styles.progress}>
              <View accessibilityRole="progressbar" accessibilityValue={{ min: 0, max: view.selected.length, now: saved }} style={styles.track}>
                <View style={[styles.fill, { width: `${saved * 100 / Math.max(1, view.selected.length)}%` }]} />
              </View>
              <Text style={styles.meta}>선택한 장소를 확인해 저장하고 있어요.</Text>
            </View>
          )}
          {result && (
            <Text style={styles.meta}>
              {[`새로 저장 ${created}곳`, `이미 저장 ${existing}곳`,
                failed > 0 && `저장 실패 ${failed}곳`, unstarted > 0 && `미시작 ${unstarted}곳`,
                count('NEEDS_CHECK') > 0 && `장소 확인 필요 ${count('NEEDS_CHECK')}곳`,
                unknown && `저장 결과 확인 필요 ${count('UNKNOWN')}곳`].filter(Boolean).join(' · ')}
            </Text>
          )}
          {result && !complete && (
            <View style={styles.notice}>
              <Text style={styles.subtitle}>{unknown ? '이전에 보낸 요청의 저장 결과를 확인할 수 있어요.' :
                retryCount > 0 ? '저장된 장소는 그대로 두고\n실패하거나 미시작인 장소만 다시 시도할 수 있어요.' : '확인이 필요한 장소는 네이버 지도에서 확인해 주세요.'}</Text>
            </View>
          )}
          {view.phase !== 'error' && view.message && <Text style={styles.message} accessibilityLiveRegion="polite">{view.message}</Text>}
          {retryLocked && <Text style={styles.meta}>다시 시도할 수 있는 시각 {new Date(view.retryAt!).toLocaleTimeString(displayLocale(), { hour: '2-digit', minute: '2-digit' })}</Text>}

          {view.phase === 'entry' ? (
            <ScrollView style={styles.body} keyboardShouldPersistTaps="handled">
              <View style={styles.notice}>
                <Text style={styles.subtitle}>네이버 지도에서 저장 목록을 열고{`\n`}공유 → 링크 복사로 링크를 가져와 주세요.</Text>
              </View>
              <Text textRole="label" style={styles.linkLabel}>공유 링크</Text>
              <View style={styles.linkField}>
                <Icon name="link" />
                <View style={styles.inputContainer}>
                  <TextInput
                    accessibilityLabel={translateText('네이버 지도 공유 링크')} accessibilityHint={inputEmpty ? translateText(shareLinkExample) : undefined}
                    autoCapitalize="none" autoCorrect={false}
                    multiline onChangeText={(value) => controller.editInput(value.slice(0, inputCaptureLimit))}
                    style={[styles.input, {
                      fontFamily: resolveNativeKakaoOtfFamily(Platform.OS === 'ios' ? 'ios' : 'android', '400'),
                    }]} value={view.input}
                  />
                  {inputEmpty && (
                    <View
                      pointerEvents="none" accessibilityElementsHidden importantForAccessibility="no-hide-descendants"
                      style={[StyleSheet.absoluteFill, styles.placeholderOverlay]}
                    >
                      <Text color="contentSecondary" numberOfLines={1} style={styles.placeholder}>{shareLinkExample}</Text>
                    </View>
                  )}
                </View>
                <Pressable accessibilityRole="button" accessibilityLabel={translateText('붙여넣기')} onPress={() => void paste()} style={styles.paste}>
                  <Text textRole="label" style={styles.pasteLabel}>붙여넣기</Text>
                </Pressable>
              </View>
              <Text style={styles.fieldHint}>네이버 지도에서 복사한 내용을 목록 이름까지 그대로 붙여넣어 주세요.</Text>
            </ScrollView>
          ) : view.phase === 'error' ? (
            <View style={styles.errorBody}>
              <View style={styles.errorIcon}><Icon name="largeLink" /></View>
              <Text style={styles.centerMeta}>공유 가능한 저장 목록의{`\n`}링크를 다시 붙여넣어 주세요.</Text>
            </View>
          ) : view.phase === 'loading' && !hasList ? (
            <View style={styles.body} accessibilityElementsHidden importantForAccessibility="no-hide-descendants">
              {[0, 1, 2].map((id) => <View style={[styles.row, styles.skeletonRow]} key={id}>
                <View style={styles.skeletonIcon} /><View style={styles.skeletonBody}><View style={styles.skeletonTitle} /><View style={styles.skeletonAddress} /></View>
              </View>)}
            </View>
          ) : (
            <FlatList
              style={styles.body} data={rows} keyExtractor={(item) => item.itemId}
              initialNumToRender={8} maxToRenderPerBatch={12} windowSize={5}
              ListEmptyComponent={<Text style={styles.centerMeta}>저장된 장소가 없어요.</Text>}
              renderItem={({ item }) => <PlaceRow item={item} selecting={selecting} selected={selected.has(item.itemId)}
                locked={view.phase !== 'list'} onPress={() => controller.toggle(item.itemId)}
                status={statusLabels[view.outcomes[item.itemId] ?? ''] ?? ((view.currentItem === item.itemId || view.checkingItem === item.itemId) ? '확인 중' : undefined)} />}
              ItemSeparatorComponent={() => <View style={styles.separator} />}
            />
          )}

          <View style={styles.footer}>
            {view.phase === 'entry' ? <Button size="lg" label="목록 불러오기" disabled={view.input.trim() === '' || retryLocked} onPress={() => void controller.load()} />
              : view.phase === 'error' ? <>
                <Button size="lg" label={snapshot ? '목록 다시 불러오기' : '다른 링크 붙여넣기'}
                  disabled={retryLocked && snapshot !== null} onPress={() => snapshot ? void controller.load() : controller.editLink()} />
                <Button variant="tertiary" label="닫기" onPress={close} />
              </> : view.phase === 'loading' && !selecting ? <Button size="lg" disabled label="불러오는 중" />
              : selecting ? <>
                {(partial || eligible < rows.length) && <Text style={styles.meta}>{partial
                  ? '불러온 장소 중 선택한 곳만 저장해요.' : `가져올 수 없는 ${rows.length - eligible}곳은 선택할 수 없어요.`}</Text>}
                <Button size="lg" label={`선택한 ${selected.size}곳 저장`} disabled={selected.size === 0 || view.phase !== 'list'} onPress={() => void controller.save()} />
              </> : saving ? <>
                <Button size="lg" disabled label={`저장 중 · ${saved} / ${selected.size}`} />
                <Button variant="tertiary" label="잠시 멈추기" onPress={() => controller.pause()} />
              </> : complete ? <Button size="lg" label="보관함에서 보기" onPress={() => { close(); onViewArchive(); }} />
              : <>
                {(unknown || retryCount > 0) && <Button size="lg" disabled={retryLocked} label={unknown ? '저장 결과 확인' : `${retryCount}곳 다시 시도`} onPress={() => void controller.save()} />}
                <Button variant="tertiary" label="닫기" onPress={close} />
              </>}
          </View>
        </View>
      </KeyboardAvoidingView>
    </Modal>
  );
}

const styles = StyleSheet.create({
  scrim: { flex: 1, justifyContent: 'flex-end', backgroundColor: palette.scrim },
  sheet: { alignSelf: 'center', width: '100%', maxWidth: 560, backgroundColor: colors.surface,
    borderTopLeftRadius: 24, borderTopRightRadius: 24, paddingHorizontal: 20, paddingTop: 12 },
  handle: { alignSelf: 'center', width: 36, height: 4, borderRadius: 2, backgroundColor: palette.outline, marginBottom: 12 },
  header: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  headerTitle: { flex: 1 },
  title: { fontSize: 21, lineHeight: 28, fontWeight: '700' },
  close: { width: 44, minHeight: 44, alignItems: 'center', justifyContent: 'center', flexShrink: 0 },
  subtitle: { color: colors.contentSecondary, fontSize: 13, lineHeight: 19 },
  body: { flex: 1, minHeight: 0, marginTop: 12 },
  footer: { gap: 8, marginTop: 12 },
  row: { minHeight: 73, borderWidth: 1, borderColor: palette.outline, borderRadius: 16,
    flexDirection: 'row', alignItems: 'center', gap: 12, paddingHorizontal: 14, paddingVertical: 10 },
  selectedRow: { backgroundColor: palette.warm },
  rowBody: { flex: 1, minWidth: 0, gap: 3 },
  pin: { width: 32, height: 32, borderRadius: 13, backgroundColor: palette.soft,
    alignItems: 'center', justifyContent: 'center', flexShrink: 0 },
  icon: { alignItems: 'center', justifyContent: 'center', flexShrink: 0 },
  separator: { height: 8 },
  checkbox: { width: 22, height: 22, borderRadius: 11, borderWidth: 1, borderColor: palette.outline,
    alignItems: 'center', justifyContent: 'center', flexShrink: 0 },
  checkboxSelected: { backgroundColor: colors.primary, borderColor: colors.primary },
  checkboxDisabled: { backgroundColor: palette.soft },
  dash: { backgroundColor: colors.surface, width: 10, height: 2, borderRadius: 1 },
  meta: { fontSize: 12, lineHeight: 17, color: colors.contentSecondary },
  centerMeta: { textAlign: 'center', color: colors.contentSecondary },
  message: { marginTop: 8, color: colors.primary, fontSize: 12, lineHeight: 17 },
  status: { fontSize: 12, fontWeight: '700', color: colors.primary, maxWidth: '34%', textAlign: 'right' },
  success: { color: palette.success },
  brand: { color: colors.primary },
  selectionBar: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', gap: 8, marginTop: 8 },
  selectAll: { flex: 1, minHeight: 44, flexDirection: 'row', alignItems: 'center', gap: 8 },
  selectLabel: { flexShrink: 1, fontSize: 13 },
  selectionCount: { textAlign: 'right', color: colors.primary, maxWidth: '40%' },
  partial: { marginTop: 12, borderRadius: 12, backgroundColor: palette.soft, padding: 12, gap: 3 },
  reload: { marginTop: 8 },
  notice: { borderRadius: 12, padding: 12, backgroundColor: palette.warm, marginBottom: 8 },
  linkLabel: { marginBottom: 8, fontSize: 12, color: colors.primary },
  linkField: { minHeight: 50, borderRadius: 16, borderWidth: 1, borderColor: palette.outline,
    flexDirection: 'row', alignItems: 'center', gap: 10, paddingHorizontal: 14, backgroundColor: palette.warm },
  inputContainer: { flex: 1 },
  input: { minHeight: 44, maxHeight: 88, color: colors.contentPrimary, fontSize: 14 },
  placeholderOverlay: { justifyContent: 'center' },
  placeholder: { fontSize: 14, lineHeight: 20 },
  paste: { minHeight: 44, minWidth: 44, justifyContent: 'center', alignItems: 'flex-end', flexShrink: 0 },
  pasteLabel: { color: colors.primary, fontSize: 12 },
  fieldHint: { marginTop: 8, color: colors.contentSecondary, fontSize: 12 },
  errorBody: { flex: 1, alignItems: 'center', justifyContent: 'center', gap: 8 },
  errorIcon: { width: 64, height: 64, borderRadius: 32, backgroundColor: palette.warm, alignItems: 'center', justifyContent: 'center' },
  skeletonRow: { marginBottom: 12 },
  skeletonIcon: { width: 32, height: 32, borderRadius: 16, backgroundColor: palette.soft },
  skeletonBody: { flex: 1, gap: 10 },
  skeletonTitle: { height: 12, width: '48%', borderRadius: 6, backgroundColor: palette.soft },
  skeletonAddress: { height: 10, width: '72%', borderRadius: 5, backgroundColor: palette.soft },
  progress: { marginTop: 12, gap: 6 },
  track: { height: 6, borderRadius: 3, overflow: 'hidden', backgroundColor: palette.soft },
  fill: { height: 6, borderRadius: 3, backgroundColor: colors.primary },
});
