import { CheckboxMark } from '../../components/ui/checkbox-mark';
import type { AuthReturnTarget } from '@pinpop/shared';
import { useEffect, useRef, useState, type ElementRef, type RefObject } from 'react';
import {
  AccessibilityInfo,
  findNodeHandle,
  InteractionManager,
  Platform,
  Pressable,
  ScrollView,
  StyleSheet,
  View,
} from 'react-native';
import { nativeLightTokens } from '@pinpop/design-system/native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { Button, Surface, Text } from '../../components/ui';
import { FeatureHeader } from '../../components/layout/feature-header';
import { usePageBack, type PageNavigation } from '../../components/layout/page-navigation';
import { nativeAuthShowsBack } from './native-auth-back';
import { DpIcon } from '../../components/ui/dp-icon';
import { myRoomColors } from '../../components/ui/my-room-colors';
import { AccountControls, AccountIntroduction, WithdrawalIntroduction } from './account-content';

import { useNativeAuth } from './auth-provider';
import {
  NativeAuthAction,
  NativeAuthLanding,
  NativeAuthLoadingScreen,
} from './native-auth-landing';
import {
  NativeAppleLoginAction,
  NativeLoginAction,
  NativeLoginScreen,
  NativeSignupScreen,
} from './native-login-screen';
import type {
  NativeAuthPolicyView,
  NativeAuthPresentationGeneration,
  NativeAuthState,
  WithdrawalConfirmation,
} from './auth-runtime';
import { translateText } from '../../components/ui/localization';

const styles = StyleSheet.create({
  actions: {
    gap: nativeLightTokens.spacing.sm,
  },
  checkbox: {
    alignItems: 'center',
    flexDirection: 'row',
    gap: nativeLightTokens.spacing.md,
    minHeight: 44,
  },
  checkboxBox: {
    alignItems: 'center',
    borderColor: myRoomColors.ink,
    borderRadius: 5,
    borderWidth: 1.5,
    height: 24,
    justifyContent: 'center',
    width: 24,
  },
  checkboxBoxChecked: {
    backgroundColor: nativeLightTokens.color.primary,
  },
  checkboxMark: {
    color: nativeLightTokens.color.onPrimary,
    fontSize: 16,
    fontWeight: '700',
  },
  content: {
    gap: 24,
    paddingBottom: nativeLightTokens.spacing.xxl,
  },
  panel: {
    borderColor: nativeLightTokens.color.borderSubtle,
    borderRadius: nativeLightTokens.radius?.md ?? 16,
    borderWidth: 1,
    gap: nativeLightTokens.spacing.md,
    padding: nativeLightTokens.spacing.lg,
  },
  root: {
    flex: 1,
    backgroundColor: myRoomColors.paper,
  },
  status: {
    gap: nativeLightTokens.spacing.sm,
  },
});

function StateHeading({
  children,
  headingRef,
}: {
  readonly children: string;
  readonly headingRef: RefObject<ElementRef<typeof View> | null>;
}) {
  return (
    <View ref={headingRef} accessible accessibilityLabel={translateText(children)} accessibilityRole="header">
      <Text accessibilityElementsHidden textRole="title">
        {children}
      </Text>
    </View>
  );
}

function StatusPanel({
  description,
  heading,
  headingRef,
  alert = false,
}: {
  readonly description: string;
  readonly heading: string;
  readonly headingRef: RefObject<ElementRef<typeof View> | null>;
  readonly alert?: boolean;
}) {
  return (
    <View
      accessibilityLiveRegion={alert ? 'assertive' : 'polite'}
      accessibilityRole={alert ? 'alert' : undefined}
      style={styles.status}
    >
      <StateHeading headingRef={headingRef}>{heading}</StateHeading>
      <Text color="contentSecondary">{description}</Text>
    </View>
  );
}

function ConsentCheckbox({
  checked,
  label,
  onChange,
}: {
  readonly checked: boolean;
  readonly label: string;
  readonly onChange: (checked: boolean) => void;
}) {
  return (
    <Pressable
      accessibilityLabel={translateText(label)}
      accessibilityRole="checkbox"
      accessibilityState={{ checked }}
      onPress={() => onChange(!checked)}
      style={styles.checkbox}
    >
      <CheckboxMark checked={checked} />
      <Text style={{ color: myRoomColors.ink, flex: 1, fontSize: 13, lineHeight: 20 }}>
        {label}
      </Text>
    </Pressable>
  );
}

