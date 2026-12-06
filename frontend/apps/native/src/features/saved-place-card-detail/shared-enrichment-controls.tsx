import {useEffect, useRef, useState} from 'react';
import {Pressable, Text, View} from 'react-native';
import type {SharedEnrichmentItem} from '@pinpop/shared';
import type {NativeSharedEnrichmentClient} from '../auth/shared-enrichment-client';
import { enrichmentIntentLabel, useEnrichmentIntentObservation, type NativeEnrichmentIntentClient } from '../auth/enrichment-intent-client';
import { Button } from '../../components/ui/button';
import { translateText } from '../../components/ui/localization';

/** React Native `Text`를 직접 쓰므로 그리기 직전에 표시 언어로 바꾼다. */
const shown = (value: string | null) => (value === null ? null : translateText(value));

export function DeferredEnrichmentControls({ client, cardId, ownerEpoch, active, fallback, detailResult, onReconfirm }: {
  client: NativeEnrichmentIntentClient; cardId: string; ownerEpoch: number; active: boolean;
  fallback: import('react').ReactNode; detailResult?: 'empty' | 'available'; onReconfirm(): void;
}) {
  const status = useEnrichmentIntentObservation(client, [cardId], active, ownerEpoch)[cardId];
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<string | null>(null);
  const [now, setNow] = useState(Date.now);
  const fence = useRef(0);
  useEffect(() => {
    const generation = ++fence.current;
    setBusy(false); setMessage(null);
    return () => { if (fence.current === generation) fence.current++; };
  }, [active, cardId, client, ownerEpoch]);
  const retryAfter = status?.retryAfter == null ? 0 : Date.parse(status.retryAfter);
  useEffect(() => {
    setNow(Date.now());
    if (retryAfter <= Date.now()) return;
    const timer = setTimeout(() => setNow(Date.now()), retryAfter - Date.now());
    return () => clearTimeout(timer);
  }, [retryAfter]);
  if (!status) return null;
  if (status.state === 'NOT_REQUESTED') return fallback;
  if (status.state === 'SATISFIED') {
    const label = detailResult === 'empty' ? '추가로 가져온 정보나 사진이 없어요'
      : detailResult === 'available' ? enrichmentIntentLabel(status) : null;
    return <View>
      {label !== null && <Text accessibilityLiveRegion="polite" style={{ padding: 16 }}>{translateText(label)}</Text>}
      {fallback}
    </View>;
  }
  const reconfirm = status.reason === 'NEEDS_PLACE_RECONFIRMATION';
  const retry = async () => {
    const generation = fence.current;
    setBusy(true); setMessage(null);
    const accepted = await client.retry(cardId);
    if (fence.current !== generation) return;
    setBusy(false);
    if (!accepted) setMessage('정보 보강을 접수하지 못했어요. 잠시 후 다시 시도해 주세요.');
  };
  return <View style={{ padding: 16, gap: 8 }}>
    <Text accessibilityLiveRegion="polite">{shown(message ?? enrichmentIntentLabel(status))}</Text>
    {reconfirm ? <Button variant="secondary" label="장소 다시 확인하기" onPress={onReconfirm} /> :
      status.canRetry && status.jobState !== 'UNKNOWN' ? <Button variant="secondary" label={busy ? '접수 중' : '정보 보강 다시 시도'}
        disabled={busy || !active || now < retryAfter} onPress={() => void retry()} /> : null}
  </View>;
}
export function SharedEnrichmentControls({client, cardId, item, createKey, onReconfirm}: {
  readonly client: NativeSharedEnrichmentClient; readonly cardId: string; readonly item?: SharedEnrichmentItem;
  readonly createKey: () => Promise<string>; readonly onReconfirm: () => void;
}) {
  const [message, setMessage] = useState<string | null>(null), [busy, setBusy] = useState(false), [reconfirm, setReconfirm] = useState(false);
  const unknownRequest = useRef<string | null>(null);
  const attempt = useRef<{id: string; abort: AbortController} | null>(null);
  useEffect(() => {setBusy(false); setReconfirm(false); setMessage(null); return () => {attempt.current?.abort.abort(); attempt.current = null; unknownRequest.current = null;};}, [client, cardId]);
  const refresh = async () => {
    if (busy || attempt.current !== null) return;
    setBusy(true); setMessage(null);
    const abort = new AbortController(); const owned = {id: '', abort}; attempt.current = owned;
    try {
      owned.id = unknownRequest.current ?? await createKey(); if (attempt.current !== owned) return; unknownRequest.current = owned.id;
      const result = await client.refresh(cardId, owned.id, abort.signal);
      if (attempt.current !== owned) return;
      if (result.kind === 'success') {
        unknownRequest.current = null;
        setReconfirm(result.value.reason === 'NEEDS_PLACE_RECONFIRMATION' || result.value.reason === 'NOT_ELIGIBLE');
        setMessage(result.value.reason === 'NEEDS_PLACE_RECONFIRMATION' || result.value.reason === 'NOT_ELIGIBLE' ? '장소를 다시 확인한 뒤 저장해 주세요.'
          : result.value.decision === 'SKIPPED' ? '지금은 추가 정보를 수집할 수 없어요.'
          : result.value.decision === 'COOLDOWN' ? '잠시 후 다시 시도해 주세요.'
          : result.value.decision === 'CACHE_HIT' ? '최근 수집한 정보와 사진이에요.' : '정보와 사진을 확인하고 있어요.');
      } else {if(result.kind === 'problem' && !result.problem.retryable) unknownRequest.current = null; setMessage('새로고침을 완료하지 못했어요. 잠시 후 다시 시도해 주세요.');}
    } catch {if (attempt.current === owned) setMessage('새로고침을 완료하지 못했어요.');}
    finally {if (attempt.current === owned) {attempt.current = null; setBusy(false);}}
  };
  const status = item?.cacheState === 'REFRESHING' ? '정보와 사진을 확인하고 있어요.' : item?.cacheState === 'STALE' ? '수집한 지 오래된 정보예요.' : null;
  const showAction = reconfirm || busy || unknownRequest.current !== null ||
    item !== undefined && item.cacheState !== 'FRESH' && item.cacheState !== 'REFRESHING';
  if (!showAction && !message && !status) return null;
  return <View style={{padding: 16, gap: 8}}>
    {message || status ? <Text accessibilityLiveRegion="polite">{shown(message ?? status)}</Text> : null}
    {showAction ? <Pressable accessibilityRole="button" accessibilityState={{disabled: busy}} disabled={busy}
      onPress={reconfirm ? onReconfirm : () => void refresh()} style={{minHeight: 44, justifyContent: 'center'}}>
      <Text>{translateText(reconfirm ? '장소 다시 확인하기' : busy ? '새로고침 중' : '정보 다시 불러오기')}</Text>
    </Pressable> : null}
  </View>;
}
