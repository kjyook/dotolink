'use client';

/* eslint-disable @next/next/no-img-element -- Figma exports stay on the static product asset boundary. */

import { useEffect, useState, type RefObject } from 'react';
import { DotoLinkLogo, FeatureHeader } from '../../components/layout/feature-header';

const FOCUS_CLASS =
  'focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--pp-color-focus-ring)]';

export function MyInfoReadyContent({
  onOpenTutorial,
  onOpenLogout,
  onOpenAccount,
  onOpenAnnouncements,
  onOpenSupport,
}: {
  readonly onOpenTutorial?: () => void;
  readonly onOpenLogout?: () => void;
  readonly onOpenAccount?: () => void;
  readonly onOpenAnnouncements?: () => void;
  readonly onOpenSupport?: () => void;
}) {
  const interactive =
    onOpenTutorial !== undefined || onOpenLogout !== undefined || onOpenAccount !== undefined;
  return (
    <div className="flex min-h-full flex-1 flex-col tracking-[-.25px] text-[#1e1b18]">
      <FeatureHeader leading={<DotoLinkLogo />} title="내 정보" />
      <section className="grid gap-8 px-5 pt-3">
        <button
          className={`flex w-full flex-col gap-5 rounded-3xl bg-white p-6 text-left ${FOCUS_CLASS}`}
          data-share-tutorial-entry="MANUAL_MY_PAGE"
          disabled={onOpenTutorial === undefined}
          onClick={onOpenTutorial}
          tabIndex={interactive ? undefined : -1}
          type="button"
        >
          <span className="flex w-full items-center justify-between">
            <span className="grid size-11 place-items-center rounded-2xl bg-[#effaf7]">
              <img alt="" className="size-[22px]" src="/product-experience/my-page/play.svg" />
            </span>
            <img alt="" className="size-5" src="/product-experience/my-page/chevron.svg" />
          </span>
          <span className="grid gap-2">
            <strong className="text-[17px] leading-[25px]">튜토리얼 다시 보기</strong>
            <span className="text-sm leading-[23px] text-[#6a635a]">
              공유 버튼부터 장소 저장까지,
              <br />한 번 더 따라 해보세요.
            </span>
          </span>
        </button>
        {onOpenAnnouncements || onOpenSupport ? (
          <div className="grid gap-3">
            <p className="text-xs leading-[19px] text-[#6a635a]">도움과 소식</p>
            {(
              [
                ['공지사항', onOpenAnnouncements],
                ['문의하기', onOpenSupport],
              ] as const
            ).map(([label, action]) =>
              action ? (
                <button
                  className={`flex min-h-[68px] w-full items-center gap-3 rounded-[20px] bg-white px-5 py-3 text-left ${FOCUS_CLASS}`}
                  key={label}
                  onClick={action}
                  type="button"
                >
                  <strong className="min-w-0 flex-1 text-[15px] leading-[23px]">{label}</strong>
                  <img
                    alt=""
                    className="size-[18px]"
                    src="/product-experience/my-page/row-chevron.svg"
                  />
                </button>
              ) : null,
            )}
          </div>
        ) : null}
        <div className="grid gap-3">
          <p className="text-xs leading-[19px] text-[#6a635a]">계정</p>
          <button
            className={`flex min-h-[68px] w-full items-center gap-3 rounded-[20px] bg-white px-5 text-left ${FOCUS_CLASS}`}
            disabled={onOpenLogout === undefined}
            onClick={onOpenLogout}
            tabIndex={interactive ? undefined : -1}
            type="button"
          >
            <img alt="" className="size-[22px]" src="/product-experience/my-page/logout.svg" />
            <strong className="flex-1 text-[15px] leading-[23px]">로그아웃</strong>
            <img alt="" className="size-[18px]" src="/product-experience/my-page/row-chevron.svg" />
          </button>
          <button
            className={`flex min-h-11 items-center justify-between px-5 text-sm text-[#6a635a] ${FOCUS_CLASS}`}
            disabled={onOpenAccount === undefined}
            onClick={onOpenAccount}
            tabIndex={interactive ? undefined : -1}
            type="button"
          >
            계정 관리
            <img alt="" className="size-[18px]" src="/product-experience/my-page/row-chevron.svg" />
          </button>
        </div>
      </section>
      <div className="mt-auto flex items-center justify-center gap-2 px-6 pt-16 pb-12 opacity-40">
        <img alt="" className="size-[35px]" src="/product-experience/my-page/dotolink-acorn.png" />
        <b className="text-[17px] leading-[25px]">DotoLink</b>
      </div>
    </div>
  );
}

export type LogoutSheetPhase = 'confirm' | 'request' | 'error' | 'checking';