function PolicyPanel({
  accepted,
  busy,
  onAccepted,
  onCancel,
  onOpen,
  onSubmit,
  policy,
}: {
  readonly accepted: boolean;
  readonly busy: boolean;
  readonly onAccepted: (accepted: boolean) => void;
  readonly onCancel?: () => void;
  readonly onOpen: (kind: 'terms' | 'privacy') => void;
  readonly onSubmit: () => void;
  readonly policy: NativeAuthPolicyView;
}) {
  return (
    <Surface accessibilityLabel={translateText('약관 동의')} style={styles.panel}>
      <View style={styles.actions}>
        <Button
          accessibilityHint={policy.terms}
          label="이용약관 보기"
          variant="tertiary"
          onPress={() => onOpen('terms')}
        />
        <Button
          accessibilityHint={policy.privacy}
          label="개인정보 처리방침 보기"
          variant="tertiary"
          onPress={() => onOpen('privacy')}
        />
      </View>
      <ConsentCheckbox
        checked={accepted}
        label="이용약관과 개인정보 처리방침에 동의합니다."
        onChange={onAccepted}
      />
      <Button
        disabled={!accepted || busy}
        label={busy ? '처리 중' : '동의하고 계속'}
        onPress={onSubmit}
      />
      {onCancel === undefined ? null : (
        <Button disabled={busy} label="가입 취소" variant="secondary" onPress={onCancel} />
      )}
    </Surface>
  );
}

function anonymousNotice(
  state: Extract<NativeAuthState, { readonly phase: 'anonymous' }>,
  provider: string,
): string {
  switch (state.notice) {
    case 'cancelled':
      return `${provider} 로그인을 취소했습니다.`;
    case 'expired':
      return `가입 확인 시간이 만료되었습니다. ${provider} 로그인부터 다시 시작해 주세요.`;
    case 'signed-out':
      return '로그아웃했습니다.';
    case 'deleted':
      return '계정과 로그인 세션을 삭제했습니다.';
    case 'apple-revoked':
      return 'Apple 인증이 해제되었습니다. 다시 로그인해 주세요.';
    case 'apple-revoked-storage':
      return 'Apple 인증이 해제되었습니다. 기기의 저장된 로그인 정보를 지운 뒤 다시 로그인해 주세요.';
    case 'deleted-provider-action-required':
      return '도토링크 계정과 세션은 삭제됐습니다. Apple 설정에서 도토링크 연결을 직접 해제해 주세요.';
    case 'apple-withdrawal-result-unknown':
      return '탈퇴 요청의 최종 결과를 확인하지 못했습니다. 이 기기의 로그인 정보는 정리했습니다. Apple 설정에서 연결 상태를 확인하고, 연결이 남아 있으면 직접 해제해 주세요.';
    case 'none':
      return '로그인하면 저장한 장소와 계정 설정을 이어서 사용할 수 있습니다.';
  }
}

function useRetryBlocked(retryAt: number | null): boolean {
  const [clock, setClock] = useState(() => Date.now());
  useEffect(() => {
    const current = Date.now();
    setClock(current);
    if (retryAt === null || current >= retryAt) return undefined;
    const timer = globalThis.setTimeout(() => setClock(Date.now()), retryAt - current + 1);
    return () => globalThis.clearTimeout(timer);
  }, [retryAt]);
  return retryAt !== null && clock < retryAt;
}

