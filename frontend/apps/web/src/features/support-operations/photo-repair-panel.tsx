import {
  CommunicationEmpty,
  CommunicationError,
  communicationPrimary,
  communicationSecondary,
  communicationTime,
} from '../support';
import { photoRepairReasons, type PhotoRepairController } from './photo-repair-model';

export function PhotoRepairPanel({
  model,
  state,
}: {
  model: PhotoRepairController;
  state: ReturnType<PhotoRepairController['snapshot']>;
}) {
  const locked = model.locked();
  const selectedIds = new Set(state.selected.map((candidate) => candidate.publicPlaceId));
  return (
    <section className="grid gap-3" aria-label="장소 사진 복구">
      <h2 className="text-lg font-bold">장소 사진 복구</h2>
      <p className="text-sm leading-7">설명은 유지하고 선택한 장소의 사진만 다시 수집해요.</p>
      {state.error ? <CommunicationError>{state.error}</CommunicationError> : null}
      {state.loading ? <p role="status">사진이 없는 장소를 불러오는 중이에요.</p> : null}
      {!state.loading && state.items.length === 0 ? (
        <CommunicationEmpty>
          {state.nextCursor ? '이 페이지에는 조건에 맞는 장소가 없어요.' : '조건에 맞는 장소가 없어요.'}
        </CommunicationEmpty>
      ) : null}
      {state.items.length > 0 ? (
        <ul className="grid gap-2">
          {state.items.map((candidate) => (
            <li key={candidate.publicPlaceId}>
              <label className="flex min-h-11 gap-3 rounded-xl bg-white p-3 text-sm">
                <input
                  type="checkbox"
                  checked={selectedIds.has(candidate.publicPlaceId)}
                  disabled={locked || state.confirm || state.loading}
                  onChange={() => model.toggle(candidate.publicPlaceId)}
                />
                <span className="grid gap-1 break-words">
                  <strong>{candidate.name ?? '장소 ' + candidate.publicPlaceId}</strong>
                  {candidate.address ? <span>{candidate.address}</span> : null}
                </span>
              </label>
            </li>
          ))}
        </ul>
      ) : null}
      <div className="flex flex-wrap gap-2">
        <button className={communicationSecondary} type="button"
          disabled={locked || state.confirm || state.loading} onClick={() => void model.refresh()}>
          목록 처음부터
        </button>
        {state.nextCursor !== null ? (
          <button className={communicationSecondary} type="button"
            disabled={locked || state.confirm || state.loading} onClick={() => void model.more()}>
            다음 페이지
          </button>
        ) : null}
        <button className={communicationPrimary} type="button"
          disabled={locked || state.confirm || state.loading || state.selected.length === 0} onClick={model.ask}>
          선택 {state.selected.length}곳 재수집 확인
        </button>
      </div>
      {state.confirm ? (
        <section className="grid gap-2 rounded-xl bg-white p-4" aria-label="사진 재수집 확인">
          <p>선택한 {state.selected.length}곳의 사진 재수집을 접수할까요?</p>
          <div className="flex flex-wrap gap-2">
            <button className={communicationPrimary} type="button" onClick={() => void model.submit()}>
              접수
            </button>
            <button className={communicationSecondary} type="button" onClick={model.cancel}>취소</button>
          </div>
        </section>
      ) : null}
      {state.pending.length > 0 ? (
        <section className="grid gap-2" aria-label="처리 대기">
          <p role="status">
            {state.running ? '선택한 장소를 접수하는 중이에요.' : '접수 요청이 중단됐어요.'}
          </p>
          <ul className="grid gap-1 text-sm">
            {state.pending.map((candidate, index) => (
              <li key={candidate.publicPlaceId}>
                {candidate.name ?? '장소 ' + candidate.publicPlaceId} · {index < state.uncertainCount ? '접수 결과 확인 중' : '미처리'}
              </li>
            ))}
          </ul>
          {!state.running ? (
            <button className={communicationSecondary} type="button" onClick={() => void model.resume()}>
              같은 요청으로 이어서 확인
            </button>
          ) : null}
        </section>
      ) : null}
      {state.outcomes.length > 0 ? (
        <section className="grid gap-2" aria-label="사진 재수집 접수 결과">
          <h3 className="font-bold">접수 결과</h3>
          <p className="text-sm">사진은 수집이 완료된 뒤 표시돼요.</p>
          <ul className="grid gap-2">
            {state.outcomes.map((result) => (
              <li className="grid gap-1 rounded-xl bg-white p-3 text-sm" key={result.publicPlaceId}>
                <strong>{result.name ?? '장소 ' + result.publicPlaceId}</strong>
                {result.address ? <span>{result.address}</span> : null}
                <span>
                  {result.reason === null ? '접수됨' : `건너뜀 · ${photoRepairReasons[result.reason]}`}
                </span>
                {result.retryAt ? <span>재시도 가능 {communicationTime(result.retryAt)}</span> : null}
              </li>
            ))}
          </ul>
        </section>
      ) : null}
    </section>
  );
}
