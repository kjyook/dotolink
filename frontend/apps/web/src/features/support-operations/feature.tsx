'use client';
import Link from 'next/link';
import { useEffect, useRef, useState, useSyncExternalStore } from 'react';
import { ANNOUNCEMENT_CATEGORIES, ANNOUNCEMENT_STATUSES } from '@pinpop/shared/announcements';
import {
  SUPPORT_CATEGORIES,
  SUPPORT_REPLY_STATES,
  SUPPORT_REVIEW_STATES,
} from '@pinpop/shared/support';
import { ProductSheet } from '../../components/layout/product-sheet';
import { announcementCategoryLabel } from '../announcements';
import {
  CommunicationEmpty,
  CommunicationError,
  communicationButton,
  communicationField,
  communicationPrimary,
  communicationSecondary,
  communicationTime,
} from '../support';
import { supportCategoryLabel } from '../support';
import { useSupportOperationsSession } from './provider';
import { CommunityReviewPanel } from './community-review-panel';
import { PhotoRepairPanel } from './photo-repair-panel';
import { RetentionOperationsPanel } from './retention-panel';
import type { OperatorFilters, WebOperatorController } from './model';

const none = () => null;
const noSubscribe = () => () => undefined;
const MARKER = '__pinpopOperatorEditor';
const noticeStatusLabel = { DRAFT: '초안', PUBLISHED: '게시 중', WITHDRAWN: '게시 취소' } as const;
const deliveryLabel = {
  PENDING: '전송 대기',
  IN_FLIGHT: '전송 중',
  SENT: '알림 전송 완료',
  FAILED: '알림 전송 실패',
} as const;
function Filters({ model }: { readonly model: WebOperatorController }) {
  const [filters, setFilters] = useState<OperatorFilters>(() => ({ ...model.snapshot().filters }));
  const state = model.snapshot();
  const field = (key: keyof OperatorFilters, value: string) =>
    setFilters((previous) => ({ ...previous, [key]: value }));
  return (
    <form
      className="grid gap-3 rounded-2xl bg-white p-4"
      onSubmit={(event) => {
        event.preventDefault();
        model.filters(filters);
      }}
    >
      {state.tab === 'tickets' ? (
        <>
          <label className="grid gap-1 text-sm">
            문의 유형
            <select
              className={communicationField}
              value={filters.category}
              onChange={(event) => field('category', event.target.value)}
            >
              <option value="">전체 유형</option>
              {SUPPORT_CATEGORIES.map((value) => (
                <option key={value} value={value}>
                  {supportCategoryLabel[value]}
                </option>
              ))}
            </select>
          </label>
          <label className="grid gap-1 text-sm">
            운영 확인
            <select
              className={communicationField}
              value={filters.reviewState}
              onChange={(event) => field('reviewState', event.target.value)}
            >
              <option value="">전체 확인 상태</option>
              {SUPPORT_REVIEW_STATES.map((value) => (
                <option key={value} value={value}>
                  {value === 'REVIEWED' ? '확인 완료' : '미확인'}
                </option>
              ))}
            </select>
          </label>
          <label className="grid gap-1 text-sm">
            답변 상태
            <select
              className={communicationField}
              value={filters.replyState}
              onChange={(event) => field('replyState', event.target.value)}
            >
              <option value="">전체 답변 상태</option>
              {SUPPORT_REPLY_STATES.map((value) => (
                <option key={value} value={value}>
                  {value === 'REPLIED' ? '답변 완료' : '답변 대기'}
                </option>
              ))}
            </select>
          </label>
          <label className="grid gap-1 text-sm">
            접수 번호 (전체 번호)
            <input
              autoComplete="off"
              className={communicationField}
              placeholder="SUP-로 시작하는 전체 번호"
              value={filters.ticketNumber}
              onChange={(event) => field('ticketNumber', event.target.value)}
            />
          </label>
        </>
      ) : (
        <label className="grid gap-1 text-sm">
          공지 상태
          <select
            className={communicationField}
            value={filters.status}
            onChange={(event) => field('status', event.target.value)}
          >
            <option value="">전체 상태</option>
            {ANNOUNCEMENT_STATUSES.map((value) => (
              <option key={value} value={value}>
                {noticeStatusLabel[value]}
              </option>
            ))}
          </select>
        </label>
      )}
      <button className={communicationSecondary} disabled={model.locked()} type="submit">
        필터 적용
      </button>
    </form>
  );
}
function useEditorHistory(model: WebOperatorController | null, open: boolean) {
  const active = useRef(false);
  useEffect(() => {
    const push = () => {
      if (window.history.state?.[MARKER] !== true)
        window.history.pushState(
          { ...(window.history.state ?? {}), [MARKER]: true },
          '',
          window.location.href,
        );
      active.current = true;
    };
    if (!open || model === null) {
      if (active.current && window.history.state?.[MARKER] === true) {
        active.current = false;
        window.history.back();
      }
      return;
    }
    push();
    const back = () => {
      if (!active.current) return;
      active.current = false;
      if (model.snapshot().confirm) model.cancelConfirm();
      else model.closeEditor();
      if (model.snapshot().editor !== null || model.snapshot().confirm !== null) push();
    };
    window.addEventListener('popstate', back);
    return () => window.removeEventListener('popstate', back);
  }, [model, open]);
}
export function SupportOperationsScreen() {
  const session = useSupportOperationsSession();
  const model = session.model;
  const state = useSyncExternalStore(
    model?.subscribe ?? noSubscribe,
    model?.snapshot ?? none,
    none,
  );
  const photo = useSyncExternalStore(model?.photos.subscribe ?? noSubscribe, model?.photos.snapshot ?? none, none);
  const [photoOwner, setPhotoOwner] = useState<WebOperatorController | null>(null);
  const photoOpen = model !== null && photoOwner === model;
  const community = useSyncExternalStore(model?.community.subscribe ?? noSubscribe, model?.community.snapshot ?? none, none);
  const [communityOwner, setCommunityOwner] = useState<WebOperatorController | null>(null);
  const communityOpen = model !== null && communityOwner === model && !photoOpen;
  const retention = useSyncExternalStore(model?.retention.subscribe ?? noSubscribe, model?.retention.snapshot ?? none, none);
  const [retentionOwner, setRetentionOwner] = useState<WebOperatorController | null>(null);
  const canSendPush = state?.capabilities.includes('announcement.manage') === true;
  const retentionOpen = model !== null && retentionOwner === model && canSendPush;
  const title = useRef<HTMLInputElement>(null);
  const body = useRef<HTMLTextAreaElement>(null);
  const reply = useRef<HTMLTextAreaElement>(null);
  const heading = useRef<HTMLHeadingElement>(null);
  useEditorHistory(model, state?.editor != null || state?.confirm != null);
  useEffect(() => {
    if (state?.field === 'title') title.current?.focus();
    else if (state?.field === 'body') (state.editor === 'ticket' ? reply : body).current?.focus();
  }, [state?.error, state?.field, state?.editor]);
  useEffect(() => {
    if (state?.confirm) heading.current?.focus();
  }, [state?.confirm]);
  const dialogOpen = model && state && (state.editor !== null || state.confirm !== null);
  return (
    <main
      id="main-content"
      className="mx-auto grid w-full max-w-[480px] content-start gap-4 px-5 pt-3 pb-10 text-[#1e1b18]"
    >
      <header className="flex flex-wrap items-center justify-between gap-2">
        <h1 className="text-xl leading-8 font-bold">운영함</h1>
        <Link prefetch={false} className={communicationButton} href="/me">
          마이페이지로
        </Link>
      </header>
      {model?.owns() && state?.capabilities.some(capability => capability === 'support.manage' || capability === 'announcement.manage')
        && !dialogOpen && !model.dirty() && !model.locked() ? (
        <Link className={communicationSecondary} prefetch={false} href="/ops/places">
          장소 관리
        </Link>
      ) : null}
      {model?.owns() && (photo?.allowed || state?.capabilities.includes('support.manage') || canSendPush) && !dialogOpen ? (
        <nav aria-label="운영 기능" className="flex flex-wrap gap-2">
          {photo?.allowed ? (
            <button
              className={communicationSecondary}
              type="button"
              aria-current={photoOpen ? 'page' : undefined}
              disabled={model.locked() || model.dirty() || model.community.locked()}
              onClick={() => { setCommunityOwner(null); setRetentionOwner(null); setPhotoOwner(photoOpen ? null : model); }}
            >
              {photoOpen ? '문의·공지 관리' : '사진 복구'}
            </button>
          ) : null}
          {state?.capabilities.includes('support.manage') ? (
            <button
              className={communicationSecondary}
              type="button"
              aria-current={communityOpen ? 'page' : undefined}
              disabled={model.locked() || model.dirty() || model.photos.locked() || model.community.locked()}
              onClick={() => { setPhotoOwner(null); setRetentionOwner(null); setCommunityOwner(communityOpen ? null : model); }}
            >
              {communityOpen ? '문의·공지 관리' : '커뮤니티 신고'}
            </button>
          ) : null}
          {canSendPush ? (
            <button
              className={communicationSecondary}
              type="button"
              aria-current={retentionOpen ? 'page' : undefined}
              disabled={model.locked() || model.dirty() || model.photos.locked() || model.community.locked()}
              onClick={() => {
                setPhotoOwner(null);
                setCommunityOwner(null);
                setRetentionOwner(retentionOpen ? null : model);
              }}
            >
              {retentionOpen ? '문의·공지 관리' : '푸시 알림'}
            </button>
          ) : null}
        </nav>
      ) : null}
      {model?.owns() && photo && !photo.allowed && photo.error && !dialogOpen ? (
        <div className="grid gap-2">
          <CommunicationError>{photo.error}</CommunicationError>
          <button
            className={communicationSecondary}
            type="button"
            disabled={photo.loading}
            onClick={() => void model.photos.refresh()}
          >
            사진 복구 목록 다시 시도
          </button>
        </div>
      ) : null}
      {!state || !model ? (
        <>
          {session.preparing ? <p role="status">운영 계정 상태를 확인하고 있어요.</p> : null}
          {session.error ? (
            <CommunicationError>로그인 상태를 확인하지 못했어요.</CommunicationError>
          ) : null}
          <button
            className={communicationSecondary}
            onClick={session.retry}
            disabled={session.preparing}
            type="button"
          >
            다시 확인
          </button>
        </>
      ) : !model.owns() ? (
        <CommunicationEmpty>계정 상태를 다시 확인해 주세요.</CommunicationEmpty>
      ) : retentionOpen && retention ? (
        <RetentionOperationsPanel state={retention} model={model.retention} />
      ) : photoOpen && photo?.allowed ? (
        <PhotoRepairPanel state={photo} model={model.photos} />
      ) : communityOpen && community ? (
        <CommunityReviewPanel state={community} model={model.community} />
      ) : (
        <>
          {state.message ? (
            <p className="rounded-xl bg-[#effaf7] p-3 text-sm leading-7" role="status">
              {state.message}
            </p>
          ) : null}
          {state.error && !dialogOpen ? (
            <CommunicationError>{state.error}</CommunicationError>
          ) : null}
          {state.loading ? <p role="status">운영 자료를 불러오는 중이에요.</p> : null}
          {state.admitted && state.capabilities.length === 0 ? (
            <>
              <CommunicationEmpty>이 계정에는 운영 권한이 없어요.</CommunicationEmpty>
              <button
                className={communicationSecondary}
                onClick={() => {
                  void model.refresh();
                }}
                type="button"
              >
                권한 다시 확인
              </button>
            </>
          ) : state.capabilities.length > 0 ? (
            <>
              {state.uncertain ? (
                <section
                  className="grid gap-3 rounded-2xl bg-white p-4"
                  aria-label="미확정 운영 요청"
                >
                  <p className="text-sm leading-7">
                    {state.pendingLabel} 결과를 아직 확인하지 못했어요. 다른 작업을 보내기 전에 같은
                    요청의 결과를 확인해 주세요.
                  </p>
                  {!state.expired ? (
                    <button
                      className={communicationPrimary}
                      disabled={state.busy}
                      onClick={() => {
                        void model.retryMutation();
                      }}
                      type="button"
                    >
                      같은 요청으로 결과 확인
                    </button>
                  ) : (
                    <>
                      <button
                        className={communicationSecondary}
                        onClick={() => {
                          void model.refresh();
                        }}
                        type="button"
                      >
                        최신 자료 확인
                      </button>
                      <button
                        className={communicationSecondary}
                        onClick={() => model.clearExpired()}
                        type="button"
                      >
                        입력 비우기 확인
                      </button>
                    </>
                  )}
                </section>
              ) : null}
              <nav className="flex flex-wrap gap-2" aria-label="운영 자료">
                {model.has('support.read') || model.has('support.manage') ? (
                  <button
                    className={communicationSecondary}
                    aria-current={state.tab === 'tickets' ? 'page' : undefined}
                    disabled={model.locked()}
                    onClick={() => model.tab('tickets')}
                    type="button"
                  >
                    문의 관리
                  </button>
                ) : null}
                {model.has('announcement.manage') ? (
                  <button
                    className={communicationSecondary}
                    aria-current={state.tab === 'announcements' ? 'page' : undefined}
                    disabled={model.locked()}
                    onClick={() => model.tab('announcements')}
                    type="button"
                  >
                    공지 관리
                  </button>
                ) : null}
                <button
                  className={communicationSecondary}
                  onClick={() => {
                    void model.refresh();
                  }}
                  type="button"
                >
                  새로고침
                </button>
              </nav>
              <Filters key={state.tab} model={model} />
              {state.tab === 'tickets' ? (
                <>
                  {!state.loading && !state.error && state.tickets.length === 0 ? (
                    <CommunicationEmpty>조건에 맞는 문의가 없어요.</CommunicationEmpty>
                  ) : null}
                  <ul className="grid gap-3">
                    {state.tickets.map((ticket) => (
                      <li key={ticket.ticketId}>
                        <button
                          className="grid min-h-11 w-full gap-2 rounded-2xl bg-white p-4 text-left outline-offset-2 focus-visible:outline-2 focus-visible:outline-[var(--pp-color-focus-ring)]"
                          disabled={model.locked()}
                          onClick={() => model.openTicket(ticket.ticketId)}
                          type="button"
                        >
                          <strong className="leading-7 break-words">{ticket.title}</strong>
                          <span className="text-xs leading-6 break-words">
                            {ticket.ticketNumber} · {supportCategoryLabel[ticket.category]}
                          </span>
                          <span className="text-xs leading-6 text-[#6a635a]">
                            {communicationTime(ticket.receivedAt)}
                          </span>
                          <span className="text-xs leading-6">
                            {ticket.reviewState === 'REVIEWED' ? '운영 확인 완료' : '운영 미확인'} ·{' '}
                            {ticket.replyState === 'REPLIED' ? '답변 완료' : '답변 대기'} ·{' '}
                            {deliveryLabel[ticket.deliveryState]}
                          </span>
                        </button>
                      </li>
                    ))}
                  </ul>
                </>
              ) : (
                <>
                  <button
                    className={communicationPrimary}
                    disabled={model.locked()}
                    onClick={() => model.openAnnouncement(null)}
                    type="button"
                  >
                    새 공지 작성
                  </button>
                  {!state.loading && !state.error && state.notices.length === 0 ? (
                    <CommunicationEmpty>조건에 맞는 공지가 없어요.</CommunicationEmpty>
                  ) : null}
                  <ul className="grid gap-3">
                    {state.notices.map((notice) => (
                      <li key={notice.id}>
                        <button
                          className="grid min-h-11 w-full gap-2 rounded-2xl bg-white p-4 text-left outline-offset-2 focus-visible:outline-2 focus-visible:outline-[var(--pp-color-focus-ring)]"
                          disabled={model.locked()}
                          onClick={() => model.openAnnouncement(notice.id)}
                          type="button"
                        >
                          <span className="text-xs">
                            {noticeStatusLabel[notice.status]} ·{' '}
                            {announcementCategoryLabel[notice.category]} · 수정 {notice.revision}
                          </span>
                          <strong className="leading-7 break-words">{notice.title}</strong>
                          <span className="text-xs leading-6 text-[#6a635a]">
                            {communicationTime(notice.updatedAt)}
                          </span>
                        </button>
                      </li>
                    ))}
                  </ul>
                </>
              )}
              {state.cursor ? (
                <button
                  className={communicationSecondary}
                  disabled={state.loading || model.locked()}
                  onClick={() => model.next()}
                  type="button"
                >
                  자료 더 보기
                </button>
              ) : null}
            </>
          ) : null}
          {dialogOpen ? (
            <ProductSheet
              blockBackground
              label={
                state.confirm ?? (state.editor === 'ticket' ? '운영 문의 상세' : '운영 공지 작성')
              }
              onClose={() => (state.confirm ? model.cancelConfirm() : model.closeEditor())}
              restoreFocusWhen={() => model.owns() && window.location.pathname === '/ops/support'}
              tone="canvas"
            >
              {state.confirm ? (
                <>
                  <h2 className="text-xl leading-8 font-bold" ref={heading} tabIndex={-1}>
                    {state.confirm}
                  </h2>
                  <p className="text-sm leading-7">
                    {state.discard
                      ? '작성 중인 입력을 지우면 되돌릴 수 없어요. 미확정 요청은 이미 반영됐을 수 있어요.'
                      : '확인한 내용으로 요청합니다. 답변은 게시 후 수정하거나 추가할 수 없어요. 운영 확인과 알림 전송 상태는 별개예요.'}
                  </p>
                  {!state.discard ? (
                    <p className="max-h-52 overflow-y-auto rounded-xl bg-white p-4 text-sm leading-7 break-words whitespace-pre-wrap">
                      {state.editor === 'ticket'
                        ? state.replyDraft || '명시적으로 선택한 운영 작업'
                        : state.draft.title + '\n' + state.draft.body}
                    </p>
                  ) : null}
                  <button
                    className={communicationPrimary}
                    disabled={state.busy}
                    onClick={() => {
                      if (state.discard) model.confirmDiscard();
                      else void model.confirmMutation();
                    }}
                    type="button"
                  >
                    {state.discard ? '입력을 지우고 진행' : '확인하고 진행'}
                  </button>
                  <button
                    className={communicationSecondary}
                    onClick={() => model.cancelConfirm()}
                    type="button"
                  >
                    돌아가기
                  </button>
                </>
              ) : (
                <>
                  <header className="flex items-center gap-2">
                    <h2 className="min-w-0 flex-1 text-xl leading-8 font-bold">
                      {state.editor === 'ticket' ? '운영 문의 상세' : '공지 작성'}
                    </h2>
                    <button
                      className={communicationButton}
                      onClick={() => model.closeEditor()}
                      aria-label="운영 상세 닫기"
                      type="button"
                    >
                      ×
                    </button>
                  </header>
                  {state.error ? <CommunicationError>{state.error}</CommunicationError> : null}
                  {state.loading ? <p role="status">최신 자료를 불러오는 중이에요.</p> : null}
                  {state.busy ? <p role="status">요청 결과를 확인하고 있어요.</p> : null}
                  {state.uncertain ? (
                    <>
                      <p className="text-sm leading-7">
                        결과가 불명확해 입력과 요청 키를 보존했어요. 창을 닫아도 서버 요청이
                        취소되는 것은 아니에요.
                      </p>
                      {!state.expired ? (
                        <button
                          className={communicationPrimary}
                          disabled={state.busy}
                          onClick={() => {
                            void model.retryMutation();
                          }}
                          type="button"
                        >
                          같은 요청으로 결과 확인
                        </button>
                      ) : (
                        <>
                          <button
                            className={communicationSecondary}
                            onClick={() => {
                              void model.refresh();
                            }}
                            type="button"
                          >
                            최신 자료 확인
                          </button>
                          <button
                            className={communicationSecondary}
                            onClick={() => model.clearExpired()}
                            type="button"
                          >
                            입력 비우기 확인
                          </button>
                        </>
                      )}
                    </>
                  ) : null}
                  {state.editor === 'ticket' && state.ticket ? (
                    <>
                      <article className="grid gap-3 rounded-2xl bg-white p-4">
                        <p className="text-xs leading-6">
                          {state.ticket.ticketNumber} ·{' '}
                          {supportCategoryLabel[state.ticket.category]}
                        </p>
                        <h3 className="text-lg leading-8 font-bold break-words">
                          {state.ticket.title}
                        </h3>
                        <p className="text-xs leading-6">
                          접수 {communicationTime(state.ticket.receivedAt)} · 대기 약{' '}
                          {state.waitMinutes}분
                        </p>
                        <p className="text-sm leading-7 break-words whitespace-pre-wrap">
                          {state.ticket.body}
                        </p>
                        {state.ticket.diagnostics ? (
                          <dl className="grid grid-cols-[auto_1fr] gap-x-3 gap-y-1 text-xs leading-6">
                            <dt>플랫폼</dt>
                            <dd>{state.ticket.diagnostics.platform}</dd>
                            <dt>앱 / 빌드</dt>
                            <dd className="break-words">
                              {state.ticket.diagnostics.appVersion ?? '없음'} /{' '}
                              {state.ticket.diagnostics.buildVersion ?? '없음'}
                            </dd>
                            <dt>OS / 화면</dt>
                            <dd>
                              {state.ticket.diagnostics.osMajor ?? '없음'} /{' '}
                              {state.ticket.diagnostics.screen}
                            </dd>
                          </dl>
                        ) : (
                          <p className="text-xs">진단 정보 미첨부</p>
                        )}
                      </article>
                      <section className="grid gap-3 rounded-2xl bg-white p-4">
                        <h3 className="font-bold">운영 확인</h3>
                        <p className="text-sm leading-7">
                          {state.ticket.review.state === 'REVIEWED'
                            ? '최초 확인 ' + communicationTime(state.ticket.review.reviewedAt!)
                            : '아직 명시적으로 확인하지 않았어요.'}
                        </p>
                        {model.has('support.manage') &&
                        state.ticket.review.state === 'UNREVIEWED' ? (
                          <button
                            className={communicationSecondary}
                            disabled={model.locked() || state.loading}
                            onClick={() => model.ask('acknowledge')}
                            type="button"
                          >
                            운영 확인 처리
                          </button>
                        ) : null}
                      </section>
                      <section className="grid gap-3 rounded-2xl bg-white p-4">
                        <h3 className="font-bold">답변 {state.ticket.reply ? '완료' : '대기'}</h3>
                        {state.ticket.reply ? (
                          <>
                            <p className="text-sm leading-7 break-words whitespace-pre-wrap">
                              {state.ticket.reply.body}
                            </p>
                            <p className="text-xs leading-6">
                              {communicationTime(state.ticket.reply.publishedAt)} · 운영팀
                            </p>
                            {state.replyDraft ? (
                              <p className="text-xs leading-6 break-words whitespace-pre-wrap text-[#6a635a]">
                                미게시 초안: {state.replyDraft}
                              </p>
                            ) : null}
                          </>
                        ) : model.has('support.manage') ? (
                          <form
                            className="grid gap-3"
                            onSubmit={(event) => {
                              event.preventDefault();
                              model.ask('reply');
                            }}
                          >
                            <label className="grid gap-2 text-sm">
                              운영팀 답변
                              <textarea
                                aria-invalid={state.field === 'body'}
                                className={communicationField + ' min-h-36 resize-y'}
                                disabled={model.locked()}
                                ref={reply}
                                rows={6}
                                value={state.replyDraft}
                                onChange={(event) => model.editReply(event.target.value)}
                              />
                            </label>
                            <p className="text-right text-xs">
                              {[...state.replyDraft].length} / 5,000자
                            </p>
                            <p className="text-xs leading-6">
                              문의당 답변은 한 번만 게시할 수 있어요. 게시 후에는 수정·추가하지
                              않아요.
                            </p>
                            <button
                              className={communicationPrimary}
                              disabled={model.locked() || state.loading}
                              type="submit"
                            >
                              답변 게시 확인
                            </button>
                          </form>
                        ) : (
                          <p className="text-sm">
                            조회 권한으로 보고 있어요. 답변 작성 권한은 없어요.
                          </p>
                        )}
                      </section>
                      <section className="grid gap-3 rounded-2xl bg-white p-4">
                        <h3 className="font-bold">Discord 알림</h3>
                        <p className="text-sm leading-7">
                          {deliveryLabel[state.ticket.delivery.state]} · 전체{' '}
                          {state.ticket.delivery.attempts}/9회 · 수동{' '}
                          {state.ticket.delivery.manualAttempts}/3회
                        </p>
                        {state.ticket.delivery.lastFailure ? (
                          <p className="text-xs">실패 분류: {state.ticket.delivery.lastFailure}</p>
                        ) : null}
                        {state.ticket.delivery.nextAttemptAt ? (
                          <p className="text-xs">
                            다음 전송 예정 {communicationTime(state.ticket.delivery.nextAttemptAt)}
                          </p>
                        ) : null}
                        <p className="text-xs leading-6">
                          알림 전송은 운영 확인·답변과 별개예요. 전송 실패에도 접수 내용과 답변은
                          유지돼요.
                        </p>
                        {model.has('support.manage') &&
                        state.ticket.delivery.state === 'FAILED' &&
                        state.ticket.delivery.manualAttempts < 3 &&
                        state.ticket.delivery.attempts < 9 ? (
                          <button
                            className={communicationSecondary}
                            disabled={model.locked() || state.loading}
                            onClick={() => model.ask('retry-notification')}
                            type="button"
                          >
                            알림 재전송 확인
                          </button>
                        ) : null}
                      </section>
                      <button
                        className={communicationSecondary}
                        onClick={() => {
                          void model.refresh();
                        }}
                        type="button"
                      >
                        상세 새로고침
                      </button>
                    </>
                  ) : state.editor === 'announcement' ? (
                    <form
                      className="grid gap-4"
                      onSubmit={(event) => {
                        event.preventDefault();
                        model.ask(
                          state.announcement ? 'update-announcement' : 'create-announcement',
                        );
                      }}
                    >
                      <p className="text-sm leading-7">
                        {state.announcement
                          ? noticeStatusLabel[state.announcement.status] +
                            ' · 수정 ' +
                            state.announcement.revision
                          : '새 공지는 초안으로 저장돼요. 발행은 저장 후 별도로 확인해요.'}
                      </p>
                      <label className="grid gap-2 text-sm">
                        공지 유형
                        <select
                          className={communicationField}
                          disabled={model.locked()}
                          value={state.draft.category}
                          onChange={(event) =>
                            model.editNotice({
                              category: event.target.value as typeof state.draft.category,
                            })
                          }
                        >
                          {ANNOUNCEMENT_CATEGORIES.map((value) => (
                            <option key={value} value={value}>
                              {announcementCategoryLabel[value]}
                            </option>
                          ))}
                        </select>
                      </label>
                      <label className="grid gap-2 text-sm">
                        공지 제목
                        <input
                          aria-invalid={state.field === 'title'}
                          className={communicationField}
                          disabled={model.locked()}
                          ref={title}
                          value={state.draft.title}
                          onChange={(event) => model.editNotice({ title: event.target.value })}
                        />
                        <span className="text-right text-xs">
                          {[...state.draft.title].length} / 80자
                        </span>
                      </label>
                      <label className="grid gap-2 text-sm">
                        공지 본문
                        <textarea
                          aria-invalid={state.field === 'body'}
                          className={communicationField + ' min-h-48 resize-y'}
                          disabled={model.locked()}
                          ref={body}
                          rows={8}
                          value={state.draft.body}
                          onChange={(event) => model.editNotice({ body: event.target.value })}
                        />
                        <span className="text-right text-xs">
                          {[...state.draft.body].length} / 10,000자
                        </span>
                      </label>
                      <label className="flex min-h-11 items-center gap-3 text-sm">
                        <input
                          type="checkbox"
                          disabled={model.locked()}
                          checked={state.draft.pinned}
                          onChange={(event) => model.editNotice({ pinned: event.target.checked })}
                        />
                        상단 고정
                      </label>
                      {state.conflict ? (
                        <CommunicationError>
                          입력은 보존했어요. 최신본을 명시적으로 다시 불러온 뒤 저장해 주세요.
                        </CommunicationError>
                      ) : null}
                      <button
                        className={communicationPrimary}
                        disabled={model.locked() || state.loading || state.conflict}
                        type="submit"
                      >
                        공지 저장 확인
                      </button>
                      {state.announcement && state.announcement.status !== 'PUBLISHED' ? (
                        <button
                          className={communicationSecondary}
                          disabled={model.locked() || state.loading || state.conflict}
                          onClick={() => model.ask('update-announcement', 'PUBLISHED')}
                          type="button"
                        >
                          공지 발행 확인
                        </button>
                      ) : null}
                      {state.announcement?.status === 'PUBLISHED' ? (
                        <button
                          className={communicationSecondary}
                          disabled={model.locked() || state.loading || state.conflict}
                          onClick={() => model.ask('update-announcement', 'WITHDRAWN')}
                          type="button"
                        >
                          게시 취소 확인
                        </button>
                      ) : null}
                      {state.announcement ? (
                        <button
                          className={communicationSecondary}
                          disabled={model.locked()}
                          onClick={() => model.reloadAnnouncement()}
                          type="button"
                        >
                          최신본 다시 불러오기
                        </button>
                      ) : null}
                      <p className="text-xs leading-6">
                        본문은 일반 텍스트로 표시돼요. HTML·Markdown·자동 링크는 지원하지 않아요.
                      </p>
                    </form>
                  ) : null}
                </>
              )}
            </ProductSheet>
          ) : null}
        </>
      )}
    </main>
  );
}
