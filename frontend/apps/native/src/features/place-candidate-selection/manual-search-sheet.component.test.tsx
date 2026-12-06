import { describe, expect, it, vi } from 'vitest';
import type { ClientManualSearchDraft as ManualSearchDraft } from '@pinpop/shared';

vi.mock('react', () => ({
  useEffect: () => undefined,
  useRef: () => ({ current: null }),
  useState: (value: unknown) => [value, () => undefined],
}));
vi.mock('react-native', () => ({
  AccessibilityInfo: { setAccessibilityFocus: () => undefined },
  ActivityIndicator: 'ActivityIndicator',
  findNodeHandle: () => null,
  Keyboard: { addListener: () => ({ remove: () => undefined }), dismiss: () => undefined },
  Modal: 'Modal',
  Platform: { OS: 'ios' },
  Pressable: 'Pressable',
  ScrollView: 'ScrollView',
  StyleSheet: { create: (styles: unknown) => styles, absoluteFill: {} },
  TextInput: 'TextInput',
  useWindowDimensions: () => ({ height: 844, width: 390 }),
  View: 'View',
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 47, bottom: 34 }),
}));
vi.mock('@pinpop/design-system/native', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@pinpop/design-system/native')>()),
  resolveNativeKakaoOtfFamily: () => 'PinPop',
}));
vi.mock('../../components/ui', () => ({ Text: 'Text' }));
vi.mock('./direct-find-icon', () => ({ DirectFindIcon: 'DirectFindIcon' }));
vi.mock('./candidate-map', () => ({ CandidateMap: 'CandidateMap' }));

import { ManualSearchSheet } from './manual-search-sheet';

type Element = { type: unknown; props: Record<string, any> };
function find(node: unknown, predicate: (element: Element) => boolean): Element | undefined {
  if (!node || typeof node !== 'object' || !('props' in node)) return undefined;
  const element = node as Element;
  if (predicate(element)) return element;
  return [element.props.children]
    .flat(Infinity)
    .map((child) => find(child, predicate))
    .find(Boolean);
}

