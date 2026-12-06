'use client';

/* eslint-disable @next/next/no-img-element -- Figma exports stay on the static product asset boundary. */

import { useCallback, useEffect, useRef, useState, type RefObject } from 'react';
import type { AuthPolicyMetadata } from '@pinpop/shared';

import { LoadingSpinner } from '../../components/layout/loading-spinner';
import { Button, Surface, Text } from '../../components/ui';

import { useAuth } from './auth-provider';
import type { AuthState } from './auth-state';
import { policyLinks, type AuthPolicyLinks } from './auth-url';
import { MyInfoLogoutSheet, MyInfoReadyContent } from './my-info-logout-view';

const ACTION_CLASS =
  'min-h-11 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--pp-color-focus-ring)]';

type AnonymousReason = Extract<AuthState, { readonly kind: 'anonymous' }>['reason'];

interface WithdrawalPreparation {
  readonly authenticatedState: object | null;
  readonly ownershipEpoch: number;
}

interface WithdrawalConfirmation extends WithdrawalPreparation {
  readonly confirmed: boolean;
}

function anonymousNotice(reason: AnonymousReason): string {
  switch (reason) {
    case 'cancelled':
      return '카카오 로그인을 취소했습니다.';
    case 'signup-expired':
      return '가입 확인 시간이 만료되었습니다. 카카오 로그인부터 다시 시작해 주세요.';
    case 'signup-closed':
      return '이전 가입 확인은 더 이상 사용할 수 없습니다. 카카오 로그인부터 다시 시작해 주세요.';
    case 'signed-out':
      return '로그아웃했습니다.';
    case 'session-ended':
      return '로그인 세션이 종료되었습니다. 다시 로그인해 주세요.';
    case 'account-deleted':
      return '계정과 로그인 세션을 삭제했습니다.';
    case 'ready':
      return '로그인하면 저장한 장소와 계정 설정을 이어서 사용할 수 있습니다.';
  }
}

function DotoLinkBrand() {
  return (
    <div className="flex items-center gap-2" aria-label="DotoLink">
      <img
        alt=""
        className="size-[35px] object-contain"
        src="/product-experience/login/dotolink-acorn.png"
      />
      <span className="text-[17px] leading-[25px] font-bold">DotoLink</span>
    </div>
  );
}

function LoginHero({ headingRef }: { readonly headingRef: RefObject<HTMLHeadingElement | null> }) {
  return (
    <>
      <header className="px-6 py-4">
        <DotoLinkBrand />
      </header>
      <div className="flex flex-col gap-3 px-6 pt-4 pb-6">
        <h1
          id="auth-heading"
          ref={headingRef}
          tabIndex={-1}
          className="text-[32px] leading-[41px] font-bold tracking-[-.64px] text-[#303030] focus:outline-none"
        >
          저장해 둔 그곳,
          <br />
          이제 가볼까요?
        </h1>
        <p className="text-sm leading-[23px] text-[#5a5a5a]">
          SNS에서 발견한 맛집부터 작은 카페까지.
          <br />
          흩어진 장소를 모아, 나만의 지도로.
        </p>
      </div>
      <div aria-hidden className="relative h-[286px] shrink-0 overflow-hidden">
        <img
          alt=""
          className="absolute top-6 left-[6.1538%] h-[226px] w-[87.1795%]"
          src="/product-experience/login/collage-background.svg"
        />
        <div className="absolute top-[46px] right-[4.6%] w-[41.077%] rotate-3 rounded-[18px] bg-white p-[10.8px]">
          <img
            alt=""
            className="aspect-square w-full rounded-[10.8px] object-cover"
            src="/product-experience/login/cafe.png"
          />
          <div className="mt-[7.2px] grid gap-[1.8px]">
            <b className="text-[12.6px] leading-[18.9px] text-[#303030]">우드앤테이블</b>
            <span className="text-[10.8px] leading-[17.1px] text-[#5a5a5a]">이탈리안 · 성수동</span>
          </div>
        </div>
        <div className="absolute top-[13.62px] left-[4.6154%] w-[41.077%] -rotate-3 rounded-[18px] bg-white p-[10.8px]">
          <img
            alt=""
            className="aspect-square w-full rounded-[10.8px] object-cover"
            src="/product-experience/login/restaurant.png"
          />
          <div className="mt-[7.2px] grid gap-[1.8px]">
            <b className="text-[12.6px] leading-[18.9px] text-[#303030]">느린오후</b>
            <span className="text-[10.8px] leading-[17.1px] text-[#5a5a5a]">양식 · 연남동</span>
          </div>
        </div>
      </div>
    </>
  );
}

