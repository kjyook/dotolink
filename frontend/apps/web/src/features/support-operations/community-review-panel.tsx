import { useEffect } from 'react';
import { COMMUNITY_REPORT_REASONS, type CommunityReportQueueItem } from '@pinpop/shared/community-board';
import { CommunicationEmpty, CommunicationError, communicationPrimary, communicationSecondary, communicationTime } from '../support';
import {
  communityActionLabel, communityActions, communityReasonLabels, communityStateLabels, communityTargetKey, communityTargetLabels,
  type CommunityReviewController, type CommunityReviewState,
} from './community-review-model';

const reasons = (item: CommunityReportQueueItem) =>
  COMMUNITY_REPORT_REASONS.filter(reason => item.reasons[reason] > 0).map(reason => `${communityReasonLabels[reason]} ${item.reasons[reason]}`).join(' · ');
const hiddenTone = 'bg-[#fbedec] text-[#d9534f]';
const openTone = 'bg-[#fff3e6] text-[#c2721f]';
const removeButton = 'min-h-11 rounded-[10px] border border-[#f2c9c7] bg-white px-3 text-xs font-bold text-[#d9534f] disabled:opacity-50';

/** F1–F3: the community report queue with RESTORE, REMOVE (confirmed) and DISMISS, or the no-permission / switched-off card. */
export function CommunityReviewPanel({ model, state }: { model: CommunityReviewController; state: CommunityReviewState }) {
  useEffect(() => {
    model.setVisible(true);
    return () => model.setVisible(false);
  }, [model]);
  if (state.access === 'forbidden' || state.access === 'closed') {
    return (
      <section className="grid justify-items-center gap-2 rounded-[24px] bg-white px-6 py-10 text-center" aria-label="커뮤니티 신고 검토">
        <h2 className="text-lg font-bold text-[#3b2a1f]">
          {state.access === 'forbidden' ? '커뮤니티 신고를 볼 권한이 없어요' : '커뮤니티 기능이 꺼져 있어요'}
        </h2>
        <p className="text-sm text-[#8a6650]">
          {state.access === 'forbidden' ? 'support.manage 권한이 있는 운영자만 검토할 수 있어요.' : '서버 flag가 켜지면 신고 목록이 여기에 보여요.'}
        </p>
      </section>
    );
  }
  const locked = model.locked();
  const hidden = state.items.filter(item => item.state === 'HIDDEN').length;
  return (
    <section className="grid gap-3" aria-label="커뮤니티 신고 검토">
      <div className="flex flex-wrap items-center gap-2">
        <h2 className="text-lg font-bold text-[#3b2a1f]">커뮤니티 신고 검토</h2>
        <span className={'rounded-full px-2 py-0.5 text-xs font-bold ' + openTone}>대기 {state.items.length}</span>
        {hidden > 0 ? <span className={'rounded-full px-2 py-0.5 text-xs font-bold ' + hiddenTone}>자동 숨김 {hidden}</span> : null}
      </div>
      <p className="text-sm leading-6 text-[#8a6650]">
        서로 다른 이웃 3명이 신고한 글·댓글은 자동으로 숨겨져요. 복구하면 기존 신고는 종결되고, 다시 숨기려면 새 신고 3건이 필요해요. 삭제한 글은 30일 뒤 완전히 지워져요.
      </p>
      {state.message ? <p className="rounded-xl bg-[#effaf7] p-3 text-sm leading-7" role="status">{state.message}</p> : null}
      {state.error ? <CommunicationError>{state.error}</CommunicationError> : null}
      {state.loading ? <p role="status">커뮤니티 신고를 불러오는 중이에요.</p> : null}
      {!state.loading && state.access === 'allowed' && state.items.length === 0 ? <CommunicationEmpty>검토할 신고가 없어요.</CommunicationEmpty> : null}
      {state.items.length > 0 ? (
        <ul className="grid gap-2">
          {state.items.map(item => (
            <li key={item.targetKind + ':' + item.targetId} className="grid gap-2 rounded-xl border border-[#eadfd0] bg-white p-3 text-sm">
              <div className="flex flex-wrap items-center gap-2">
                <strong className="text-[#3b2a1f]">{communityTargetLabels[item.targetKind]}</strong>
                <span className={'rounded-full px-2 py-0.5 text-xs font-bold ' + (item.state === 'HIDDEN' ? hiddenTone : openTone)}>
                  {communityStateLabels[item.state]}
                </span>
                <span className="font-bold text-[#3b2a1f]">신고 {item.reportCount}</span>
                <span className="text-xs text-[#8a6650]">{communicationTime(item.lastReportedAt)}</span>
              </div>
              <p className="text-xs text-[#8a6650]">{reasons(item)}</p>
              <p className="break-words text-[#3b2a1f]">{item.snapshot ?? (item.targetKind === 'USER' ? '(이웃 신고)' : '(본문 없음)')}</p>
              <p className="text-xs text-[#8a6650]">{item.authorDisplayName}</p>
              <div className="flex flex-wrap gap-2">
                {communityActions(item).map(action => (
                  <button key={action} type="button" disabled={locked || state.loading || state.confirm !== null}
                    className={action === 'REMOVE' ? removeButton : action === 'RESTORE' ? communicationPrimary : communicationSecondary}
                    onClick={() => void model.choose(item, action)}>
                    {communityActionLabel(item, action)}
                  </button>
                ))}
              </div>
              {state.confirm && communityTargetKey(state.confirm.item) === communityTargetKey(item) ? (
                <div className="grid gap-2 rounded-xl bg-[#fbedec] p-3" role="group" aria-label="커뮤니티 삭제 확인">
                  <p>이 {communityTargetLabels[item.targetKind]}을 삭제할까요? 모두에게 보이지 않고 30일 뒤 완전히 지워져요.</p>
                  <div className="flex flex-wrap gap-2">
                    <button className={removeButton} type="button" onClick={() => void model.confirm()}>삭제</button>
                    <button className={communicationSecondary} type="button" onClick={model.cancel}>취소</button>
                  </div>
                </div>
              ) : null}
            </li>
          ))}
        </ul>
      ) : null}
      <div className="flex flex-wrap gap-2">
        <button className={communicationSecondary} type="button" disabled={locked || state.loading} onClick={() => void model.refresh()}>
          목록 처음부터
        </button>
        {state.nextCursor !== null ? (
          <button className={communicationSecondary} type="button" disabled={locked || state.loading} onClick={() => void model.more()}>
            다음 페이지
          </button>
        ) : null}
      </div>
      {state.pending && !state.running ? (
        <section className="grid gap-2" aria-label="처리 확인 대기">
          <p role="status">처리 요청이 중단됐어요.</p>
          <button className={communicationSecondary} type="button" onClick={() => void model.resume()}>같은 요청으로 이어서 확인</button>
        </section>
      ) : null}
      {state.running ? <p role="status">신고를 처리하는 중이에요.</p> : null}
    </section>
  );
}
