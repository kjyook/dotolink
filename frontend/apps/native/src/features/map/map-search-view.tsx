import {IdentityChoiceSheet} from './identity-choice-sheet';
import { useEffect, useRef, useState, useSyncExternalStore, type ReactNode } from 'react';
import {
  AccessibilityInfo,
  Animated,
  useWindowDimensions,
  Image,
  Keyboard,
  Platform,
  Pressable,
  ScrollView,
  StyleSheet,
  TextInput,
  View,
} from 'react-native';
import { Text } from '../../components/ui';
import { floatingActionShadow } from '../../components/ui/floating-action-shadow';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { AppOverlayPortal } from '../../components/layout/app-overlay-layer';
import { RAISED_NAVIGATION_ACTION_OFFSET } from '../../components/layout/primary-navigation-items';
import wordmark from '../../../assets/app-launch/wordmark.png';
import { PlaceSheetIcon } from './place-sheet-icon';
import { MapControlIcon } from './map-control-icon';
import { nativeLightTokens, resolveNativeKakaoOtfFamily } from '@pinpop/design-system/native';
import { MapSearchNoticeToast } from './notice-toast';
import type { NativeMapSearchSession } from './map-search-controller';
import { displayLocale, translateText } from '../../components/ui/localization';

export function MapSearchView({
  session,
  onOpenDetail,
  toolbarTrailing,
  topInset = 0,
  hideIdleSearch = false,
  onSearchExpandedChange,
}: {
  session: NativeMapSearchSession;
  onOpenDetail: (id: string) => void;
  toolbarTrailing?: ReactNode;
  topInset?: number;
  hideIdleSearch?: boolean;
  onSearchExpandedChange?: (expanded: boolean) => void;
}) {
  const state = useSyncExternalStore(session.subscribe, session.snapshot, session.snapshot);
  const selected = state.selected;
  const insets = useSafeAreaInsets();
  const previewVisible =
    state.saveNoticeVisible &&
    (selected ? !state.dropdown : ['unknown', 'pending', 'success'].includes(state.savePhase));
  const canSelectResults = session.canSelectResults();
  const { width, fontScale } = useWindowDimensions();
  const toolbarWidth = Math.max(1, width - 31);
  const [searchExpanded, setSearchExpanded] = useState(
    () => state.dropdown || state.query.length > 0 || session.hasUnresolvedSave(),
  );
  const expansion = useRef<Animated.Value | null>(null);
  if (hideIdleSearch && expansion.current === null) expansion.current = new Animated.Value(searchExpanded ? 1 : 0);
  const reducedMotion = useRef(true);
  useEffect(() => {
    if (!hideIdleSearch) return;
    let current = true;
    void AccessibilityInfo.isReduceMotionEnabled().then(value => { if (current) reducedMotion.current = value; }).catch(() => {});
    const subscription = AccessibilityInfo.addEventListener('reduceMotionChanged', value => { reducedMotion.current = value; });
    return () => { current = false; subscription.remove(); expansion.current?.stopAnimation(); };
  }, [hideIdleSearch]);
  useEffect(() => {
    if (state.dropdown || state.query.length > 0) setSearchExpanded(true);
  }, [state.dropdown, state.query]);
  useEffect(() => {
    if (!hideIdleSearch || !expansion.current) return;
    const animation = Animated.timing(expansion.current, {
      toValue: searchExpanded ? 1 : 0, duration: reducedMotion.current ? 0 : 180, useNativeDriver: false,
    });
    animation.start();
    return () => animation.stop();
  }, [hideIdleSearch, searchExpanded]);
  const showSearchBar = !hideIdleSearch || searchExpanded;
  useEffect(() => {
    onSearchExpandedChange?.(showSearchBar);
    return () => onSearchExpandedChange?.(false);
  }, [onSearchExpandedChange, showSearchBar]);
  const searchInput=useRef<TextInput>(null);
  useEffect(() => {
    if (hideIdleSearch && showSearchBar) searchInput.current?.focus();
  }, [hideIdleSearch, showSearchBar]);
  useEffect(()=>{if(!hideIdleSearch && showSearchBar && state.dropdown && !state.query)searchInput.current?.focus();},
    [hideIdleSearch,showSearchBar,state.dropdown,state.selectionRevision]);
  const cancelSearch = () => {
    Keyboard.dismiss();
    session.clear();
    setSearchExpanded(false);
  };
  const close = () => {
    Keyboard.dismiss();
    session.clear();
  };
  const closeButton = (label: string) => (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={translateText(label)}
      onPress={close}
      style={styles.panelClose}
    >
      <Text style={{ fontSize: 22, color: '#6A635A' }}>×</Text>
    </Pressable>
  );
  useEffect(() => {
    if (state.message) AccessibilityInfo.announceForAccessibility(translateText(state.message));
  }, [state.message]);
  useEffect(() => {
    const expiry = state.response?.expiresAt;
    if (!expiry) return;
    const timer = setTimeout(() => session.expire(), Math.max(0, Date.parse(expiry) - Date.now()));
    return () => clearTimeout(timer);
  }, [session, state.response]);
  const searchBar = (
    <View style={styles.bar}>
            <View
              accessible={false}
              accessibilityElementsHidden
              importantForAccessibility="no-hide-descendants"
            >
              <MapControlIcon name="search" />
            </View>
            <TextInput
              ref={searchInput}
              testID="map-search-input"
              accessibilityLabel={translateText('장소명이나 주소 검색')}
              placeholder={translateText('장소명이나 주소로 찾아보세요')}
              placeholderTextColor="#8B8378"
              value={state.query}
              editable={state.savePhase !== 'pending'}
              onChangeText={(text) => session.input(text)}
              onSubmitEditing={() => {
                void session.search();
              }}
              returnKeyType="search"
              autoCorrect={false}
              style={styles.input}
            />
            {session.hasUnresolvedSave() &&
              (!session.isSelectedSaveAttempt() || !state.saveNoticeVisible) && (
                <Pressable
                  accessibilityRole="button"
                  accessibilityLabel={translateText('이전 저장 결과 확인')}
                  onPress={() => {
                    Keyboard.dismiss();
                    session.restoreUnresolvedSave();
                  }}
                  style={styles.receipt}
                >
                  <Text style={styles.retryText}>저장 확인</Text>
                </Pressable>
              )}
            {(state.query.length > 0 || state.dropdown) && (
              <Pressable
                accessibilityRole="button"
                accessibilityLabel={translateText('검색 지우기')}
                onPress={close}
                style={styles.clear}
              >
                <Text style={{ fontSize: 22, color: '#6A635A' }}>×</Text>
              </Pressable>
            )}
          </View>
  );
  return (
    <View testID="map-search-overlay" pointerEvents="box-none" style={styles.overlay}>
      {state.identityCandidate && <IdentityChoiceSheet candidate={state.identityCandidate} onChoose={choice => session.chooseIdentity(choice)} onClose={() => session.cancelIdentity()} />}
      <View style={[styles.searchArea, { top: topInset + 24 }]}>
        <View testID="map-home-toolbar" style={styles.toolbar}>
          {showSearchBar ? (hideIdleSearch ? (
            <Animated.View testID="map-home-expanded-search" style={[styles.expandedToolbar, {
              width: expansion.current!.interpolate({ inputRange: [0, 1], outputRange: [48, toolbarWidth] }),
              marginLeft: expansion.current!.interpolate({ inputRange: [0, 1], outputRange: [Math.max(0, toolbarWidth - 216), 0] }),
            }]}>
              {searchBar}
              <Pressable accessibilityRole="button" accessibilityLabel={translateText('장소 검색 취소')}
                onPress={cancelSearch} style={[styles.cancel, { minWidth: Math.max(48, 28 * fontScale + 16) }]}>
                <Text style={styles.cancelText}>취소</Text>
              </Pressable>
            </Animated.View>
          ) : searchBar) : (
            <Image
              source={wordmark}
              resizeMode="contain"
              accessibilityLabel={translateText('도토링크')}
              style={[styles.wordmark, { width: Math.min(100, Math.max(56, toolbarWidth - 233)),
                height: Math.min(100, Math.max(56, toolbarWidth - 233)) * 0.43 }]}
            />
          )}
          {!showSearchBar ? (
            <View style={styles.toolbarActions}>
              <Pressable accessibilityRole="button" accessibilityLabel={translateText('장소 검색 열기')}
                onPress={() => setSearchExpanded(true)} style={styles.searchToggle}>
                <MapControlIcon name="search" />
              </Pressable>
              {toolbarTrailing != null ? <View onTouchStart={Keyboard.dismiss} style={styles.toolbarTrailing}>{toolbarTrailing}</View> : null}
            </View>
          ) : !hideIdleSearch && toolbarTrailing != null ? (
            <View onTouchStart={Keyboard.dismiss} style={styles.toolbarTrailing}>{toolbarTrailing}</View>
          ) : null}
        </View>
        {state.dropdown && state.query.trim() && (
          <View testID="map-search-results" style={styles.dropdown}>
            <View style={styles.panelHeading}>
              <Text style={[styles.meta, { flex: 1 }]}>
                {state.phase === 'loading'
                  ? '장소를 찾고 있어요'
                  : state.phase === 'empty'
                    ? '검색 결과가 없어요'
                    : state.phase === 'limited' && !canSelectResults && state.response
                      ? '이전 검색 결과'
                      : '장소 검색 결과'}
              </Text>
              {closeButton('검색 결과 닫기')}
            </View>
            <ScrollView keyboardShouldPersistTaps="handled" style={{ maxHeight: 300 }}>
              {(state.phase === 'ready' || state.phase === 'limited') &&
                session.results().map((r) => {
                  const name = r.kind !== 'ADDRESS' ? r.placeName : r.displayName;
                  const address =
                    r.kind !== 'ADDRESS' ? (r.roadAddressName ?? r.addressName) : r.addressName;
                  return (
                    <Pressable
                      key={r.resultId}
                      accessibilityRole="button"
                      accessibilityState={{ disabled: !canSelectResults }}
                      disabled={!canSelectResults}
                      accessibilityLabel={`${name}, ${address}${r.kind !== 'ADDRESS' && r.savedCardId ? translateText(', 저장됨') : ''}`}
                      onPress={() => {
                        Keyboard.dismiss();
                        session.select(r.resultId);
                      }}
                      style={[styles.result, !canSelectResults && { opacity: 0.55 }]}
                    >
                      <View style={{ paddingTop: 2 }}>
                        <PlaceSheetIcon name="pin" size={24} />
                      </View>
                      <View style={{ flex: 1, minWidth: 0, gap: 4 }}>
                        <View style={{ flexDirection: 'row', gap: 6 }}>
                          <Text numberOfLines={1} ellipsizeMode="tail" style={styles.resultName} translate={false}>
                            {name}
                          </Text>
                          {r.kind !== 'ADDRESS' && r.savedCardId && (
                            <Text style={styles.saved}>저장됨</Text>
                          )}
                        </View>
                        <Text numberOfLines={1} style={styles.address} translate={false}>
                          {address}
                        </Text>
                      </View>
                    </Pressable>
                  );
                })}
              {state.message && (
                <Text accessibilityLiveRegion="polite" style={styles.message}>
                  {state.message}
                  {state.retryAt
                    ? ` 다시 시도 가능 · ${new Date(state.retryAt).toLocaleTimeString(displayLocale())}`
                    : ''}
                </Text>
              )}
              {['error', 'limited', 'empty'].includes(state.phase) && (
                <Pressable
                  accessibilityRole="button"
                  onPress={() => {
                    void session.search(true);
                  }}
                  style={styles.retry}
                >
                  <Text style={styles.retryText}>다시 검색</Text>
                </Pressable>
              )}
            </ScrollView>
          </View>
        )}
      </View>
      {previewVisible && <AppOverlayPortal>
        {/* The iOS drawer and footer live in this portal too. Keep the card above
            the drawer and clear of the 73pt navigation bar and raised home action. */}
        <View pointerEvents="box-none" testID="map-search-preview-layer"
          style={[styles.previewLayer, { bottom: Platform.OS === 'ios' ? insets.bottom + 73 + RAISED_NAVIGATION_ACTION_OFFSET : 0 }]}>
      {!selected &&
        state.saveNoticeVisible &&
        ['unknown', 'pending', 'success'].includes(state.savePhase) && (
          <View
            style={styles.preview}
          >
            <View style={{ alignItems: 'flex-end' }}>{closeButton('저장 안내 닫기')}</View>
            {state.savePhase !== 'success' && (
              <Text accessibilityLiveRegion="polite" style={[styles.message, { paddingRight: 36 }]}>
                {state.message ?? '저장 결과를 확인하고 있어요.'}
              </Text>
            )}
            <Pressable
              accessibilityRole="button"
              disabled={state.savePhase === 'pending'}
              onPress={() => {
                if (state.savedCardId) onOpenDetail(state.savedCardId);
                else void session.save();
              }}
              style={styles.retry}
            >
              <Text style={styles.retryText}>
                {state.savedCardId ? '보관함에서 보기' : '저장 결과 확인'}
              </Text>
            </Pressable>
          </View>
        )}
      {selected && state.saveNoticeVisible && !state.dropdown && (
        <View
          testID="map-search-place-preview"
          style={styles.preview}
        >
          <View style={styles.panelHeading}>
            <View style={{ flex: 1 }}>
              {selected.kind !== 'ADDRESS' && selected.categoryName && (
                <Text style={styles.category} translate={false}>{selected.categoryName}</Text>
              )}
              <Text accessibilityRole="header" style={styles.placeName} translate={false}>
                {selected.kind !== 'ADDRESS' ? selected.placeName : selected.displayName}
              </Text>
            </View>
            {closeButton('장소 미리보기 닫기')}
          </View>
          <Text style={styles.address} translate={false}>
            {selected.kind !== 'ADDRESS'
              ? (selected.roadAddressName ?? selected.addressName)
              : selected.addressName}
          </Text>
          {selected.kind === 'NAVER_PLACE' && selected.warnings.map(warning => <Text key={warning} style={styles.message}>{warning}</Text>)}
          <View style={styles.actions}>
            {selected.kind === 'ADDRESS' ? (
              <View style={styles.disabled}>
                <Text style={styles.address}>장소를 선택해 주세요</Text>
              </View>
            ) : (
              <Pressable
                accessibilityRole="button"
                accessibilityState={{
                  disabled: state.savePhase === 'pending',
                  busy: state.savePhase === 'pending',
                }}
                disabled={state.savePhase === 'pending'}
                onPress={() => {
                  if (state.savedCardId) onOpenDetail(state.savedCardId);
                  else void session.save();
                }}
                style={styles.save}
              >
                <Text style={styles.saveText}>
                  {state.savedCardId
                    ? '보관함에서 보기'
                    : state.savePhase === 'pending'
                      ? '저장 중…'
                      : session.hasUnresolvedSave()
                        ? session.isSelectedSaveAttempt()
                          ? '저장 결과 확인'
                          : '이전 저장 확인하기'
                        : '저장하기'}
                </Text>
              </Pressable>
            )}
          </View>
          {state.message && state.savePhase !== 'success' && (
            <Text accessibilityLiveRegion="polite" style={styles.message}>
              {state.message}
            </Text>
          )}
          {session.expired() && state.savePhase !== 'unknown' && state.savePhase !== 'pending' && (
            <Pressable
              accessibilityRole="button"
              onPress={() => {
                void session.search(true);
              }}
              style={styles.retry}
            >
              <Text style={styles.retryText}>다시 검색하고 장소 선택</Text>
            </Pressable>
          )}
        </View>
      )}
        </View>
      </AppOverlayPortal>}
      <MapSearchNoticeToast
        message={state.savePhase === 'pending' ? null : state.message}
        tone={state.savePhase === 'success' ? 'success' : 'error'}
        top={topInset + 84}
      />
    </View>
  );
}
const styles = StyleSheet.create({
  overlay: { position: 'absolute', top: 0, bottom: 0, left: 0, right: 0, zIndex: 3, elevation: 3 },
  previewLayer: { position: 'absolute', top: 0, bottom: 0, left: 0, right: 0, zIndex: 4, elevation: 4 },
  panelHeading: { flexDirection: 'row', alignItems: 'center' },
  panelClose: { minWidth: 44, minHeight: 44, alignItems: 'center', justifyContent: 'center' },
  receipt: { minHeight: 44, paddingHorizontal: 8, justifyContent: 'center' },
  searchArea: { position: 'absolute', left: 11, right: 20, gap: 4 },
  toolbar: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 8 },
  wordmark: { width: 100, height: 43, marginLeft: 9 },
  toolbarTrailing: { flexShrink: 0 },
  toolbarActions: { flexDirection: 'row', alignItems: 'center', gap: 8, flexShrink: 0 },
  searchToggle: { ...floatingActionShadow, width: 48, height: 48, borderRadius: 24, backgroundColor: nativeLightTokens.color.navigationSurface,
    alignItems: 'center', justifyContent: 'center' },
  expandedToolbar: { flexDirection: 'row', alignItems: 'center', gap: 8, overflow: 'hidden', height: 52 },
  cancel: { minHeight: 48, borderRadius: 24, backgroundColor: nativeLightTokens.color.navigationSurface,
    alignItems: 'center', justifyContent: 'center' },
  cancelText: { color: nativeLightTokens.color.headerContent, fontSize: 14 },
  bar: {
    flex: 1,
    minWidth: 0,
    backgroundColor: nativeLightTokens.color.navigationSurface,
    borderRadius: nativeLightTokens.radius.md,
    borderWidth: 1,
    borderColor: nativeLightTokens.color.navigationBorder,
    flexDirection: 'row',
    alignItems: 'center',
    height: 52,
    paddingLeft: 12,
    paddingRight: 4,
  },
  input: {
    flex: 1,
    minWidth: 0,
    paddingHorizontal: 8,
    color: nativeLightTokens.color.headerContent,
    fontFamily: resolveNativeKakaoOtfFamily(Platform.OS === 'ios' ? 'ios' : 'android', '400'),
    fontSize: 14,
    height: 50,
  },
  clear: { minWidth: 44, minHeight: 44, justifyContent: 'center', alignItems: 'center' },
  dropdown: {
    backgroundColor: '#fff',
    borderRadius: 16,
    padding: 8,
    shadowColor: '#000',
    shadowOpacity: 0.1,
    shadowRadius: 10,
    elevation: 4,
  },
  meta: { color: '#6A635A', fontSize: 11, lineHeight: 17, padding: 8 },
  result: { flexDirection: 'row', gap: 12, padding: 12, minHeight: 72, alignItems: 'flex-start' },
  resultName: { fontSize: 14, lineHeight: 20, fontWeight: '700', color: '#1E1B18', flex: 1 },
  address: { fontSize: 11, lineHeight: 17, color: '#6A635A' },
  saved: {
    fontSize: 10,
    lineHeight: 17,
    color: '#2C8A7B',
    backgroundColor: '#EFFAF7',
    borderRadius: 4,
    paddingHorizontal: 4,
  },
  preview: {
    position: 'absolute',
    bottom: 16,
    left: 20,
    right: 20,
    backgroundColor: '#fff',
    borderRadius: 20,
    padding: 20,
    gap: 4,
  },
  category: { fontSize: 11, lineHeight: 17, color: '#2C8A7B' },
  placeName: { fontSize: 20, lineHeight: 28, fontWeight: '700', color: '#1E1B18' },
  actions: { flexDirection: 'row', gap: 8, marginTop: 12 },
  save: {
    flex: 1,
    minHeight: 52,
    padding: 8,
    borderRadius: 12,
    backgroundColor: '#38A897',
    alignItems: 'center',
    justifyContent: 'center',
  },
  saveText: { fontSize: 13, lineHeight: 20, color: '#fff', fontWeight: '700' },
  disabled: {
    flex: 1,
    minHeight: 52,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: '#F7F3EC',
    borderRadius: 12,
  },
  message: { fontSize: 12, lineHeight: 18, color: '#6A635A', marginTop: 4 },
  retry: {
    minHeight: 44,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: '#EFFAF7',
    borderRadius: 10,
    marginTop: 4,
  },
  retryText: { fontSize: 13, lineHeight: 20, color: '#2C8A7B' },
});