function KakaoMark() {
  return <img alt="" className="size-5" src="/product-experience/login/kakao.svg" />;
}

function StatusState({
  heading,
  description,
}: {
  readonly heading: string;
  readonly description: string;
}) {
  return (
    <div
      role="status"
      aria-live="polite"
      className="mx-auto flex min-h-[100dvh] w-full max-w-[390px] flex-col items-center justify-center gap-3 px-6 text-center"
    >
      <h1 className="text-xl font-bold">{heading}</h1>
      <Text className="text-[var(--pp-color-content-secondary)]">{description}</Text>
    </div>
  );
}

function PolicyConsentPanel({
  links,
  signup,
  onSubmit,
  onCancel,
}: {
  readonly links: AuthPolicyLinks;
  readonly signup: boolean;
  readonly onSubmit: () => void;
  readonly onCancel?: () => void;
}) {
  const [accepted, setAccepted] = useState(false);
  return (
    <div className="flex flex-1 flex-col gap-6">
      <div className="flex flex-col gap-3 rounded-[20px] bg-white p-5">
        <label className="flex min-h-11 cursor-pointer items-center gap-3">
          <input
            checked={accepted}
            type="checkbox"
            className="size-[22px] shrink-0 accent-[#38a897]"
            onChange={(event) => setAccepted(event.currentTarget.checked)}
          />
          <span className="text-sm leading-[23px] text-[#303030]">
            이용약관 및 개인정보 처리방침 동의 <span className="text-[#2c8a7b]">(필수)</span>
          </span>
        </label>
        <a
          href={links.terms}
          className={`flex min-h-11 items-center justify-between text-sm leading-[23px] text-[#5a5a5a] ${ACTION_CLASS}`}
        >
          이용약관 보기
          <img alt="" className="size-5" src="/product-experience/my-page/row-chevron.svg" />
        </a>
        <a
          href={links.privacy}
          className={`flex min-h-11 items-center justify-between text-sm leading-[23px] text-[#5a5a5a] ${ACTION_CLASS}`}
        >
          개인정보 처리방침 보기
          <img alt="" className="size-5" src="/product-experience/my-page/row-chevron.svg" />
        </a>
      </div>
      <div className="mt-auto grid gap-2 pt-6 pb-[max(24px,env(safe-area-inset-bottom))]">
        <button
          type="button"
          className={`min-h-14 rounded-2xl bg-[#38a897] text-[15px] leading-[25px] font-bold text-white disabled:bg-[#dcd8d1] disabled:text-[#948f87] ${ACTION_CLASS}`}
          disabled={!accepted}
          onClick={onSubmit}
        >
          동의하고 계속
        </button>
        {signup && onCancel !== undefined ? (
          <button
            type="button"
            className={`min-h-11 text-sm leading-[23px] text-[#5a5a5a] ${ACTION_CLASS}`}
            onClick={onCancel}
          >
            가입 취소
          </button>
        ) : null}
      </div>
    </div>
  );
}