export function MyInfoLogoutSheet({
  phase,
  retryAt = null,
  cancelRef,
  confirmRef,
  headingRef,
  onCancel,
  onConfirm,
  onRetry,
}: {
  readonly phase: LogoutSheetPhase;
  readonly retryAt?: number | null;
  readonly cancelRef?: RefObject<HTMLButtonElement | null>;
  readonly confirmRef?: RefObject<HTMLButtonElement | null>;
  readonly headingRef?: RefObject<HTMLHeadingElement | null>;
  readonly onCancel?: () => void;
  readonly onConfirm?: () => void;
  readonly onRetry?: () => void;
}) {
  const [retryBlocked, setRetryBlocked] = useState(() => retryAt !== null && retryAt > Date.now());
  useEffect(() => {
    let timeout: number | null = null;
    const synchronize = () => {
      if (timeout !== null) window.clearTimeout(timeout);
      const remaining = retryAt === null ? 0 : retryAt - Date.now();
      setRetryBlocked(remaining > 0);
      if (remaining > 0) timeout = window.setTimeout(synchronize, remaining);
    };
    synchronize();
    window.addEventListener('focus', synchronize);
    document.addEventListener('visibilitychange', synchronize);
    return () => {
      if (timeout !== null) window.clearTimeout(timeout);
      window.removeEventListener('focus', synchronize);
      document.removeEventListener('visibilitychange', synchronize);
    };
  }, [retryAt]);
  const copy =
    phase === 'confirm'
      ? {
          heading: '로그아웃할까요?',
          description: (
            <>
              이 기기에서 로그아웃돼요.
              <br />
              저장한 장소는 그대로 보관됩니다.
            </>
          ),
        }
      : phase === 'request'
        ? { heading: '로그아웃하고 있어요', description: '잠시만 기다려 주세요.' }
        : phase === 'checking'
          ? { heading: '계정 상태를 확인하고 있어요', description: '잠시만 기다려 주세요.' }
          : {
              heading: '연결을 확인해 주세요',
              description: (
                <>
                  로그아웃 상태를 확인하지 못했어요.
                  <br />
                  연결 후 다시 시도해 주세요.
                </>
              ),
            };
  const pending = phase === 'request' || phase === 'checking';

  return (
    <div
      aria-labelledby="logout-sheet-heading"
      aria-modal="true"
      className="fixed inset-0 z-[90] flex items-end justify-center bg-[rgba(23,23,25,.32)]"
      role="dialog"
    >
      <div className="w-full max-w-[480px] rounded-t-[24px] bg-[#f7f3ec] px-6 pt-6 pb-[max(30px,env(safe-area-inset-bottom))] shadow-[0_-12px_36px_rgba(23,23,25,.08)]">
        <h2
          className="text-[20px] leading-7 font-bold tracking-[-.3px] focus:outline-none"
          id="logout-sheet-heading"
          ref={headingRef}
          tabIndex={-1}
        >
          {copy.heading}
        </h2>
        <p className="mt-3 text-sm leading-6 text-[#76777c]">{copy.description}</p>
        <div className="mt-6 grid gap-3">
          {phase === 'confirm' ? (
            <>
              <button
                className={`min-h-[52px] rounded-[14px] bg-[#38a897] text-[15px] font-bold text-white ${FOCUS_CLASS}`}
                onClick={onConfirm}
                ref={confirmRef}
                type="button"
              >
                로그아웃
              </button>
              <button
                className={`min-h-11 rounded-[14px] text-[15px] font-bold text-[#626368] ${FOCUS_CLASS}`}
                onClick={onCancel}
                ref={cancelRef}
                type="button"
              >
                취소
              </button>
            </>
          ) : phase === 'error' ? (
            <button
              className={`min-h-[52px] rounded-[14px] bg-[#38a897] text-[15px] font-bold text-white disabled:cursor-not-allowed disabled:bg-[#90cec4] ${FOCUS_CLASS}`}
              disabled={retryBlocked}
              onClick={onRetry}
              type="button"
            >
              {retryBlocked ? '잠시 후 다시 시도' : '다시 시도'}
            </button>
          ) : (
            <>
              <button
                className="flex min-h-[52px] items-center justify-center gap-3 rounded-[14px] bg-[#8bcbbf] text-[15px] font-bold text-white"
                disabled
                type="button"
              >
                <span aria-live="polite" className="flex items-center gap-3" role="status">
                  <span className="size-[18px] animate-spin rounded-full border-2 border-white/45 border-t-white motion-reduce:animate-none" />
                  {phase === 'checking' ? '확인 중…' : '로그아웃 중…'}
                </span>
              </button>
              <button
                className="min-h-11 rounded-[14px] text-[15px] font-bold text-[#9ccfc7]"
                disabled={pending}
                type="button"
              >
                취소
              </button>
            </>
          )}
        </div>
      </div>
    </div>
  );
}