describe('Native manual-search region chip', () => {
  it.each(['NAVER_V1', 'QUALITY_V2', 'LEGACY_V1'] as const)('does not offer arbitrary registration for %s', placeProfile => {
    const draft: ManualSearchDraft = {generation: 'g', rowKey: 'pc-1', query: '카페', requestRevision: 0,
      status: 'RESULTS', result: null, selectedCandidateId: null, error: null};
    const tree = ManualSearchSheet({draft, placeProfile, addressHint: null, replacing: true,
      onEvent: vi.fn(), onSearch: vi.fn(), onApply: vi.fn(), onClose: vi.fn()});
    expect(find(tree, element => String(element.props.accessibilityLabel ?? '').includes('등록'))).toBeUndefined();
    expect(find(tree, element => [element.props.children].flat(Infinity).some(child => typeof child === 'string' && child.includes('게시글 정보로 등록')))).toBeUndefined();
  });
  it('renders an editable, vertically centered input and forwards edits and submit', () => {
    const onEditRegion = vi.fn();
    const onSearch = vi.fn();
    const draft: ManualSearchDraft = {
      generation: 'g',
      rowKey: 'pc-1',
      query: '이지지커피',
      requestRevision: 0,
      status: 'INPUT',
      result: null,
      selectedCandidateId: null,
      error: null,
    };
    const tree = ManualSearchSheet({
      draft,
      addressHint: null,
      replacing: false,
      region: '대구 중구',
      onEditRegion,
      onClearRegion: vi.fn(),
      onEvent: vi.fn(),
      onSearch,
      onApply: vi.fn(),
      onClose: vi.fn(),
    });
    const input = find(
      tree,
      (element) =>
        element.type === 'TextInput' && element.props.accessibilityLabel === '검색 지역 조건',
    );
    expect(input).toBeDefined();
    expect(input!.props.value).toBe('대구 중구');
    expect(Object.assign({}, ...input!.props.style)).toMatchObject({
      height: 36,
      width: 65,
      paddingVertical: 0,
    });
    expect(Object.assign({}, ...input!.props.style).lineHeight).toBeUndefined();
    const query = find(
      tree,
      (element) =>
        element.type === 'TextInput' && element.props.accessibilityLabel === '상호명 또는 주소',
    );
    expect(query!.props.style.lineHeight).toBeUndefined();
    input!.props.onChangeText('대구 남구');
    expect(onEditRegion).toHaveBeenCalledWith('대구 남구');
    input!.props.onSubmitEditing();
    expect(onSearch).toHaveBeenCalledOnce();
  });
  it.each([false, true])(
    'shows conditional introduction copy only with a valid async source row: %s',
    (sourceContextAvailable) => {
      const candidate = {
        candidateId: 'ms:00000000-0000-4000-8000-000000000001:kakao:123',
        provider: 'KAKAO' as const,
        providerPlaceId: '123',
        placeName: '카페무네',
        categoryName: null,
        categoryGroupCode: null,
        categoryGroupName: null,
        phone: null,
        addressName: '서울 용산구 청파동3가 24-50',
        roadAddressName: '서울 용산구 청파로45길 3',
        longitude: 127,
        latitude: 37,
        placeUrl: 'https://place.map.kakao.com/123',
        providerRank: 1,
        regionMatch: 'NOT_CONSTRAINED' as const,
      };
      const draft: ManualSearchDraft = {
        generation: 'g',
        rowKey: 'pc-1',
        query: '카페무네',
        requestRevision: 1,
        status: 'CONFIRMING',
        selectedCandidateId: candidate.candidateId,
        error: null,
        result: {
          schemaVersion: 'place-manual-search.v1',
          searchId: '00000000-0000-4000-8000-000000000001',
          status: 'FOUND',
          candidates: [candidate],
          searchProof: 'fixture',
          expiresAt: new Date(Date.now() + 300000).toISOString(),
        },
      };
      const tree = ManualSearchSheet({
        draft,
        addressHint: null,
        replacing: false,
        sourceContextAvailable,
        onEvent: vi.fn(),
        onSearch: vi.fn(),
        onApply: vi.fn(),
        onClose: vi.fn(),
      });
      const copy = sourceContextAvailable
        ? '이 추출 결과의 장소명과 주소가 일치하면 게시글 소개도 함께 연결돼요.'
        : '직접 찾은 장소에는 게시글 속 소개가 자동으로 연결되지 않아요.';
      expect(
        find(tree, (element) => element.type === 'Text' && element.props.children === copy),
      ).toBeDefined();
    },
  );
});

it.each([
  { error: 'REQUEST_INVALID', retryable: false },
  { error: 'RESULT_TOO_LARGE', retryable: false },
  { error: 'PLACE_DATA_EPOCH_EXPIRED', retryable: false },
  { error: 'PLACE_CAPABILITY_UNAVAILABLE', retryable: false },
  { error: 'PLACE_PROVIDER_UNAVAILABLE', retryable: false },
  { error: 'PLACE_PROVIDER_UNAVAILABLE', retryable: true },
  { error: 'SEARCH_TIMED_OUT', retryable: true },
  { error: 'UNAVAILABLE', retryable: false },
  { error: 'UNAVAILABLE', retryable: true },
] as const)('honors actual manual error retryability $error/$retryable', ({ error, retryable }) => {
  const draft: ManualSearchDraft = {
    generation: 'g',
    rowKey: 'pc-1',
    query: '언덕집',
    requestRevision: 1,
    status: 'ERROR',
    result: null,
    selectedCandidateId: null,
    error,
    errorRetryable: retryable,
  };
  const tree = ManualSearchSheet({
    draft,
    placeProfile: 'NAVER_V1',
    addressHint: null,
    replacing: false,
    onEvent: vi.fn(),
    onSearch: vi.fn(),
    onApply: vi.fn(),
    onClose: vi.fn(),
  });
  expect(!!find(tree, (e) => e.type === 'Text' && e.props.children === '다시 시도')).toBe(
    retryable,
  );
  expect(
    !!find(
      tree,
      (e) =>
        e.type === 'Text' &&
        e.props.children === '검색어는 그대로 있어요. 잠시 후 다시 시도해 주세요.',
    ),
  ).toBe(retryable);
});