function AccountControls({
  withdrawalConfirmed,
  withdrawalReconfirmationRequired,
  onWithdrawalConfirmed,
  onLogout,
  onWithdraw,
}: {
  readonly withdrawalConfirmed: boolean;
  readonly withdrawalReconfirmationRequired: boolean;
  readonly onWithdrawalConfirmed: (confirmed: boolean) => void;
  readonly onLogout: (scope: 'current' | 'all') => void;
  readonly onWithdraw: () => void;
}) {
  return (
    <>
      <Surface
        as="section"
        aria-label="세션 관리"
        className="grid gap-3 rounded-[var(--pp-radius-lg)] border border-[var(--pp-color-border-subtle)] p-4"
      >
        <Text as="h2" textRole="title">
          세션 관리
        </Text>
        <Button className={ACTION_CLASS} variant="secondary" onClick={() => onLogout('current')}>
          이 기기에서 로그아웃
        </Button>
        <Button className={ACTION_CLASS} variant="secondary" onClick={() => onLogout('all')}>
          모든 기기에서 로그아웃
        </Button>
      </Surface>
      <Surface
        as="section"
        aria-label="계정 탈퇴"
        className="grid gap-3 rounded-[var(--pp-radius-lg)] border border-[var(--pp-color-border-subtle)] p-4"
      >
        <Text as="h2" textRole="title">
          계정 탈퇴
        </Text>
        <Text className="text-[var(--pp-color-content-secondary)]">
          탈퇴하면 로컬 계정과 모든 로그인 세션이 즉시 삭제됩니다.
        </Text>
        {withdrawalReconfirmationRequired ? (
          <Text role="status" aria-live="polite">
            현재 로그인 상태를 다시 확인했습니다. 계정 탈퇴 확인을 다시 선택해 주세요.
          </Text>
        ) : null}
        <label className="flex min-h-11 cursor-pointer items-center gap-3">
          <input
            checked={withdrawalConfirmed}
            type="checkbox"
            className="h-5 w-5"
            onChange={(event) => onWithdrawalConfirmed(event.currentTarget.checked)}
          />
          <span>계정 삭제 결과를 확인했습니다.</span>
        </label>
        <Button
          className={ACTION_CLASS}
          disabled={!withdrawalConfirmed}
          variant="secondary"
          onClick={onWithdraw}
        >
          계정 탈퇴
        </Button>
      </Surface>
    </>
  );
}

function InvalidPolicyOrigin({
  headingRef,
}: {
  readonly headingRef: RefObject<HTMLHeadingElement | null>;
}) {
  return (
    <div role="alert" className="grid gap-4">
      <h1 ref={headingRef} tabIndex={-1} className="text-xl font-bold focus:outline-none">
        약관 링크를 확인할 수 없습니다
      </h1>
      <Text>신뢰할 수 있는 DotoLink 주소를 확인하지 못해 약관 동의를 중단했습니다.</Text>
    </div>
  );
}