export function NativeAuthSurface({
  presentationGeneration = null,
  onClose,
  closeDisabled = false,
  navigation,
}: {
  readonly presentationGeneration?: NativeAuthPresentationGeneration | null;
  readonly onClose?: () => void;
  readonly closeDisabled?: boolean;
  readonly navigation?: PageNavigation;
} = {}) {
  const auth = useNativeAuth();
  const kakaoAttempt = auth.state.phase === 'opening-browser' ? auth.state.kakaoAttempt : undefined;
  const cancelKakaoLogin = auth.cancelKakaoLogin;
  useEffect(() => {
    if (kakaoAttempt === undefined) return;
    return () => { void cancelKakaoLogin?.(kakaoAttempt); };
  }, [cancelKakaoLogin, kakaoAttempt, presentationGeneration]);
  const insets = useSafeAreaInsets();
  const provider = auth.provider === 'apple' ? 'Apple' : '카카오';
  const restartLogin = (returnTarget: AuthReturnTarget = 'me') =>
    auth.provider === 'apple'
      ? auth.loginApple?.(returnTarget, presentationGeneration)
      : auth.login(returnTarget, presentationGeneration);
  const headingRef = useRef<ElementRef<typeof View>>(null);
  const withdrawalRef = useRef<WithdrawalConfirmation | null>(null);
  const bindingEpochRef = useRef(auth.principalBindingEpoch);
  bindingEpochRef.current = auth.principalBindingEpoch;
  const [policyAccepted, setPolicyAccepted] = useState(false);
  const [withdrawalConfirmed, setWithdrawalConfirmed] = useState(false);
  // Dismiss only this presentation; credentials and the entry gate stay owned by Auth.
  const [dismissedError, setDismissedError] = useState<NativeAuthState | null>(null);
  const showingLoginGuidance = dismissedError === auth.state && auth.residualRecovery === null;
  const retryAt = auth.state.phase === 'retryable-error' ? auth.state.retryAt : null;
  const retryBlocked = useRetryBlocked(retryAt);
  const visiblePhase = auth.residualRecovery?.phase ?? auth.state.phase;

  const policyKey =
    auth.state.phase === 'signup-policy-required' || auth.state.phase === 'policy-required'
      ? `${auth.state.phase}:${auth.state.policy.termsVersion}:${auth.state.policy.privacyVersion}`
      : auth.state.phase;

  useEffect(() => setPolicyAccepted(false), [policyKey]);
  useEffect(() => setDismissedError(null), [auth.state, auth.residualRecovery]);
  useEffect(() => {
    withdrawalRef.current = null;
    setWithdrawalConfirmed(false);
  }, [auth.principalBindingEpoch]);
  useEffect(() => {
    if (auth.state.phase !== 'withdrawal-confirmation') {
      withdrawalRef.current = null;
      setWithdrawalConfirmed(false);
    }
  }, [auth.state.phase]);
  useEffect(() => {
    if (visiblePhase === 'bootstrapping') return undefined;
    const task = InteractionManager.runAfterInteractions(() => {
      const node = findNodeHandle(headingRef.current);
      if (node !== null) AccessibilityInfo.setAccessibilityFocus(node);
    });
    return () => task.cancel();
  }, [visiblePhase, policyKey, showingLoginGuidance]);

  useEffect(() => {
    if (Platform?.OS !== 'ios') return;
    const message =
      auth.state.phase === 'opening-browser'
        ? `${provider} 인증을 진행합니다.`
        : auth.state.phase === 'exchanging-ticket' || auth.state.phase === 'confirming-session'
          ? '로그인을 완료하고 있습니다.'
          : auth.state.phase === 'retryable-error' || auth.state.phase === 'terminal-error'
            ? '로그인을 완료하지 못했습니다. 다시 시도해 주세요.'
            : auth.state.phase === 'anonymous' && auth.state.notice !== 'none'
              ? anonymousNotice(auth.state, provider)
              : null;
    if (message !== null) AccessibilityInfo.announceForAccessibility?.(translateText(message));
  }, [auth.state, provider]);

  const beginWithdrawal = async (): Promise<void> => {
    const epoch = bindingEpochRef.current;
    const confirmation = await auth.prepareWithdrawal();
    if (confirmation !== null && epoch === bindingEpochRef.current) {
      withdrawalRef.current = confirmation;
      setWithdrawalConfirmed(false);
    }
  };

  const finishWithdrawal = (): void => {
    const confirmation = withdrawalRef.current;
    withdrawalRef.current = null;
    setWithdrawalConfirmed(false);
    if (confirmation !== null) void auth.confirmWithdrawal(confirmation);
  };

  const cancelWithdrawal = (): void => {
    if (!auth.cancelWithdrawalConfirmation()) return;
    withdrawalRef.current = null;
    setWithdrawalConfirmed(false);
  };

  const back = usePageBack(navigation, {
    onBack: () => onClose?.(),
    disabled:
      closeDisabled || !onClose || !nativeAuthShowsBack(auth.state, auth.residualRecovery != null),
    guarded: auth.state.phase === 'withdrawal-confirmation',
    confirmBack: (_accept, cancel) => {
      // Confirmation is an in-page state: cancel it without dismissing the account page
      // or remounting the owner of the one-use withdrawal confirmation.
      cancelWithdrawal();
      cancel();
    },
  });

  const accountControls = (
    <AccountControls
      onCurrentLogout={() => void auth.logout('current')}
      onAllLogout={() => void auth.logout('all')}
      onWithdrawal={() => void beginWithdrawal()}
    />
  );

  const closeError = () => {
    if (onClose && !closeDisabled) {
      if (navigation && nativeAuthShowsBack(auth.state)) back();
      else onClose();
    } else {
      setDismissedError(auth.state);
    }
  };
  const closeAction = (
    <NativeAuthAction label="닫기" variant="close" minWidth={80} onPress={closeError} />
  );
  const clearAction = (variant: 'primary' | 'secondary' = 'secondary') => (
    <NativeAuthAction
      label="로그인 정보 삭제"
      minWidth={144}
      variant={variant}
      onPress={() => void auth.clearLocalSession()}
    />
  );

  if (showingLoginGuidance) {
    return (
      <NativeLoginScreen headingRef={headingRef} onClose={closeDisabled ? undefined : onClose}>
        <View style={{ alignItems: 'center', gap: 12 }}>
          <Text color="contentSecondary" style={{ textAlign: 'center' }}>
            로그인 상태 확인을 마친 뒤 시작할 수 있어요.
          </Text>
          <NativeAuthAction
            label="로그인 상태 확인"
            minWidth={144}
            onPress={() => {
              setDismissedError(null);
              if (auth.state.phase === 'retryable-error' && auth.state.canRetry && !retryBlocked)
                void auth.retry();
            }}
          />
        </View>
      </NativeLoginScreen>
    );
  }

  let body;
  if (auth.residualRecovery !== null) {
    const remotePending = auth.residualRecovery.phase === 'residual-session-warning';
    return (
      <NativeAuthLanding
        heading={remotePending ? '로그인을 마무리하지 못했어요' : '로그인 정보 정리가 필요해요'}
        description={
          remotePending
            ? '로그인 정보를 정리한 뒤\n다시 시작할 수 있어요.'
            : '이 기기의 로그인 정보를 정리하고\n다시 로그인해 주세요.'
        }
        headingRef={headingRef}
      >
        {clearAction()}
        <NativeAuthAction
          label="정리 재시도"
          minWidth={116}
          onPress={() => void auth.retryResidualCleanup()}
        />
      </NativeAuthLanding>
    );
  } else if (auth.state.phase === 'anonymous') {
    const blocked = auth.state.notice === 'apple-revoked-storage';
    const kakao = (
      <NativeLoginAction
        key="kakao"
        label="카카오로 시작하기"
        disabled={blocked}
        hint={
          auth.state.notice === 'none'
            ? '처음이라면 로그인 후 가입을 이어서 진행해요.'
            : anonymousNotice(auth.state, provider)
        }
        onPress={() => void auth.login('me', presentationGeneration)}
      />
    );
    return (
      <NativeLoginScreen headingRef={headingRef} onClose={onClose}>
        {blocked ? (
          <View>
            <Text accessibilityRole="alert">{anonymousNotice(auth.state, provider)}</Text>
            <Button label="Apple 로그인 정보 정리 다시 시도" onPress={() => void auth.retry()} />
          </View>
        ) : Platform.OS === 'ios' ? (
          [
            kakao,
            <NativeAppleLoginAction
              key="apple"
              disabled={!auth.appleAvailable}
              onPress={() => void auth.loginApple?.('me', presentationGeneration)}
            />,
          ]
        ) : (
          kakao
        )}
      </NativeLoginScreen>
    );
  } else if (
    auth.state.phase === 'opening-browser' ||
    auth.state.phase === 'waiting-for-link' ||
    auth.state.phase === 'exchanging-ticket'
  ) {
    const kakao = (
      <NativeLoginAction
        key="kakao"
        disabled
        label={
          auth.state.phase === 'exchanging-ticket'
            ? '로그인 완료 중'
            : provider === 'Apple'
              ? '카카오로 시작하기'
              : '카카오로 이동 중'
        }
        hint={`${provider}에서 인증을 마치면 앱으로 돌아와요.`}
        onPress={() => undefined}
      />
    );
    return (
      <NativeLoginScreen headingRef={headingRef} onClose={onClose}>
        {Platform.OS === 'ios'
          ? [kakao, <NativeAppleLoginAction key="apple" disabled onPress={() => undefined} />]
          : kakao}
        {kakaoAttempt !== undefined ? (
          <NativeAuthAction label="로그인 취소" variant="secondary"
            onPress={() => void cancelKakaoLogin?.(kakaoAttempt)} />
        ) : null}
      </NativeLoginScreen>
    );
  } else if (auth.state.phase === 'login-recovery') {
    const returnTarget = auth.state.returnTarget;
    return (
      <NativeAuthLanding
        description={'로그인을 다시 시작하거나\n취소할 수 있어요.'}
        heading="이전 로그인이 남아 있어요"
        headingRef={headingRef}
      >
        <NativeAuthAction
          label="로그인 취소"
          minWidth={116}
          variant="secondary"
          onPress={() => void auth.cancelLoginRecovery()}
        />
        {auth.provider === 'apple' ? (
          <View style={{ width: '100%' }}>
            <NativeAppleLoginAction onPress={() => void restartLogin(returnTarget)} />
          </View>
        ) : (
          <NativeAuthAction
            label="다시 로그인"
            minWidth={116}
            onPress={() => void restartLogin(returnTarget)}
          />
        )}
      </NativeAuthLanding>
    );
  } else if (auth.state.phase === 'signup-policy-required') {
    return (
      <NativeSignupScreen
        provider={auth.provider}
        canComplete={auth.state.canComplete}
        headingRef={headingRef}
        accepted={policyAccepted}
        policy={auth.state.policy}
        onAccepted={setPolicyAccepted}
        onCancel={() => void auth.cancelSignup()}
        onOpen={(kind) => void auth.openPolicy(kind)}
        onSubmit={() => void auth.completeSignup(policyAccepted)}
      />
    );
  } else if (auth.state.phase === 'policy-required') {
    body = (
      <View style={styles.content}>
        <AccountIntroduction provider={provider} />
        <StatusPanel
          description="로그인 상태는 유지됩니다. 현재 약관에 동의해야 계정 기능을 계속 사용할 수 있습니다."
          heading="변경된 약관 동의"
          headingRef={headingRef}
        />
        <PolicyPanel
          accepted={policyAccepted}
          busy={false}
          policy={auth.state.policy}
          onAccepted={setPolicyAccepted}
          onOpen={(kind) => void auth.openPolicy(kind)}
          onSubmit={() => void auth.acceptCurrentPolicy(policyAccepted)}
        />
        {accountControls}
      </View>
    );
  } else if (auth.state.phase === 'authenticated') {
    body = (
      <View style={styles.content}>
        <AccountIntroduction provider={provider} headingRef={headingRef} />
        {accountControls}
      </View>
    );
  } else if (auth.state.phase === 'withdrawal-confirmation') {
    body = (
      <View style={styles.content}>
        <WithdrawalIntroduction headingRef={headingRef}>
          <ConsentCheckbox
            checked={withdrawalConfirmed}
            label="계정 삭제 결과를 확인했습니다."
            onChange={setWithdrawalConfirmed}
          />
        </WithdrawalIntroduction>
      </View>
    );
  } else if (auth.state.phase === 'deletion-pending') {
    body = (
      <StatusPanel
        alert
        description={
          (auth.state.provider ?? auth.provider) === 'apple'
            ? '도토링크 계정과 세션은 삭제됐습니다. Apple 연결 해제는 최대 30일 동안 재시도합니다. 완료되지 않으면 Apple 설정에서 직접 연결을 해제해 주세요.'
            : '도토링크 계정과 세션은 삭제됐습니다. 카카오 연결 해제는 서버에서 계속 처리합니다.'
        }
        heading="계정 삭제 처리 중"
        headingRef={headingRef}
      />
    );
  } else if (auth.state.phase === 'storage-unavailable') {
    const clearOnly = auth.state.canClearLocal && !auth.state.canRetry;
    return (
      <NativeAuthLanding
        description={
          clearOnly
            ? '이 기기의 로그인 정보를 삭제한 뒤\n다시 로그인해 주세요.'
            : auth.state.canClearLocal
              ? '다시 시도해 주세요. 계속 실패하면\n이 기기의 로그인 정보를 삭제해 주세요.'
              : '기기 잠금을 해제한 뒤\n다시 시도해 주세요.'
        }
        heading={clearOnly ? '로그인 정보를 저장하지 못했어요' : '로그인 정보를 불러올 수 없어요'}
        headingRef={headingRef}
      >
        {clearOnly || !auth.state.canClearLocal ? closeAction : null}
        {auth.state.canClearLocal ? clearAction(clearOnly ? 'primary' : 'secondary') : null}
        {auth.state.canRetry ? (
          auth.state.retryAction === 'apple-login' ? (
            <View style={{ width: '100%' }}>
              <NativeAppleLoginAction onPress={() => void auth.retry()} />
            </View>
          ) : (
            <NativeAuthAction label="다시 시도" onPress={() => void auth.retry()} />
          )
        ) : null}
      </NativeAuthLanding>
    );
  } else if (auth.state.phase === 'retryable-error') {
    const linkFailure = auth.state.reason === 'link';
    const kakaoUnknown = auth.state.reason === 'kakao-result-unknown';
    const browserChoice = auth.state.reason === 'kakao-capability' || auth.state.reason === 'kakao-busy';
    return (
      <NativeAuthLanding
        description={
          retryBlocked
            ? '요청이 많아 잠시 기다려야 해요.'
            : kakaoUnknown
              ? '로그인 결과를 확인하지 못했어요.\n로그인을 새로 시작해 주세요.'
            : linkFailure
              ? '로그인 링크를 확인하지 못했어요.\n로그인을 다시 시작해 주세요.'
              : '연결을 확인한 뒤 다시 시도해 주세요.'
        }
        heading={retryBlocked ? '잠시 후 다시 시도해 주세요' : '로그인 상태를 확인하지 못했어요'}
        headingRef={headingRef}
      >
        {closeAction}
        {auth.state.canRetry ? (
          auth.state.retryAction === 'apple-login' ? (
            <View style={{ width: '100%' }}>
              <NativeAppleLoginAction disabled={retryBlocked} onPress={() => void auth.retry()} />
            </View>
          ) : (
            <NativeAuthAction
              disabled={retryBlocked}
              minWidth={retryBlocked ? 132 : 104}
              label={retryBlocked ? '잠시 후 재시도' : '다시 시도'}
              onPress={() => void auth.retry()}
            />
          )
        ) : linkFailure && auth.state.retryAction !== 'apple-login' ? (
          <NativeAuthAction
            label="다시 로그인"
            minWidth={116}
            disabled={retryBlocked}
            onPress={() => void auth.login('me', presentationGeneration)}
          />
        ) : null}
        {browserChoice && auth.loginBrowser !== undefined ? (
          <NativeAuthAction label="브라우저로 로그인" variant="secondary" disabled={retryBlocked}
            onPress={() => void auth.loginBrowser?.('me', presentationGeneration)} />
        ) : null}
      </NativeAuthLanding>
    );
  } else if (auth.state.phase === 'terminal-error') {
    const canRestart =
      auth.state.reason === 'ticket-terminal' || auth.state.reason === 'signup-terminal';
    return (
      <NativeAuthLanding
        description={
          auth.state.reason === 'account-unavailable'
            ? '계정 상태를 확인해 주세요.'
            : '로그인 정보를 확인할 수 없어요.\n잠시 후 다시 접속해 주세요.'
        }
        heading={
          auth.state.reason === 'account-unavailable'
            ? '이 계정으로 로그인할 수 없어요'
            : '로그인을 완료하지 못했어요'
        }
        headingRef={headingRef}
      >
        {closeAction}
        {canRestart ? (
          auth.provider === 'apple' ? (
            <View style={{ width: '100%' }}>
              <NativeAppleLoginAction onPress={() => void restartLogin()} />
            </View>
          ) : (
            <NativeAuthAction
              label="다시 로그인"
              minWidth={116}
              onPress={() => void restartLogin()}
            />
          )
        ) : null}
      </NativeAuthLanding>
    );
  } else if (
    auth.state.phase === 'bootstrapping' ||
    auth.state.phase === 'refreshing' ||
    auth.state.phase === 'confirming-session'
  ) {
    return <NativeAuthLoadingScreen headingRef={headingRef} />;
  } else if (auth.state.phase === 'logging-out') {
    body = (
      <StatusPanel
        description={
          auth.state.scope === 'all'
            ? '모든 기기의 도토링크 로그인 세션을 종료하고 있습니다.'
            : '이 기기의 도토링크 로그인 세션을 종료하고 있습니다.'
        }
        heading="로그아웃 중"
        headingRef={headingRef}
      />
    );
  } else {
    const progressCopy: Record<
      Exclude<
        NativeAuthState['phase'],
        | 'anonymous'
        | 'opening-browser'
        | 'waiting-for-link'
        | 'exchanging-ticket'
        | 'login-recovery'
        | 'signup-policy-required'
        | 'policy-required'
        | 'authenticated'
        | 'withdrawal-confirmation'
        | 'deletion-pending'
        | 'storage-unavailable'
        | 'retryable-error'
        | 'terminal-error'
        | 'logging-out'
        | 'bootstrapping'
        | 'refreshing'
        | 'confirming-session'
      >,
      readonly [string, string]
    > = {
      'completing-signup': ['가입 완료 중', '동의한 약관으로 가입과 로그인을 완료하고 있습니다.'],
      'preparing-withdrawal': [
        '계정 상태 확인 중',
        '탈퇴 전 현재 로그인 계정을 다시 확인하고 있습니다.',
      ],
      withdrawing: ['탈퇴 처리 중', '로컬 계정과 로그인 세션을 삭제하고 있습니다.'],
    };
    const [heading, description] = progressCopy[auth.state.phase];
    body = <StatusPanel description={description} heading={heading} headingRef={headingRef} />;
  }

  return (
    <View style={styles.root}>
      <FeatureHeader
        appearance="my-room"
        title={auth.state.phase === 'withdrawal-confirmation' ? '계정 탈퇴 확인' : '계정 관리'}
        leading={
          onClose ? (
            <Pressable
              accessibilityRole="button"
              accessibilityLabel={translateText(
                auth.state.phase === 'withdrawal-confirmation'
                  ? '계정 관리로 돌아가기'
                  : '로그인 및 계정 관리 닫기',
              )}
              accessibilityState={{ disabled: closeDisabled }}
              disabled={closeDisabled}
              onPress={
                navigation
                  ? back
                  : auth.state.phase === 'withdrawal-confirmation'
                    ? cancelWithdrawal
                    : onClose
              }
              style={{ width: 48, height: 48, alignItems: 'center', justifyContent: 'center' }}
            >
              <DpIcon name="back" />
            </Pressable>
          ) : null
        }
      />
      <ScrollView
        accessibilityLabel={translateText(`${provider} 로그인 및 계정 관리`)}
        contentContainerStyle={[styles.content, { padding: 24, paddingBottom: 24 + insets.bottom }]}
        keyboardShouldPersistTaps="handled"
        style={styles.root}
      >
        {body}
      </ScrollView>
      {auth.state.phase === 'withdrawal-confirmation' && (
        <View
          style={{
            paddingHorizontal: 24,
            paddingTop: 12,
            paddingBottom: Math.max(24, insets.bottom),
            gap: 12,
          }}
        >
          <Button
            disabled={!withdrawalConfirmed || withdrawalRef.current === null}
            label="계정 탈퇴"
            onPress={finishWithdrawal}
          />
          <Button label="탈퇴 취소" variant="secondary" onPress={cancelWithdrawal} />
        </View>
      )}
    </View>
  );
}
