import { useEffect, useId, useRef } from 'react';
import type { RetentionBatch, RetentionBatchReceipt, RetentionAudience } from '@pinpop/shared/retention-notification';
import {
  CommunicationEmpty,
  CommunicationError,
  communicationField,
  communicationPrimary,
  communicationSecondary,
  communicationTime,
} from '../support';
import type { RetentionOperationsController, RetentionOperationsState } from './retention-model';

const audienceLabel: Readonly<Record<RetentionAudience, string>> = {
  SELF_TEST: '내 기기로 테스트',
  REGISTERED: '푸시 수신 대상에게 보내기',
};
const totals = {
  pendingCount: '대기',
  inProgressCount: '전송 중',
  acceptedCount: 'APNs 수락',
  skippedCount: '건너뜀',
  failedCount: '실패',
  unknownCount: '결과 불명',
  expiredCount: '만료',
  deletedCount: '탈퇴',
} as const satisfies Partial<Record<keyof RetentionBatch, string>>;

function DispatchWindow({ window }: { window: Pick<RetentionBatchReceipt, 'opensAt' | 'expiresAt'> }) {
  return (
    <span>
      <time dateTime={window.opensAt}>{communicationTime(window.opensAt)}</time>
      {' ~ '}
      <time dateTime={window.expiresAt}>{communicationTime(window.expiresAt)}</time>
      {' (한국시간)'}
    </span>
  );
}

