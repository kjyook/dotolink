import { describe, expect, it } from 'vitest';

import rootSource from '../../../App.tsx?raw';
import screenSource from './archive-screen.tsx?raw';
import controllerSource from './archive-controller.ts?raw';
import authIndexSource from '../auth/index.ts?raw';
import authProviderSource from '../auth/auth-provider.tsx?raw';
import authRuntimeSource from '../auth/auth-runtime.ts?raw';
import authRequestSource from '../auth/saved-place-library-list-request.ts?raw';

describe('Native saved-place library screen contract', () => {
  it('keeps Auth credential ownership at the root and Archive auth-import free', () => {
    expect(rootSource).toContain('useNativeAuth');
    expect(rootSource).toContain('requestSavedPlaceLibrary');
    expect(rootSource).toContain('requestSavedPlaceLibraryFavorite');
    expect(rootSource).toContain('requestSavedPlaceLibraryKeywords');
    expect(rootSource).toContain('requestSavedPlaceLibraryRemoval');
    expect(rootSource).toContain('savedPlacePrincipalEpoch');
    expect(rootSource).toContain('savedPlaceLibraryAuthMode');
    expect(rootSource).toContain('onArchiveOpenCardDetail');
    expect(rootSource).toContain('refreshSavedPlaceSession(expectedPrincipalEpoch)');
    expect(rootSource).toContain('reloadSavedPlaceSession(expectedPrincipalEpoch)');
    expect(authRuntimeSource).toContain('const refreshed = await this.refreshSession();');
    expect(authRuntimeSource).toContain(
      'const refreshed = await this.refreshSession(false, true);',
    );
    expect(screenSource).not.toMatch(/features\/auth|\.\.\/auth|Authorization|Bearer|accessToken/);
    expect(authIndexSource).toContain('NativeSavedPlaceLibraryRequestAborted');
    expect(authProviderSource).not.toMatch(/Authorization|Bearer/);
  });

  it('uses exact Bearer GET safety without cookie, persistence, redirect or generic targets', () => {
    expect(authRequestSource).toContain("method: 'GET'");
    expect(authRequestSource).toContain("credentials: 'omit'");
    expect(authRequestSource).toContain("redirect: 'error'");
    expect(authRequestSource).toContain("cache: 'no-store'");
    expect(authRequestSource).toContain('Authorization: authorization(options.accessToken)');
    expect(authRequestSource).toContain('requireNormalizedOrigin');
    expect(authRequestSource).not.toMatch(
      /Cookie|AsyncStorage|SecureStore|Linking|console\.|logger|analytics/,
    );
  });

  it('loads opaque v2 cursors once and keeps append recovery at the list footer', () => {
    expect(screenSource).toContain('isNativeArchiveAppendEndzone({');
    expect(screenSource).toContain('distanceFromEnd <= 240');
    expect(screenSource).toContain('onContentSizeChange={(_width, height) => {');
    expect(screenSource).toContain("state.append === 'error'");
    expect(screenSource).toContain("state.append === 'refresh'");
    expect(screenSource).toContain("state.phase === 'error'");
    expect(screenSource).toContain('최신 보관함 정보를 확인하지 못했어요.');
    expect(controllerSource).toContain('this.appendCursor === cursor');
    expect(controllerSource).toContain('const query = this.state.query;');
    expect(controllerSource).toContain('requestQuery(query, cursor)');
    expect(controllerSource).toContain(
      "result.problem.code === 'SAVED_PLACE_LIBRARY_CURSOR_INVALID'",
    );
    expect(controllerSource).toContain(
      "append: result.value.page.nextCursor === null ? 'end' : 'idle'",
    );
  });

  it('matches the replacement Figma card geometry and makes heart/more real controls', () => {
    expect(screenSource).toContain('createNativeArchiveResponsiveMetrics(fontScale, width)');
    expect(screenSource).toContain('numColumns={responsiveMetrics.columns}');
    expect(screenSource).toContain('numberOfLines={responsiveMetrics.textLines}');
    expect(screenSource).toContain('minWidth: 0');
    expect(screenSource).toContain('height: 44');
    expect(screenSource).toContain(
      "import archiveAcorn from '../../../assets/map-theme/pinpop-saved-place-acorn-round-badge.png'",
    );
    expect(screenSource).toContain('source={wholeEmpty ? archiveAcorn : archiveSquirrelDisappointed}');
    expect(screenSource).toContain('void controller.favorite(item)');
    expect(screenSource).toContain("const frozenFavorite = frozenMutation?.action === 'favorite'");
    expect(screenSource).toContain("const frozenRemoval = frozenMutation?.action === 'remove'");
    expect(screenSource).toContain('disabled={pending || frozenRemoval}');
    expect(screenSource).toContain("onOpenSheet({ kind: 'more', cardId: item.cardId }, event)");
    expect(screenSource).toContain('cardBody: { flex: 1');
    expect(screenSource).not.toContain('event.stopPropagation();');
    expect(screenSource).toMatch(/selectedMutationPending\s*\?\s*'삭제 중…'/);
    expect(screenSource).toContain('accessibilityState={{ busy: selectedMutationPending }}');
    expect(screenSource).toContain("name={favoriteValue ? 'heartSelected' : 'heart'}");
    expect(screenSource).toContain('viewBox="0 0 22 22"');
    expect(screenSource).toContain('<ArchiveIcon name="more" />');
    expect(screenSource).toContain("fill={name === 'heartSelected' ? '#D94A5C' : 'none'}");
  });

  it('emits one memory-only detail intent and no detail/external side effect', () => {
    expect(screenSource).toContain('openSavedPlaceLibraryCard(item.cardId)');
    expect(rootSource).toContain('(intent: SavedPlaceLibraryNavigationIntent)');
    expect(rootSource).toContain('setArchiveCardDetailIntent(intent)');
    expect(rootSource).toContain('cardId={archiveCardDetailIntent.cardId}');
    expect(rootSource).not.toMatch(/validateSavedPlaceCardDetailCardId|trim\(.*cardId/i);
    expect(screenSource).not.toMatch(/Linking|openURL|\/api\/.*detail/i);
    expect(rootSource).not.toMatch(
      /onArchiveOpenCardDetail[^]*fetch\(|onArchiveOpenCardDetail[^]*Linking/,
    );
  });

  it('keeps an accessibility status channel, modal isolation, focus restore and recovery controls', () => {
    expect(screenSource).toContain('accessibilityLiveRegion="polite"');
    expect(screenSource).toContain('AccessibilityInfo.setAccessibilityFocus');
    expect(screenSource).toContain('accessibilityRole="alert"');
    expect(screenSource).toContain(
      "importantForAccessibility={state.sheet !== null ? 'no-hide-descendants' : 'auto'}",
    );
    expect(screenSource).toContain("pointerEvents={state.sheet !== null ? 'none' : 'auto'}");
    expect(screenSource).toContain('onRequestClose={() => controller.closeSheet()}');
    expect(screenSource).toContain('accessibilityRole="button"');
  });

  it('retains same-principal process-memory state at the root and uses exact auth copy', () => {
    expect(rootSource).toContain(
      'new NativeArchiveListController(savedPlacePrincipalEpoch, archiveRuntime)',
    );
    expect(rootSource).toContain('archiveController.dispose()');
    expect(rootSource).toContain(
      'visible={primaryContentVisible && !showArchiveDetail && !notificationsOpen}',
    );
    expect(screenSource).not.toContain('new NativeArchiveListController');
    expect(screenSource).not.toContain('controller.dispose()');
    expect(screenSource).toContain('저장한 장소를 보려면 로그인해 주세요.');
    expect(screenSource).toContain('약관 확인이 필요해요');
    expect(screenSource).toContain('보관함을 사용하려면 약관을 확인해 주세요.');
  });

  it('opens the common ARCHIVE auth surface for login and ready policy consent', () => {
    expect(rootSource).toContain("const openArchiveAuth = useCallback(() => openAuth('ARCHIVE')");
    expect(rootSource).toContain('onArchiveAuthRequested();');
    expect(rootSource).toContain("await login('archive');");
    expect(rootSource).toContain('confirmSavedPlaceSession(expectedPrincipalEpoch)');
    expect(rootSource).toContain('requestAuthHandoff: requestArchiveAuthHandoff');
    expect(rootSource).toContain(
      "prepareSavedPlacePolicyConsent(expectedPrincipalEpoch, 'archive')",
    );
    expect(rootSource).toContain('currentSavedPlacePrincipalEpoch() !== expectedPrincipalEpoch');
    expect(rootSource).toContain("if (auth.state.phase === 'signup-policy-required') {");
    expect(rootSource).toContain('onArchiveAuthRequested();');
    expect(rootSource).toContain('if (ready) onArchiveAuthRequested();');
    expect(rootSource).toContain("setPrimaryRoute('archive');");
    expect(rootSource).toContain("setSurface('AUTH');");
  });

  it('renders the v2 search/filter/server-count controls without unrelated import or bell actions', () => {
    expect(screenSource).not.toContain('<FeatureHeader');
    expect(screenSource).toContain('장소명, 주소, 키워드 검색');
    expect(screenSource).toContain("['FAVORITE', '찜']");
    expect(screenSource).toContain("['FOOD', '맛집']");
    expect(screenSource).toContain("state.response?.library.activeTotal ?? '—'");
    expect(screenSource).not.toMatch(/실행 대기|이번 주|방문한 곳/);
    expect(screenSource).toContain('300');
    expect(screenSource).toContain("accessibilityLabel={translateText('검색 지우기')}");
    expect(screenSource).toContain("accessibilityLabel={translateText('검색 취소')}");
    expect(screenSource).toContain('applyNativeArchiveSearch(state.query, null)');
    expect(screenSource).toContain("state.query.execution !== 'ALL'");
    expect(screenSource).toContain('search.current?.blur()');
    expect(screenSource).toContain('contentContainerStyle={styles.sheetScrollContent}');
    expect(screenSource).toContain('showsVerticalScrollIndicator={false}');
    expect(screenSource).toContain('sheetScroll: { flexGrow: 0, flexShrink: 1 }');
    expect(screenSource).toContain('paddingBottom: Math.max(insets.bottom, 28)');
    expect(screenSource).toContain('selectOrphanedNativeArchiveMutations(state)');
    expect(screenSource).toContain('처리 결과를 다시 확인해 주세요');
    expect(screenSource).toContain("'cardId' in prior");
    expect(screenSource).toContain('findNodeHandle(listFocusTarget.current)');
    expect(screenSource).toContain('height: responsiveMetrics.cardHeight');
    expect(screenSource).not.toContain('style={({ pressed }) => [styles.card');
    expect(screenSource).not.toMatch(/bell|알림/);
  });
});
