import {useCallback, useEffect, useMemo, useState, useSyncExternalStore} from 'react';
import {Text} from 'react-native';
import {AuthenticatedNativeSavedPlaceCardDetailRequester} from '../../auth/saved-place-card-detail-request';
import {NativeAuthApiFailure} from '../../auth/auth-api';
import {NativePlaceImagesRequester} from '../../auth/place-images-request';
import {NativeSavedPlaceCardDetailController, type NativeSavedPlaceCardDetailRuntimePort} from '../saved-place-card-detail-controller';
import {SavedPlaceCardDetailScreen} from '../saved-place-card-detail-screen';
import {SavedPlaceCardDetailSheetScreen} from '../saved-place-card-detail-sheet-screen';
import {NativeSharedEnrichmentRequester} from '../../auth/shared-enrichment-request';
import {NativeSharedEnrichmentClient} from '../../auth/shared-enrichment-client';
import {projectNaverDirectInformation} from '../naver-direct-presentation';
import type {PlaceImage} from '@pinpop/shared/place-images';

export interface InputCard {readonly key: string; readonly cardId: string; readonly dataEpoch: string; readonly label: string; readonly detailCardId?: string; readonly detailEpoch?: string}
export interface Bootstrap {readonly mode?: 'private' | 'shared'; readonly imageOrigin?: string; readonly origin: string; readonly accessToken: string; readonly principalEpoch: number; readonly cards: readonly InputCard[]}
export interface PreviewObservation {readonly card: string; readonly phase: string; readonly photoIds: readonly string[]; readonly imagesPhase: 'pending' | 'success' | 'failed'; readonly sources: unknown; readonly mode: string; readonly selectedImageId: string | null; readonly selectionEvents: readonly string[]}
const no = () => undefined;

