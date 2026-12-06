'use client';

import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { projectCandidateMapMarkers, type ManualSearchDraft } from '@pinpop/shared';
import { createCandidateMap, loadKakaoMapSdk, validKakaoMapKey } from './kakao-map-sdk';

export function CandidateMap({
  draft,
  onSelect,
}: {
  draft: ManualSearchDraft;
  onSelect: (candidateId: string) => void;
}) {
  const sdkKey = process.env.NEXT_PUBLIC_PINPOP_KAKAO_MAP_JAVASCRIPT_KEY;
  if (!validKakaoMapKey(sdkKey)) return <Unavailable />;
  return (
    <MapFrame
      key={`${draft.generation}:${draft.requestRevision}`}
      sdkKey={sdkKey}
      draft={draft}
      onSelect={onSelect}
    />
  );
}
function Unavailable() {
  return (
    <div className="flex h-full items-center justify-center px-6 text-center text-[13px] leading-5 text-[#6a635a]">
      지도를 표시할 수 없어요.
      <br />
      아래 검색 결과에서 장소를 선택해 주세요.
    </div>
  );
}
function MapFrame({
  sdkKey,
  draft,
  onSelect,
}: {
  sdkKey: string;
  draft: ManualSearchDraft;
  onSelect: (candidateId: string) => void;
}) {
  const [status, setStatus] = useState<'loading' | 'ready' | 'failed'>('loading');
  const element = useRef<HTMLDivElement>(null);
  const renderer = useRef<ReturnType<typeof createCandidateMap> | null>(null);
  const latest = useRef({ draft, onSelect });
  const render = () => {
    const current = latest.current.draft;
    const candidates = current.result?.candidates ?? [];
    const index = candidates.findIndex((c) => c.candidateId === current.selectedCandidateId);
    renderer.current?.render(
      projectCandidateMapMarkers(candidates),
      index < 0 ? null : `m${index}`,
    );
  };
  useLayoutEffect(() => {
    latest.current = { draft, onSelect };
    render();
  });
  useEffect(() => {
    let disposed = false;
    const fail = () => {
      disposed = true;
      renderer.current?.dispose();
      renderer.current = null;
      setStatus('failed');
    };
    const timer = setTimeout(fail, 10_000);
    const hidden = () => {
      if (document.visibilityState === 'hidden') fail();
    };
    document.addEventListener('visibilitychange', hidden);
    loadKakaoMapSdk(sdkKey)
      .then((maps) => {
        if (disposed || !element.current) return;
        renderer.current = createCandidateMap(element.current, maps, (id) => {
          if (disposed) return;
          const current = latest.current.draft;
          if (current.status !== 'RESULTS') return;
          const candidate = current.result?.candidates[Number(id.slice(1))];
          if (candidate) latest.current.onSelect(candidate.candidateId);
        });
        render();
        clearTimeout(timer);
        setStatus('ready');
      })
      .catch(() => {
        if (!disposed) fail();
      });
    return () => {
      disposed = true;
      clearTimeout(timer);
      document.removeEventListener('visibilitychange', hidden);
      renderer.current?.dispose();
      renderer.current = null;
    };
  }, [sdkKey]);
  if (status === 'failed') return <Unavailable />;
  const selected = draft.result?.candidates.find(
    (c) => c.candidateId === draft.selectedCandidateId,
  );
  return (
    <div className="relative h-full">
      <div ref={element} data-candidate-map aria-hidden="true" className="h-full w-full" />
      {status === 'loading' ? (
        <div
          role="status"
          className="pointer-events-none absolute inset-0 flex items-center justify-center bg-[#efe9df] text-sm text-[#6a635a]"
        >
          지도를 불러오고 있어요…
        </div>
      ) : (
        <>
          {selected && (
            <span className="pointer-events-none absolute top-3 left-4 z-10 max-w-[55%] truncate rounded-full bg-white px-3 py-2 text-xs font-bold text-[#1e1b18]">
              {selected.placeName}
            </span>
          )}
          <button
            type="button"
            className="absolute top-2 right-4 z-10 h-11 rounded-xl bg-white px-5 text-xs text-[#1e1b18]"
            onClick={() => renderer.current?.fit()}
          >
            전체 결과
          </button>
        </>
      )}
    </div>
  );
}