function RetryAction({
  retryAt,
  onRetry,
}: {
  readonly retryAt: number | null;
  readonly onRetry: () => void;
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

  return (
    <>
      {retryAt !== null ? (
        <Text role="status" aria-live="polite">
          {retryBlocked
            ? '서버가 요청한 대기 시간을 지키고 있습니다. 잠시 후 다시 시도해 주세요.'
            : '이제 다시 시도할 수 있습니다.'}
        </Text>
      ) : null}
      <button
        type="button"
        className={`min-h-14 w-full rounded-2xl bg-white text-[15px] leading-[25px] font-bold text-[#303030] disabled:opacity-50 ${ACTION_CLASS}`}
        disabled={retryBlocked}
        onClick={onRetry}
      >
        {retryBlocked ? '잠시 후 다시 시도' : '다시 시도'}
      </button>
    </>
  );
}

export function AuthSurface({ ownsActivation = true }: { readonly ownsActivation?: boolean }) {
  const auth = useAuth();
  const activate = auth.activate;
  const [activationSurface] = useState<object>(() => ({}));
  const headingRef = useRef<HTMLHeadingElement>(null);
  const withdrawalOwnershipEpochRef = useRef(0);
  const [withdrawalOwnershipEpoch, setWithdrawalOwnershipEpoch] = useState(0);
  const lastAuthenticatedStateRef = useRef<object | null>(null);
  const withdrawalRevalidationPendingRef = useRef(false);
  const withdrawalPreparationRef = useRef<WithdrawalPreparation>({
    authenticatedState: null,
    ownershipEpoch: 0,
  });
  const [withdrawalPreparation, setWithdrawalPreparation] = useState<WithdrawalPreparation>({
    authenticatedState: null,
    ownershipEpoch: 0,
  });
  const withdrawalConfirmationRef = useRef<WithdrawalConfirmation>({
    authenticatedState: null,
    ownershipEpoch: 0,
    confirmed: false,
  });
  const [withdrawalConfirmation, setWithdrawalConfirmation] = useState<WithdrawalConfirmation>({
    authenticatedState: null,
    ownershipEpoch: 0,
    confirmed: false,
  });
  const commitWithdrawalPreparation = useCallback((next: WithdrawalPreparation) => {
    withdrawalPreparationRef.current = next;
    setWithdrawalPreparation(next);
  }, []);
  const commitWithdrawalConfirmation = useCallback((next: WithdrawalConfirmation) => {
    withdrawalConfirmationRef.current = next;
    setWithdrawalConfirmation(next);
  }, []);
  const [withdrawalReconfirmationRequired, setWithdrawalReconfirmationRequired] = useState(false);
  const [currentOrigin] = useState<string | null>(() =>
    typeof window === 'undefined' ? null : window.location.origin,
  );

  useEffect(() => {
    if (!ownsActivation) return;
    return activate(activationSurface);
  }, [activate, activationSurface, ownsActivation]);

  const focusKey = `${auth.state.kind}:${
    auth.state.kind === 'policy-required'
      ? `${auth.state.presentation}:${auth.state.policy.termsVersion}:${auth.state.policy.privacyVersion}`
      : auth.state.kind === 'authenticated' && auth.state.account.policyAcceptanceRequired
        ? `${auth.state.policyPresentation}:${auth.state.policy?.termsVersion}:${auth.state.policy?.privacyVersion}`
        : auth.state.kind === 'logging-out'
          ? `${auth.state.scope}:${auth.state.phase}`
          : ''
  }`;
  useEffect(() => {
    if (auth.state.kind !== 'bootstrapping') headingRef.current?.focus();
  }, [auth.state.kind, focusKey]);

  useEffect(() => {
    const invalidateWithdrawal = () => {
      const nextEpoch = withdrawalOwnershipEpochRef.current + 1;
      withdrawalOwnershipEpochRef.current = nextEpoch;
      setWithdrawalOwnershipEpoch(nextEpoch);
      withdrawalRevalidationPendingRef.current = false;
      commitWithdrawalPreparation({ authenticatedState: null, ownershipEpoch: nextEpoch });
      commitWithdrawalConfirmation({
        authenticatedState: null,
        ownershipEpoch: nextEpoch,
        confirmed: false,
      });
      setWithdrawalReconfirmationRequired(false);
    };
    const invalidateWhenHidden = () => {
      if (document.visibilityState !== 'visible') invalidateWithdrawal();
    };
    window.addEventListener('blur', invalidateWithdrawal);
    window.addEventListener('pagehide', invalidateWithdrawal);
    document.addEventListener('visibilitychange', invalidateWhenHidden);
    return () => {
      window.removeEventListener('blur', invalidateWithdrawal);
      window.removeEventListener('pagehide', invalidateWithdrawal);
      document.removeEventListener('visibilitychange', invalidateWhenHidden);
    };
  }, [commitWithdrawalConfirmation, commitWithdrawalPreparation]);

  useEffect(() => {
    const authenticatedState = auth.state.kind === 'authenticated' ? auth.state : null;
    if (lastAuthenticatedStateRef.current === authenticatedState) return;
    lastAuthenticatedStateRef.current = authenticatedState;
    const ownershipEpoch = withdrawalOwnershipEpochRef.current;
    commitWithdrawalConfirmation({
      authenticatedState: null,
      ownershipEpoch,
      confirmed: false,
    });
    if (
      authenticatedState !== null &&
      withdrawalRevalidationPendingRef.current &&
      document.visibilityState === 'visible' &&
      document.hasFocus()
    ) {
      commitWithdrawalPreparation({ authenticatedState, ownershipEpoch });
      setWithdrawalReconfirmationRequired(withdrawalRevalidationPendingRef.current);
    } else {
      commitWithdrawalPreparation({ authenticatedState: null, ownershipEpoch });
      setWithdrawalReconfirmationRequired(false);
    }
    if (authenticatedState !== null) withdrawalRevalidationPendingRef.current = false;
  }, [auth.state, commitWithdrawalConfirmation, commitWithdrawalPreparation]);

  const resolvedPolicyLinks = (policy: AuthPolicyMetadata): AuthPolicyLinks | null => {
    if (currentOrigin === null) return null;
    try {
      return policyLinks(policy, currentOrigin);
    } catch {
      return null;
    }
  };

  const withdrawalPrepared =
    auth.state.kind === 'authenticated' &&
    withdrawalPreparation.authenticatedState === auth.state &&
    withdrawalPreparation.ownershipEpoch === withdrawalOwnershipEpoch;
  const withdrawalConfirmed =
    withdrawalPrepared &&
    withdrawalConfirmation.authenticatedState === auth.state &&
    withdrawalConfirmation.ownershipEpoch === withdrawalOwnershipEpoch &&
    withdrawalConfirmation.confirmed;
  const updateWithdrawalConfirmation = (confirmed: boolean) => {
    const ownershipEpoch = withdrawalOwnershipEpochRef.current;
    if (!confirmed) {
      commitWithdrawalConfirmation({
        authenticatedState: null,
        ownershipEpoch,
        confirmed: false,
      });
      setWithdrawalReconfirmationRequired(false);
      return;
    }
    if (
      auth.state.kind !== 'authenticated' ||
      document.visibilityState !== 'visible' ||
      !document.hasFocus()
    ) {
      commitWithdrawalConfirmation({
        authenticatedState: null,
        ownershipEpoch,
        confirmed: false,
      });
      return;
    }
    const livePreparation = withdrawalPreparationRef.current;
    if (
      livePreparation.authenticatedState !== auth.state ||
      livePreparation.ownershipEpoch !== ownershipEpoch
    ) {
      withdrawalRevalidationPendingRef.current = true;
      commitWithdrawalConfirmation({
        authenticatedState: null,
        ownershipEpoch,
        confirmed: false,
      });
      setWithdrawalReconfirmationRequired(false);
      void auth.prepareWithdrawalConfirmation().then((prepared) => {
        if (prepared === null) withdrawalRevalidationPendingRef.current = false;
      });
      return;
    }
    commitWithdrawalConfirmation({
      authenticatedState: auth.state,
      ownershipEpoch,
      confirmed: true,
    });
    setWithdrawalReconfirmationRequired(false);
  };
  const withdrawConfirmedAccount = () => {
    const ownershipEpoch = withdrawalOwnershipEpochRef.current;
    const livePreparation = withdrawalPreparationRef.current;
    const liveConfirmation = withdrawalConfirmationRef.current;
    if (
      auth.state.kind !== 'authenticated' ||
      livePreparation.authenticatedState !== auth.state ||
      livePreparation.ownershipEpoch !== ownershipEpoch ||
      liveConfirmation.authenticatedState !== auth.state ||
      liveConfirmation.ownershipEpoch !== ownershipEpoch ||
      !liveConfirmation.confirmed ||
      document.visibilityState !== 'visible' ||
      !document.hasFocus()
    ) {
      return;
    }
    withdrawalRevalidationPendingRef.current = false;
    commitWithdrawalPreparation({ authenticatedState: null, ownershipEpoch });
    commitWithdrawalConfirmation({
      authenticatedState: null,
      ownershipEpoch,
      confirmed: false,
    });
    setWithdrawalReconfirmationRequired(false);
    void auth.withdraw();
  };

  if (auth.state.kind === 'bootstrapping') {
    return (
      <div
        aria-live="polite"
        className="mx-auto flex min-h-[100dvh] w-full max-w-[390px] items-center justify-center"
        role="status"
      >
        <LoadingSpinner />
        <span className="sr-only">불러오는 중</span>
      </div>
    );
  }
  if (auth.state.kind === 'redirecting') {
    return (
      <StatusState heading="카카오로 이동 중" description="카카오 로그인 화면을 여는 중입니다." />
    );
  }
  if (auth.state.kind === 'refreshing') {
    return (
      <StatusState
        heading="세션 갱신 중"
        description="이 탭의 로그인 상태를 안전하게 갱신하고 있습니다."
      />
    );
  }
  if (auth.state.kind === 'logging-out') {
    if (auth.state.scope === 'current') {
      const phase =
        auth.state.phase === 'request'
          ? 'request'
          : auth.state.phase === 'checking'
            ? 'checking'
            : 'error';
      return (
        <section className="relative flex min-h-[100dvh] flex-1 flex-col bg-[#f7f3ec] text-[#1e1b18]">
          <div aria-hidden className="flex min-h-full flex-1 flex-col" inert>
            <MyInfoReadyContent />
          </div>
          <MyInfoLogoutSheet
            headingRef={headingRef}
            key={`${phase}:${auth.state.retryAt ?? 'unbounded'}`}
            onRetry={() => void auth.retryLogout()}
            phase={phase}
            retryAt={auth.state.retryAt}
          />
        </section>
      );
    }
    if (auth.state.phase === 'error') {
      return (
        <div role="alert" className="grid gap-4">
          <h1 ref={headingRef} tabIndex={-1} className="text-xl font-bold focus:outline-none">
            로그아웃 상태를 확인하지 못했습니다
          </h1>
          <Text>계정 상태를 다시 확인한 뒤 모든 기기 로그아웃을 재시도합니다.</Text>
          <RetryAction
            key={`${auth.state.scope}:${auth.state.retryAt ?? 'unbounded'}`}
            retryAt={auth.state.retryAt}
            onRetry={() => void auth.retryLogout()}
          />
        </div>
      );
    }
    return (
      <StatusState
        heading={auth.state.phase === 'checking' ? '계정 상태 확인 중' : '로그아웃 중'}
        description={
          auth.state.phase === 'checking'
            ? '현재 세션 상태를 안전하게 확인하고 있습니다.'
            : '선택한 세션을 안전하게 종료하고 있습니다.'
        }
      />
    );
  }
  if (auth.state.kind === 'withdrawing') {
    return (
      <StatusState
        heading="탈퇴 처리 중"
        description="로컬 계정과 로그인 세션을 삭제하고 있습니다."
      />
    );
  }

  if (auth.state.kind === 'anonymous') {
    const notice = anonymousNotice(auth.state.reason);
    return (
      <section
        className="relative mx-auto flex min-h-[100dvh] w-full max-w-[390px] flex-1 flex-col overflow-x-hidden overflow-y-auto bg-[#f7f3ec] tracking-[-.25px] text-[#1e1b18]"
        aria-labelledby="auth-heading"
      >
        <LoginHero headingRef={headingRef} />
        <div className="mt-auto grid gap-3 px-6 pt-6 pb-[max(24px,env(safe-area-inset-bottom))]">
          {auth.state.reason === 'ready' ? null : (
            <p role="status" className="text-sm leading-[23px] text-[#5a5a5a]">
              {notice}
            </p>
          )}
          <button
            type="button"
            className={`flex min-h-14 w-full items-center justify-center gap-2 rounded-2xl bg-[#fee500] px-6 text-[15px] leading-[25px] font-bold text-[#191919] active:bg-[#f5dc00] ${ACTION_CLASS}`}
            onClick={() => void auth.login()}
          >
            <KakaoMark />
            <span>카카오로 시작하기</span>
          </button>
          <p className="text-center text-xs leading-[19px] text-[#5a5a5a]">
            처음이라면 로그인 후 가입을 이어서 진행해요.
          </p>
        </div>
      </section>
    );
  }

  if (auth.state.kind === 'policy-required') {
    const links = resolvedPolicyLinks(auth.state.policy);
    if (links === null) {
      return (
        <section className="grid gap-5" aria-label="가입 약관 복구">
          <InvalidPolicyOrigin headingRef={headingRef} />
          <Button
            className={ACTION_CLASS}
            variant="secondary"
            onClick={() => void auth.cancelSignup()}
          >
            가입 취소
          </Button>
        </section>
      );
    }
    return (
      <section
        className="mx-auto flex min-h-[100dvh] w-full max-w-[390px] flex-1 flex-col bg-[#f7f3ec] tracking-[-.25px]"
        aria-labelledby="auth-heading"
      >
        <header className="px-6 py-4">
          <DotoLinkBrand />
        </header>
        <div className="grid gap-3 px-6 pt-4 pb-6" role="status" aria-live="polite">
          <h1
            id="auth-heading"
            ref={headingRef}
            tabIndex={-1}
            className="text-[29px] leading-[37px] font-bold text-[#303030] focus:outline-none"
          >
            시작하기 전에
            <br />
            약관을 확인해 주세요
          </h1>
          <p className="text-sm leading-[23px] text-[#5a5a5a]">
            {auth.state.presentation === 'stale' ? (
              '약관이 변경되었습니다. 가입 확인 시간 안에 새 약관을 다시 확인해 주세요.'
            ) : (
              <>
                카카오 인증이 완료됐어요.
                <br />
                서비스 이용을 위한 약관을 확인해 주세요.
              </>
            )}
          </p>
        </div>
        <div className="flex flex-1 flex-col px-6">
          <PolicyConsentPanel
            key={`${auth.state.presentation}:${auth.state.policy.termsVersion}:${auth.state.policy.privacyVersion}`}
            links={links}
            signup
            onSubmit={() => void auth.submitPolicy()}
            onCancel={() => void auth.cancelSignup()}
          />
        </div>
      </section>
    );
  }

  if (auth.state.kind === 'authenticated') {
    if (auth.state.account.policyAcceptanceRequired) {
      if (auth.state.policy === null) {
        return (
          <div role="alert" className="grid gap-4">
            <h1 ref={headingRef} tabIndex={-1} className="text-xl font-bold focus:outline-none">
              로그인 상태를 확인할 수 없습니다
            </h1>
            <Text>약관 정보를 안전하게 확인하지 못했습니다. 다시 시도해 주세요.</Text>
            <Button className={ACTION_CLASS} onClick={() => void auth.retry()}>
              다시 시도
            </Button>
          </div>
        );
      }
      const links = resolvedPolicyLinks(auth.state.policy);
      if (links === null) {
        return (
          <section className="grid gap-5" aria-label="약관 링크 복구">
            <InvalidPolicyOrigin headingRef={headingRef} />
            <AccountControls
              withdrawalConfirmed={withdrawalConfirmed}
              withdrawalReconfirmationRequired={
                withdrawalPrepared && withdrawalReconfirmationRequired
              }
              onWithdrawalConfirmed={updateWithdrawalConfirmation}
              onLogout={(scope) => void auth.logout(scope)}
              onWithdraw={withdrawConfirmedAccount}
            />
          </section>
        );
      }
      return (
        <section className="grid gap-5" aria-labelledby="auth-heading">
          <div className="grid gap-2" role="status" aria-live="polite">
            <h1
              id="auth-heading"
              ref={headingRef}
              tabIndex={-1}
              className="text-xl font-bold focus:outline-none"
            >
              변경된 약관 동의
            </h1>
            <Text className="text-[var(--pp-color-content-secondary)]">
              {auth.state.policyPresentation === 'stale'
                ? '약관이 다시 변경되었습니다. 로그인 상태를 유지한 채 최신 약관을 확인해 주세요.'
                : '로그인 상태는 유지됩니다. 현재 약관에 동의해야 계정 기능을 계속 사용할 수 있습니다.'}
            </Text>
          </div>
          <PolicyConsentPanel
            key={`${auth.state.policyPresentation}:${auth.state.policy.termsVersion}:${auth.state.policy.privacyVersion}`}
            links={links}
            signup={false}
            onSubmit={() => void auth.submitPolicy()}
          />
          <AccountControls
            withdrawalConfirmed={withdrawalConfirmed}
            withdrawalReconfirmationRequired={
              withdrawalPrepared && withdrawalReconfirmationRequired
            }
            onWithdrawalConfirmed={updateWithdrawalConfirmation}
            onLogout={(scope) => void auth.logout(scope)}
            onWithdraw={withdrawConfirmedAccount}
          />
        </section>
      );
    }
    return (
      <section className="grid gap-5" aria-labelledby="auth-heading">
        <div className="grid gap-2" role="status" aria-live="polite">
          <h1
            id="auth-heading"
            ref={headingRef}
            tabIndex={-1}
            className="text-xl font-bold focus:outline-none"
          >
            내정보
          </h1>
          <Text className="text-[var(--pp-color-content-secondary)]">카카오 계정으로 로그인됨</Text>
        </div>
        <AccountControls
          withdrawalConfirmed={withdrawalConfirmed}
          withdrawalReconfirmationRequired={withdrawalPrepared && withdrawalReconfirmationRequired}
          onWithdrawalConfirmed={updateWithdrawalConfirmation}
          onLogout={(scope) => void auth.logout(scope)}
          onWithdraw={withdrawConfirmedAccount}
        />
      </section>
    );
  }

  if (auth.state.kind === 'deleted-provider-action-required') {
    return (
      <div role="alert" className="grid gap-4">
        <h1 ref={headingRef} tabIndex={-1} className="text-xl font-bold focus:outline-none">
          계정이 삭제됐습니다
        </h1>
        <Text>DotoLink 계정과 세션은 삭제됐습니다. Apple 설정에서 DotoLink의 연결을 직접 해제해 주세요.</Text>
      </div>
    );
  }

  if (auth.state.kind === 'deletion-pending') {
    return (
      <div role="alert" className="grid gap-4">
        <h1 ref={headingRef} tabIndex={-1} className="text-xl font-bold focus:outline-none">
          계정 삭제 처리 중
        </h1>
        <Text>
          DotoLink 계정과 세션은 삭제됐습니다. 카카오 연결 해제는 서버에서 계속 처리합니다.
        </Text>
      </div>
    );
  }

  if (auth.state.kind === 'retryable-error') {
    return (
      <section
        className="relative mx-auto flex min-h-[100dvh] w-full max-w-[390px] flex-1 flex-col overflow-x-hidden overflow-y-auto bg-[#f7f3ec] tracking-[-.25px] text-[#1e1b18]"
        aria-labelledby="auth-heading"
      >
        <LoginHero headingRef={headingRef} />
        <div
          role="alert"
          className="mt-auto grid gap-3 px-6 pt-6 pb-[max(24px,env(safe-area-inset-bottom))]"
        >
          <RetryAction
            key={`${auth.state.reason}:${auth.state.retryAt ?? 'unbounded'}`}
            retryAt={auth.state.retryAt}
            onRetry={() => void auth.retry()}
          />
          <p className="text-center text-xs leading-[19px] text-[#5a5a5a]">
            연결이 원활하지 않아요. 잠시 후 다시 시도해 주세요.
          </p>
        </div>
      </section>
    );
  }

  const terminalCopy =
    auth.state.reason === 'account-disabled'
      ? {
          heading: '사용할 수 없는 계정입니다',
          description: '이 카카오 계정으로 DotoLink 로그인을 계속할 수 없습니다.',
        }
      : auth.state.reason === 'security'
        ? {
            heading: '로그인 보안 확인에 실패했습니다',
            description: '로그인 정보를 안전하게 확인하지 못했습니다. 처음부터 다시 시작해 주세요.',
          }
        : auth.state.reason === 'callback'
          ? {
              heading: '카카오 로그인을 완료하지 못했습니다',
              description: '카카오 로그인부터 다시 시작해 주세요.',
            }
          : {
              heading: '로그인 응답을 확인하지 못했습니다',
              description: '로그인 정보를 확인하지 못했습니다. 잠시 후 다시 시도해 주세요.',
            };

  return (
    <div role="alert" className="grid gap-4">
      <h1 ref={headingRef} tabIndex={-1} className="text-xl font-bold focus:outline-none">
        {terminalCopy.heading}
      </h1>
      <Text>{terminalCopy.description}</Text>
      {auth.state.reason === 'account-disabled' ? null : (
        <Button className={ACTION_CLASS} onClick={() => void auth.retry()}>
          처음부터 다시 확인
        </Button>
      )}
    </div>
  );
}
