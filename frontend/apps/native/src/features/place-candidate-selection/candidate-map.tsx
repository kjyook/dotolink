import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { AppState, Pressable, StyleSheet, View } from 'react-native';
import * as Crypto from 'expo-crypto';
import { getCandidateMapView } from 'pinpop-kakao-map';
import { getCandidateMapView as getNaverCandidateMapView } from 'pinpop-naver-map';
import {
  candidateMapRender,
  parseCandidateMapEvent,
  type ClientManualSearchDraft as ManualSearchDraft,
  type PlaceEffectiveProfile,
} from '@pinpop/shared';
import { Text } from '../../components/ui';
import { MapFeedback } from './map-feedback';
import { DirectFindIcon } from './direct-find-icon';
import { directFindColors as c } from './direct-find-theme';
import { translateText } from '../../components/ui/localization';

export function CandidateMap({
  draft,
  placeProfile,
  onSelect,
}: {
  draft: ManualSearchDraft;
  placeProfile?: PlaceEffectiveProfile;
  onSelect: (candidateId: string) => void;
}) {
  const NativeMap =
    placeProfile === 'NAVER_V1' ? getNaverCandidateMapView() : getCandidateMapView();
  if (!NativeMap) return <Unavailable />;
  return (
    <MapFrame
      key={`${draft.generation}:${draft.requestRevision}`}
      NativeMap={NativeMap}
      draft={draft}
      onSelect={onSelect}
    />
  );
}
function markerRows(draft: ManualSearchDraft) {
  return (draft.result?.candidates ?? [])
    .flatMap((candidate) => {
      const coordinate =
        'coordinate' in candidate
          ? candidate.coordinate
          : { lat: candidate.latitude, lng: candidate.longitude };
      return coordinate && Number.isFinite(coordinate.lat) && Number.isFinite(coordinate.lng)
        ? [
            {
              candidateId: candidate.candidateId,
              latitude: coordinate.lat,
              longitude: coordinate.lng,
            },
          ]
        : [];
    })
    .map((row, index) => ({ ...row, markerId: `m${index}` }));
}
function Unavailable() {
  return <MapFeedback />;
}
function MapFrame({
  NativeMap,
  draft,
  onSelect,
}: {
  NativeMap: NonNullable<ReturnType<typeof getCandidateMapView>>;
  draft: ManualSearchDraft;
  onSelect: (candidateId: string) => void;
}) {
  const [session, setSession] = useState(() => Crypto.randomUUID());
  const activeSession = useRef(session);
  const [status, setStatus] = useState<'loading' | 'ready' | 'failed'>('loading');
  const [fitRequest, setFitRequest] = useState(0);
  const latest = useRef({ draft, onSelect });
  const ready = useRef(false);
  const disposed = useRef(false);
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null);
  useLayoutEffect(() => {
    latest.current = { draft, onSelect };
  });
  const fail = () => {
    if (timer.current) clearTimeout(timer.current);
    disposed.current = true;
    ready.current = false;
    setStatus('failed');
  };
  useEffect(() => {
    // A cached SDK can report ready before this passive effect. Never arm a
    // timeout after readiness or revive a view already failed during mount.
    if (!ready.current && !disposed.current) timer.current = setTimeout(fail, 10_000);
    const subscription = AppState.addEventListener('change', (state) => {
      if (state !== 'active') fail();
    });
    return () => {
      disposed.current = true;
      ready.current = false;
      if (timer.current) clearTimeout(timer.current);
      subscription.remove();
    };
  }, []);
  const retry = () => {
    if (AppState.currentState && AppState.currentState !== 'active') return;
    if (timer.current) clearTimeout(timer.current);
    const nextSession = Crypto.randomUUID();
    activeSession.current = nextSession;
    disposed.current = false;
    ready.current = false;
    setSession(nextSession);
    setFitRequest(0);
    setStatus('loading');
    timer.current = setTimeout(fail, 10_000);
  };
  if (status === 'failed') return <MapFeedback onRetry={retry} />;
  const candidates = draft.result?.candidates ?? [];
  const selected = candidates.find((c) => c.candidateId === draft.selectedCandidateId);
  const visibleMarkers = markerRows(draft);
  return (
    <View style={s.root}>
      <NativeMap
        key={session}
        style={StyleSheet.absoluteFill}
        accessible={false}
        renderCommand={candidateMapRender(
          session,
          draft.requestRevision,
          visibleMarkers.map((row) => ({
            id: row.markerId,
            latitude: row.latitude,
            longitude: row.longitude,
          })),
          visibleMarkers.find((row) => row.candidateId === draft.selectedCandidateId)?.markerId ??
            null,
        )}
        fitRequest={fitRequest}
        onMapEvent={(event) => {
          if (disposed.current || session !== activeSession.current) return;
          const current = latest.current.draft;
          const rows = markerRows(current);
          const value = parseCandidateMapEvent(
            event.nativeEvent.data,
            session,
            current.requestRevision,
            rows.map((row) => row.markerId),
          );
          if (!value) return;
          if (value.type === 'ready') {
            if (ready.current) return;
            if (timer.current) clearTimeout(timer.current);
            ready.current = true;
            setStatus('ready');
          } else if (value.type === 'failed') fail();
          else if (ready.current && current.status === 'RESULTS') {
            const candidate = rows.find((row) => row.markerId === value.markerId);
            if (candidate) latest.current.onSelect(candidate.candidateId);
          }
        }}
      />
      {status === 'loading' ? (
        <View pointerEvents="none" style={StyleSheet.absoluteFill}>
          <MapFeedback loading />
        </View>
      ) : (
        <>
          {selected && (
            <View pointerEvents="none" style={s.label}>
              <Text numberOfLines={1} style={s.labelText} translate={false}>
                {'name' in selected ? selected.name : selected.placeName}
              </Text>
            </View>
          )}
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={translateText('전체 결과')}
            style={s.fit}
            hitSlop={6}
            onPress={() => setFitRequest((value) => value + 1)}
          >
            <DirectFindIcon name="fit" />
          </Pressable>
        </>
      )}
    </View>
  );
}
const s = StyleSheet.create({
  root: {
    flex: 1,
    alignSelf: 'stretch',
    backgroundColor: c.page,
    borderRadius: 16,
    overflow: 'hidden',
  },
  label: {
    position: 'absolute',
    top: 20,
    alignSelf: 'center',
    maxWidth: '65%',
    minHeight: 32,
    borderWidth: 1,
    borderColor: c.borderSubtle,
    borderRadius: 12,
    backgroundColor: c.surface,
    paddingHorizontal: 12,
    paddingVertical: 6,
  },
  labelText: { fontSize: 12, lineHeight: 18, fontWeight: '700', color: c.ink },
  fit: {
    position: 'absolute',
    top: 12,
    right: 12,
    width: 32,
    height: 32,
    borderRadius: 8,
    backgroundColor: c.surface,
    justifyContent: 'center',
    alignItems: 'center',
  },
});
