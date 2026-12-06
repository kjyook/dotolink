'use client';

import {
  createContext,
  useContext,
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
  useSyncExternalStore,
  type ReactNode,
} from 'react';
import { SUPPORT_CATEGORIES } from '@pinpop/shared/support';
import { ProductSheet } from '../../components/layout/product-sheet';
import { useAuth } from '../auth';
import { WebSupportController } from './model';
import { WebSupportSession } from './session';
import {
  CommunicationEmpty,
  CommunicationError,
  SupportPrivacyNotice,
  communicationButton,
  communicationField,
  communicationPrimary,
  communicationSecondary,
  communicationTime,
  supportCategoryLabel,
} from './presentation';

export const supportEntryEnabled = process.env.NEXT_PUBLIC_PINPOP_SUPPORT_ENABLED === 'true';
type Session = Readonly<{
  model: WebSupportController | null;
  preparing: boolean;
  preparationOpen: boolean;
  preparationError: boolean;
  open(): void;
  closePreparation(): void;
}>;
const SupportContext = createContext<Session | null>(null);
const noSubscribe = () => () => undefined;
const noModel = () => null;
const MARKER = '__pinpopSupportSheet';

export function SupportSessionProvider({
  children,
  visible,
}: {
  readonly children: ReactNode;
  readonly visible: boolean;
}) {
  const auth = useAuth();
  const port = auth.communication;
  const ready =
    auth.state.kind === 'authenticated' &&
    !auth.state.account.policyAcceptanceRequired &&
    !auth.pendingLoginTutorial;
  const [session] = useState(() => new WebSupportSession());
  const state = useSyncExternalStore(session.subscribe, session.snapshot, session.snapshot);
  const [cleanupOwner] = useState<object>(() => ({}));
  useEffect(() => () => session.clear(), [session]);
  useLayoutEffect(
    () => port?.registerCleanup(cleanupOwner, session.clear),
    [cleanupOwner, port, session],
  );
  useLayoutEffect(() => {
    session.setContext(port ?? null, ready, visible, document.visibilityState === 'visible');
  }, [auth.principalEpoch, port, ready, session, visible]);
  useEffect(() => {
    const synchronize = () => {
      session.setContext(port ?? null, ready, visible, document.visibilityState === 'visible');
      session.refresh();
    };
    const beforeUnload = (event: BeforeUnloadEvent) => {
      if (session.shouldWarn()) {
        event.preventDefault();
        event.returnValue = '';
      }
    };
    window.addEventListener('focus', synchronize);
    document.addEventListener('visibilitychange', synchronize);
    window.addEventListener('beforeunload', beforeUnload);
    return () => {
      window.removeEventListener('focus', synchronize);
      document.removeEventListener('visibilitychange', synchronize);
      window.removeEventListener('beforeunload', beforeUnload);
    };
  }, [port, ready, session, visible]);
  return (
    <SupportContext.Provider
      value={{ ...state, open: session.open, closePreparation: session.closePreparation }}
    >
      {children}
    </SupportContext.Provider>
  );
}
function useSession() {
  const session = useContext(SupportContext);
  if (!session) throw new Error('Support session is not composed');
  return session;
}
export function useSupportEntry(): (() => void) | undefined {
  const session = useSession();
  return supportEntryEnabled ? session.open : undefined;
}
function useModalHistory(model: WebSupportController | null, open: boolean) {
  const markerActive = useRef(false);
  useEffect(() => {
    const push = () => {
      if (window.history.state?.[MARKER] !== true)
        window.history.pushState(
          { ...(window.history.state ?? {}), [MARKER]: true },
          '',
          window.location.href,
        );
      markerActive.current = true;
    };
    if (!model || !open) {
      if (markerActive.current && window.history.state?.[MARKER] === true) {
        markerActive.current = false;
        window.history.back();
      }
      return;
    }
    push();
    const back = () => {
      if (!markerActive.current) return;
      markerActive.current = false;
      model.back();
      if (model.snapshot().open) push();
    };
    window.addEventListener('popstate', back);
    return () => window.removeEventListener('popstate', back);
  }, [model, open]);
}
export function SupportModal() {
  const session = useSession();
  const model = session.model;
  const state = useSyncExternalStore(
    model?.subscribe ?? noSubscribe,
    model?.snapshot ?? noModel,
    noModel,
  );
  const title = useRef<HTMLInputElement>(null);
  const body = useRef<HTMLTextAreaElement>(null);
  const heading = useRef<HTMLHeadingElement>(null);
  useModalHistory(model, state?.open ?? false);
  useEffect(() => {
    if (state?.field === 'title') title.current?.focus();
    else if (state?.field === 'body') body.current?.focus();
  }, [state?.error, state?.field]);
  useEffect(() => {
    if (state?.view === 'receipt' || state?.confirm !== null) heading.current?.focus();
  }, [state?.confirm, state?.view]);
  if (!supportEntryEnabled) return null;
  if (session.preparationOpen)
    return (
      <ProductSheet
        blockBackground
        label="문의하기"
        onClose={session.closePreparation}
        tone="canvas"
      >
        <h2 className="text-xl font-bold">문의하기</h2>
        {session.preparing ? <p role="status">로그인 상태를 확인하고 있어요.</p> : null}
        {session.preparationError ? (
          <>
            <CommunicationError>
              로그인 상태를 확인하지 못했어요. 다시 시도해 주세요.
            </CommunicationError>
            <button className={communicationPrimary} onClick={session.open} type="button">
              다시 시도
            </button>
          </>
        ) : null}
        <button className={communicationSecondary} onClick={session.closePreparation} type="button">
          닫기
        </button>
      </ProductSheet>
    );
  if (!model || !state?.open || !model.owns()) return null;
  const locked = model.locked();
  const recoverOnly = locked && !state.expired;
  return (
    <ProductSheet
      blockBackground
      label={state.confirm ? '작성 내용 폐기 확인' : '문의하기'}
      onClose={() => model.back()}
      restoreFocusWhen={() => model.owns() && window.location.pathname === '/me'}
      tone="canvas"
    >
      {state.confirm ? (
        <>
          <h2 className="text-xl leading-8 font-bold" ref={heading} tabIndex={-1}>
            {state.confirm === 'close'
              ? '작성한 내용을 지울까요?'
              : '입력을 비우고 새로 작성할까요?'}
          </h2>
          <p className="text-sm leading-7 text-[#6a635a]">
            {state.expired
              ? '이전 문의가 이미 접수됐을 수 있어요. 내 문의를 먼저 확인해 주세요. 새로 보내면 중복 접수될 수 있어요.'
              : '아직 보내지 않은 내용이에요. 삭제한 입력은 되돌릴 수 없어요.'}
          </p>
          <button
            className={communicationPrimary}
            onClick={() => model.cancelConfirm()}
            type="button"
          >
            계속 작성하기
          </button>
          <button
            className={communicationSecondary}
            onClick={() => model.confirmDiscard()}
            type="button"
          >
            {state.confirm === 'close' ? '내용을 지우고 닫기' : '입력 비우기'}
          </button>
        </>
      ) : (
        <>
          <header className="flex items-center gap-2">
            {state.view === 'detail' ? (
              <button
                className={communicationButton}
                onClick={() => model.back()}
                type="button"
                aria-label="내 문의 목록으로"
              >
                ←
              </button>
            ) : null}
            <h2 className="min-w-0 flex-1 text-xl leading-8 font-bold" ref={heading} tabIndex={-1}>
              {state.view === 'receipt'
                ? '문의 접수 완료'
                : state.view === 'detail'
                  ? '문의 상세'
                  : '문의하기'}
            </h2>
            <button
              className={communicationButton}
              onClick={() => model.requestClose()}
              aria-label="문의 닫기"
              type="button"
            >
              ×
            </button>
          </header>
          {!recoverOnly && state.view !== 'receipt' ? (
            <nav className="grid grid-cols-2 gap-2" aria-label="문의 화면">
              <button
                aria-current={state.view === 'compose' ? 'page' : undefined}
                className={communicationSecondary}
                onClick={() => model.compose()}
                type="button"
              >
                문의 작성
              </button>
              <button
                aria-current={state.view === 'list' || state.view === 'detail' ? 'page' : undefined}
                className={communicationSecondary}
                onClick={() => model.list()}
                type="button"
              >
                내 문의
              </button>
            </nav>
          ) : null}
          {state.error ? <CommunicationError>{state.error}</CommunicationError> : null}
          {state.loading ? <p role="status">문의를 불러오는 중이에요.</p> : null}
          {state.view === 'compose' ? (
            <form
              className="grid gap-4"
              onSubmit={(event) => {
                event.preventDefault();
                void model.submit();
              }}
            >
              <label className="grid gap-2 text-sm font-semibold">
                문의 유형
                <select
                  className={communicationField}
                  disabled={locked}
                  value={state.draft.category}
                  onChange={(event) =>
                    model.edit({ category: event.target.value as typeof state.draft.category })
                  }
                >
                  {SUPPORT_CATEGORIES.map((category) => (
                    <option key={category} value={category}>
                      {supportCategoryLabel[category]}
                    </option>
                  ))}
                </select>
              </label>
              <label className="grid gap-2 text-sm font-semibold">
                제목
                <input
                  aria-invalid={state.field === 'title'}
                  className={communicationField}
                  disabled={locked}
                  ref={title}
                  value={state.draft.title}
                  onChange={(event) => model.edit({ title: event.target.value })}
                  placeholder="어떤 점이 불편하셨나요?"
                />
                <span className="text-right text-xs font-normal text-[#6a635a]">
                  {[...state.draft.title].length} / 80자
                </span>
              </label>
              <label className="grid gap-2 text-sm font-semibold">
                내용
                <textarea
                  aria-invalid={state.field === 'body'}
                  className={communicationField + ' min-h-36 resize-y'}
                  disabled={locked}
                  ref={body}
                  value={state.draft.body}
                  rows={5}
                  onChange={(event) => model.edit({ body: event.target.value })}
                  placeholder="재현 순서, 기대한 동작, 실제 동작을 자유롭게 알려주세요."
                />
                <span className="text-right text-xs font-normal text-[#6a635a]">
                  {[...state.draft.body].length.toLocaleString('ko-KR')} / 5,000자
                </span>
              </label>
              <label className="flex min-h-11 items-center gap-3 text-sm leading-6">
                <input
                  checked={state.draft.diagnostics}
                  disabled={locked}
                  type="checkbox"
                  onChange={(event) => model.edit({ diagnostics: event.target.checked })}
                />
                진단 정보 첨부 (선택)
              </label>
              {state.draft.diagnostics ? (
                <p className="rounded-xl bg-white p-3 text-xs leading-6">
                  첨부 항목: 플랫폼 WEB · 화면 MY_PAGE. 앱·빌드·OS 버전은 확인할 수 없어 비워서
                  보내요. URL·위치·기기 정보·로그는 수집하지 않아요.
                </p>
              ) : null}
              <SupportPrivacyNotice />
              <button
                className={communicationPrimary}
                disabled={state.busy || state.expired}
                type="submit"
              >
                {state.busy
                  ? '접수 확인 중…'
                  : recoverOnly
                    ? '같은 내용으로 접수 결과 확인'
                    : '문의 보내기'}
              </button>
              {state.expired ? (
                <>
                  <button
                    className={communicationSecondary}
                    onClick={() => model.list()}
                    type="button"
                  >
                    내 문의에서 접수 여부 확인
                  </button>
                  <button
                    className={communicationSecondary}
                    onClick={() => model.requestClear()}
                    type="button"
                  >
                    입력 비우고 새로 작성
                  </button>
                </>
              ) : null}
              <p className="text-xs leading-6 text-[#6a635a]">
                앱을 다시 시작하면 작성 내용과 접수 확인 키는 복구되지 않아요. 이미 보냈을 수 있다면
                내 문의를 먼저 확인해 주세요.
              </p>
            </form>
          ) : null}
          {state.view === 'receipt' && state.receipt ? (
            <>
              <div className="grid gap-3 rounded-2xl bg-white p-5" role="status" aria-live="polite">
                <p className="text-lg font-bold">소중한 의견이 도착했어요</p>
                <p className="font-semibold break-words">{state.receipt.ticketNumber}</p>
                <p className="text-sm leading-6">
                  접수 {communicationTime(state.receipt.receivedAt)}
                </p>
                <p className="text-sm leading-6">답변은 내 문의에서 확인해 주세요.</p>
              </div>
              <button className={communicationPrimary} onClick={() => model.list()} type="button">
                내 문의 확인
              </button>
              <button
                className={communicationSecondary}
                onClick={() => model.close()}
                type="button"
              >
                닫기
              </button>
            </>
          ) : null}
          {state.view === 'list' ? (
            <>
              <div className="flex flex-wrap items-center justify-between gap-2">
                <p className="text-sm leading-6 text-[#6a635a]">최근 접수 순 · 접수 후 90일 보관</p>
                <button
                  className={communicationSecondary}
                  onClick={() => {
                    void model.refresh();
                  }}
                  type="button"
                >
                  새로고침
                </button>
              </div>
              {!state.loading && state.items.length === 0 && !state.error ? (
                <CommunicationEmpty>아직 보낸 문의가 없어요.</CommunicationEmpty>
              ) : null}
              <ul className="grid gap-3">
                {state.items.map((ticket) => (
                  <li key={ticket.ticketId}>
                    <button
                      className="grid min-h-11 w-full gap-2 rounded-2xl bg-white p-4 text-left outline-offset-2 focus-visible:outline-2 focus-visible:outline-[var(--pp-color-focus-ring)]"
                      onClick={() => model.detail(ticket.ticketId)}
                      type="button"
                    >
                      <span className="text-xs font-semibold text-[#2c8a7b]">
                        {ticket.replyState === 'REPLIED' ? '답변 완료' : '답변 대기'}
                      </span>
                      <strong className="leading-7 break-words">{ticket.title}</strong>
                      <span className="text-xs leading-6 break-words text-[#6a635a]">
                        {ticket.ticketNumber} · {communicationTime(ticket.receivedAt)}
                      </span>
                    </button>
                  </li>
                ))}
              </ul>
              {state.cursor ? (
                <button
                  className={communicationSecondary}
                  disabled={state.loading}
                  onClick={() => model.next()}
                  type="button"
                >
                  문의 더 보기
                </button>
              ) : null}
              {state.error ? (
                <button
                  className={communicationSecondary}
                  onClick={() => {
                    void model.refresh();
                  }}
                  type="button"
                >
                  다시 불러오기
                </button>
              ) : null}
            </>
          ) : null}
          {state.view === 'detail' && state.detail ? (
            <>
              <article className="grid gap-3 rounded-2xl bg-white p-5">
                <p className="text-xs text-[#6a635a]">
                  {supportCategoryLabel[state.detail.category]} · {state.detail.ticketNumber}
                </p>
                <h3 className="text-lg leading-8 font-bold break-words">{state.detail.title}</h3>
                <p className="text-xs leading-6 text-[#6a635a]">
                  {communicationTime(state.detail.receivedAt)}
                </p>
                <p className="text-sm leading-7 break-words whitespace-pre-wrap">
                  {state.detail.body}
                </p>
              </article>
              <section className="grid gap-3 rounded-2xl bg-white p-5" aria-label="운영팀 답변">
                <h3 className="font-bold">
                  {state.detail.reply ? '운영팀 답변' : '답변을 기다리고 있어요'}
                </h3>
                {state.detail.reply ? (
                  <>
                    <p className="text-sm leading-7 break-words whitespace-pre-wrap">
                      {state.detail.reply.body}
                    </p>
                    <p className="text-xs leading-6 text-[#6a635a]">
                      {communicationTime(state.detail.reply.publishedAt)} · 운영팀
                    </p>
                  </>
                ) : (
                  <p className="text-sm leading-7 text-[#6a635a]">
                    운영팀이 내용을 확인하고 있어요. 답변은 이곳에서 확인해 주세요.
                  </p>
                )}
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
          ) : null}
          {state.view === 'detail' && state.error ? (
            <button
              className={communicationSecondary}
              onClick={() => {
                void model.refresh();
              }}
              type="button"
            >
              다시 불러오기
            </button>
          ) : null}
        </>
      )}
    </ProductSheet>
  );
}