export function PreviewDetail({boot, card, mode, visible, onObservation}: {readonly boot: Bootstrap; readonly card: InputCard; readonly mode: string; readonly visible: boolean; readonly onObservation: (value: PreviewObservation | null) => void}) {
  const dependencies = useMemo(() => ({apiOrigin: boot.origin, fetch: globalThis.fetch.bind(globalThis), placeProfile: 'NAVER_V1' as const, naverDirectEnrichmentEnabled: true}), [boot.origin]);
  const controller = useMemo(() => {
    const requester = new AuthenticatedNativeSavedPlaceCardDetailRequester(dependencies);
    const port: NativeSavedPlaceCardDetailRuntimePort = {
      request: async (dispatch, signal) => {
        const result = await requester.request(boot.accessToken, dispatch.path, dispatch.fence.cardId, signal, card.detailEpoch ?? card.dataEpoch);
        if (result.kind === 'detail' || result.kind === 'tiktok-detail' || result.kind === 'social-detail') return result;
        // Unexpected actual auth rejection must fail this preview; never invent a cleaned principal/session.
        throw new NativeAuthApiFailure('problem', result.problem, result.retryAfterSeconds);
      },
      recoverAuth: async () => 'failed', confirmSession: async () => 'failed', handoffAuth: async () => {}, openExternal: async () => {},
      now: Date.now, monotonicNow: () => performance.now(), setTimeout, clearTimeout, onBackToArchive: no, onPrincipalUnavailable: no,
    };
    return new NativeSavedPlaceCardDetailController(boot.principalEpoch, card.detailCardId ?? card.cardId, port, true, 'NAVER_V1');
  }, [boot, card, dependencies]);
  const state = useSyncExternalStore(controller.subscribe, controller.snapshot);
  const shared = useMemo(() => {
    const requester = new NativeSharedEnrichmentRequester(dependencies);
    const checked = async <T,>(promise: Promise<T>) => {const result = await promise; if ((result as {kind: string}).kind === 'auth') throw new Error('Unexpected preview auth failure'); return result as Exclude<T, {kind: 'auth'}>;};
    return new NativeSharedEnrichmentClient({
      query: (ids, projection, signal) => checked(requester.query(boot.accessToken, ids, projection, card.dataEpoch, signal)),
      image: (id, image, signal) => checked(requester.image(boot.accessToken, id, image, signal)),
      refresh: (id, requestId, signal) => checked(requester.refresh(boot.accessToken, id, requestId, card.dataEpoch, signal)),
    });
  }, [boot, card, dependencies]);
  useSyncExternalStore(shared.subscribe, shared.version, shared.version);
  useEffect(() => {
    if (boot.mode !== 'shared') return;
    shared.setScope(String(boot.principalEpoch));
    const stop = shared.watch([card.cardId], 'DETAIL');
    return () => {stop(); shared.setScope(null);};
  }, [boot, card, shared]);
  const [selectionEvents, setSelectionEvents] = useState<readonly string[]>([]);
  const onSelection = useCallback((id: string) => {
    if (boot.mode === 'shared') shared.selectImage(card.cardId, id);
    setSelectionEvents(previous => previous.at(-1) === id ? previous : [...previous, id]);
  }, [boot.mode, card.cardId, shared]);

  const [images, setImages] = useState<readonly PlaceImage[]>([]);
  const [imagesPhase, setImagesPhase] = useState<'pending' | 'success' | 'failed'>('pending');
  useEffect(() => {controller.start(boot.principalEpoch); return () => controller.dispose();}, [controller, boot.principalEpoch]);
  useEffect(() => {
    if (boot.mode === 'shared') return;
    const abort = new AbortController(); setImages([]); setImagesPhase('pending');
    const requester = new NativePlaceImagesRequester(dependencies, boot.imageOrigin ?? boot.origin);
    void requester.request(boot.accessToken, [card.cardId], abort.signal, card.dataEpoch).then(result => {
      if (abort.signal.aborted) return;
      if (result.kind === 'success') {setImages(result.response.items[0]?.images ?? []); setImagesPhase('success');}
      else setImagesPhase('failed');
    }).catch(() => {if (!abort.signal.aborted) setImagesPhase('failed');});
    return () => abort.abort();
  }, [boot, card, dependencies]);
  const baseDetails = controller.presentationDetails();
  const item = shared.snapshot()[card.cardId];
  const actualImages = boot.mode === 'shared' ? shared.photos([card.cardId], 'DETAIL')[card.cardId]?.images ?? [] : images;
  const actualPhase = boot.mode === 'shared' ? item ? 'success' : 'pending' : imagesPhase;
  const details = boot.mode === 'shared' && baseDetails ? {...baseDetails, naverDirect: item?.enrichment ? projectNaverDirectInformation({enrichment: item.enrichment.graph, freshness: item.enrichment.freshness,
    fieldSummaries: 'fieldSummaries' in item.enrichment ? item.enrichment.fieldSummaries : undefined,
    practicalDetails: 'practicalDetails' in item.enrichment ? item.enrichment.practicalDetails : undefined}, Date.parse(item.enrichment.freshness.evaluatedAt), false, item.cacheState === 'STALE', state.presentation?.sourceInformation ?? []) : null} : baseDetails;
  useEffect(() => {
    onObservation({card: card.key, phase: state.phase, photoIds: actualImages.map(image => image.id), imagesPhase: actualPhase, selectedImageId: selectionEvents.at(-1) ?? null, selectionEvents, sources: details?.naverDirect?.informationSources ?? [], mode});
  }, [card.key, details, actualImages, actualPhase, mode, state.phase, selectionEvents, onObservation]);
  const props = {state, details, placeImages: actualImages, onImageSelectionChange: onSelection, onImageDecodeFailure: boot.mode === 'shared' ? (id: string) => shared.decodedFailed(card.cardId, id) : undefined, placeImagesRevision: item ? `${item.incarnationId}:${item.publicationRevision}` : undefined, reduceMotion: true, onBack: () => controller.back(), onRetry: () => controller.retry(), onAuthAction: () => controller.activateAuth(),
    onToggle: (target: Parameters<typeof controller.toggle>[0]) => controller.toggle(target),
    onPlaceholder: (control: Parameters<typeof controller.activatePlaceholder>[0]) => controller.activatePlaceholder(control),
    onExternal: (action: Parameters<typeof controller.activateExternal>[0]) => controller.activateExternal(action),
    auxiliaryActionsEnabled: false, favorite: {phase: 'loading'} as const, onFavorite: no, visit: {phase: 'loading'} as const, onVisitRetry: no, onCopyAddress: () => false};
  if (actualPhase === 'failed') return <Text accessibilityRole="alert">이미지 owner API 조회 실패</Text>;
  return mode === 'sheet' ? <SavedPlaceCardDetailSheetScreen {...props} sheet={{visible, categoryLabel: '장소', onCollapse: no, onScrollOffset: no, onOverlayChange: no}} /> : <SavedPlaceCardDetailScreen {...props} />;
}
