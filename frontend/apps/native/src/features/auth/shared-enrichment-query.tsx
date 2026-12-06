import {useRef, useEffect, useLayoutEffect, useSyncExternalStore, type ReactNode} from 'react';
import type {SharedEnrichmentProjection, SharedEnrichmentSnapshot} from '@pinpop/shared';
import type {PlaceImagesProjection} from '@pinpop/shared/place-images';
import type {NativeSharedEnrichmentClient} from './shared-enrichment-client';
export function SharedEnrichmentQuery({client, cardIds, projection = 'SUMMARY', active = true, recoveryGeneration, retainLoadedPhotos = false, children}: {
  readonly retainLoadedPhotos?: boolean;
  readonly client: NativeSharedEnrichmentClient; readonly cardIds: readonly string[];
  readonly projection?: SharedEnrichmentProjection; readonly active?: boolean; readonly recoveryGeneration?: number;
  readonly children: (photos: PlaceImagesProjection, snapshot: SharedEnrichmentSnapshot) => ReactNode;
}) {
  useSyncExternalStore(client.subscribe, client.version, client.version);
  const key = cardIds.join(',');
  const recovery = useRef(recoveryGeneration);
  const demand = useRef<ReturnType<NativeSharedEnrichmentClient['watch']> | null>(null);
  useEffect(()=>{if(active && cardIds.length && recovery.current!==recoveryGeneration){recovery.current=recoveryGeneration;client.invalidate(cardIds);}},[client,key,active,recoveryGeneration]);
  useLayoutEffect(() => {
    if (!active) { demand.current?.(); demand.current = null; return; }
    if (demand.current) demand.current.update(cardIds, projection);
    else demand.current = client.watch(cardIds, projection);
  }, [client, key, projection, active]);
  useLayoutEffect(() => () => { demand.current?.(); demand.current = null; }, [client]);
  return children(active ? client.photos(cardIds, projection, retainLoadedPhotos) : {}, active ? client.snapshot() : {});
}