export function RetentionOperationsPanel({ model, state }: {
  model: RetentionOperationsController;
  state: RetentionOperationsState;
}) {
  const heading = useRef<HTMLHeadingElement>(null);
  const previewHeading = useRef<HTMLHeadingElement>(null);
  const title = useRef<HTMLInputElement>(null);
  const wasPreview = useRef(false);
  const radioGroup = useId();
  useEffect(() => {
    model.setOpen(true);
    heading.current?.focus();
    return () => model.setOpen(false);
  }, [model]);
  useEffect(() => {
    if (state.preview !== null) previewHeading.current?.focus();
    else if (wasPreview.current) title.current?.focus();
    wasPreview.current = state.preview !== null;
  }, [state.preview]);

  const operating = state.operation !== null;
  const canConfirm = !operating && (!state.writesUnavailable || state.retry);
  const preview = state.preview;
  return (
    <section aria-label="푸시 알림 관리" className="grid gap-4">
      <h2 ref={heading} tabIndex={-1} className="text-lg font-bold">
        푸시 알림
      </h2>
      {state.error ? <CommunicationError>{state.error}</CommunicationError> : null}

      {preview === null ? (
        <form
          className="grid gap-4 rounded-2xl bg-white p-4"
          onSubmit={(event) => {
            event.preventDefault();
            void model.preview();
          }}
        >
          <fieldset disabled={state.operation === 'preview' || state.retry} className="grid min-w-0 gap-4">
            <legend className="mb-3 font-semibold">알림 작성</legend>
            <fieldset className="grid gap-1">
              <legend className="text-sm font-semibold">발송 대상</legend>
              {(Object.keys(audienceLabel) as RetentionAudience[]).map((audience) => (
                <label key={audience} className="flex min-h-11 cursor-pointer items-center gap-2 text-sm">
                  <input
                    type="radio"
                    name={radioGroup}
                    checked={state.draft.audience === audience}
                    onChange={() => model.edit({ audience })}
                  />
                  {audienceLabel[audience]}
                </label>
              ))}
            </fieldset>
            <label className="grid gap-1 text-sm">
              제목
              <input
                ref={title}
                autoComplete="off"
                className={communicationField}
                value={state.draft.title}
                onChange={(event) => model.edit({ title: event.target.value })}
              />
              <span className="text-xs text-[#6a635a]">{Array.from(state.draft.title.trim()).length}/40자</span>
            </label>
            <label className="grid gap-1 text-sm">
              본문
              <textarea
                rows={3}
                className={communicationField}
                value={state.draft.body}
                onChange={(event) => model.edit({ body: event.target.value })}
              />
              <span className="text-xs text-[#6a635a]">{Array.from(state.draft.body.trim()).length}/120자</span>
            </label>
          </fieldset>
          <button type="submit" className={communicationPrimary} disabled={operating || state.writesUnavailable || state.retry}>
            {state.operation === 'preview' ? '미리보기 확인 중' : '미리보기'}
          </button>
        </form>
      ) : (
        <section aria-label="푸시 발송 확인" className="grid gap-3 rounded-2xl bg-white p-4">
          <h3 ref={previewHeading} tabIndex={-1} className="font-semibold">푸시 발송 확인</h3>
          <div className="grid gap-1 rounded-xl bg-[#f6f3ef] p-3 text-sm break-words">
            <p className="font-semibold">{preview.title}</p>
            <p>{preview.body}</p>
          </div>
          <dl className="grid gap-2 text-sm">
            <div><dt className="font-semibold">발송 대상</dt><dd>{audienceLabel[preview.audience]} · {preview.recipientCount}명</dd></div>
            <div><dt className="font-semibold">발송 시간</dt><dd><DispatchWindow window={preview} /></dd></div>
            <div>
              <dt className="font-semibold">미리보기 만료</dt>
              <dd><time dateTime={preview.previewExpiresAt}>{communicationTime(preview.previewExpiresAt)}</time> (한국시간)</dd>
            </div>
          </dl>
          {state.retry ? (
            <p role="status" className="text-sm">이전 발송 요청의 접수 결과를 확인해야 해요.</p>
          ) : null}
          <div className="flex flex-wrap gap-2">
            <button type="button" className={communicationPrimary} disabled={!canConfirm} onClick={() => void model.confirm()}>
              {state.operation === 'confirm' ? '발송 접수 확인 중' : state.retry ? '같은 요청으로 접수 확인' :
                preview.audience === 'SELF_TEST' ? '테스트 발송 접수' : '푸시 발송 접수'}
            </button>
            {!state.retry ? (
              <button type="button" className={communicationSecondary} disabled={state.operation === 'confirm'} onClick={() => model.cancelPreview()}>
                수정하기
              </button>
            ) : null}
          </div>
        </section>
      )}

      {state.receipt ? (
        <div role="status" className="grid gap-1 rounded-xl bg-[#effaf7] p-3 text-sm">
          <strong>발송 요청을 접수했어요.</strong>
          <p><DispatchWindow window={state.receipt} /></p>
        </div>
      ) : null}

      <section aria-label="푸시 발송 이력" className="grid gap-2">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <h3 className="font-semibold">발송 이력</h3>
          <button className={communicationSecondary} type="button" disabled={operating} onClick={() => void model.refresh()}>
            발송 이력 새로고침
          </button>
        </div>
        {state.operation === 'history' ? <p role="status" className="text-sm">발송 이력을 불러오는 중이에요.</p> : null}
        {state.history?.length === 0 ? <CommunicationEmpty>발송 이력이 없어요.</CommunicationEmpty> : null}
        {state.history?.length ? (
          <>
            <p className="text-xs leading-5 text-[#6a635a]">APNs 수락은 Apple 서버가 알림 전송 요청을 받은 건수예요.</p>
            <ul className="grid gap-2">
              {state.history.map((batch) => (
                <li key={batch.batchId} className="grid gap-2 rounded-2xl border border-[#eadfd0] bg-white p-3 text-sm">
                  <div className="flex flex-wrap items-baseline gap-x-2">
                    <strong>{audienceLabel[batch.audience]}</strong>
                    <span>대상 {batch.recipientCount}명 · {batch.closedAt !== null ? '처리 종료' : '접수'}</span>
                  </div>
                  <p>접수 시각 <time dateTime={batch.createdAt}>{communicationTime(batch.createdAt)}</time></p>
                  <p>발송 시간 <DispatchWindow window={batch} /></p>
                  <dl className="grid grid-cols-2 gap-1 text-xs leading-5">
                    {(Object.keys(totals) as (keyof typeof totals)[]).map((field) => (
                      <div className="flex flex-wrap gap-x-1" key={field}>
                        <dt>{totals[field]}</dt>
                        <dd>{batch[field]}명</dd>
                      </div>
                    ))}
                  </dl>
                </li>
              ))}
            </ul>
          </>
        ) : null}
      </section>
    </section>
  );
}
