vi.mock('expo-image', () => ({ Image: 'Image' }));
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createNativeStyleInteropProbe } from '../../components/ui/native-style-interop.test-helper';

const effects = vi.hoisted(() => ({ callbacks: [] as Array<() => unknown>, announce: vi.fn() }));
const auth = vi.hoisted(() => ({
  state: { phase: 'anonymous', notice: 'none' } as Record<string, any>,
  residualRecovery: null,
  principalBindingEpoch: 1,
  login: vi.fn(),
  loginApple: vi.fn(),
  loginBrowser: vi.fn(),
  cancelKakaoLogin: vi.fn(),
  provider: 'kakao',
  appleAvailable: false,
  retry: vi.fn(),
  completeSignup: vi.fn(),
  cancelSignup: vi.fn(),
  cancelWithdrawalConfirmation: vi.fn(() => true),
  openPolicy: vi.fn(),
}));
vi.mock('expo-apple-authentication', () => ({
  AppleAuthenticationButton: 'apple-button',
  AppleAuthenticationButtonType: { CONTINUE: 2 },
  AppleAuthenticationButtonStyle: { BLACK: 2 },
}));
vi.mock('./auth-provider', () => ({ useNativeAuth: () => auth }));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useEffect: (callback: () => unknown) => {
    effects.callbacks.push(callback);
  },
  useRef: (value: unknown) => ({ current: value }),
  useState: (value: any) => [typeof value === 'function' ? value() : value, vi.fn()],
}));
vi.mock('react-native', () => ({
  Platform: { OS: 'ios' },
  AccessibilityInfo: { announceForAccessibility: effects.announce, setAccessibilityFocus: vi.fn() },
  InteractionManager: { runAfterInteractions: () => ({ cancel() {} }) },
  Image: 'image',
  Pressable: 'pressable',
  View: 'view',
  ScrollView: 'scroll',
  StyleSheet: { create: (styles: unknown) => styles },
  useWindowDimensions: () => ({ width: 390, height: 844 }),
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 44, bottom: 34, left: 0, right: 0 }),
}));
vi.mock('../../components/ui', () => ({ Text: 'text', Button: 'button', Surface: 'surface' }));

import { LoginSaveStory } from './login-save-story';
import { DotoLinkLogo } from '../../components/layout/feature-header';
import { NativeAuthSurface } from './auth-surface';
import { NativeAuthAction, NativeAuthLanding } from './native-auth-landing';
import {
  NativeAppleLoginAction,
  NativeLoginAction,
  NativeLoginScreen,
  NativeSignupScreen,
} from './native-login-screen';

function nodes(node: any): any[] {
  if (Array.isArray(node)) return node.flatMap(nodes);
  return node?.props ? [node, ...nodes(node.props.children)] : [];
}
function text(node: any): string {
  if (Array.isArray(node)) return node.map(text).join('');
  if (typeof node === 'string') return node;
  return node?.props ? text(node.props.children) : '';
}

describe('Figma DotoLink Native login', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    auth.state = { phase: 'anonymous', notice: 'none' };
    auth.provider = 'kakao';
    auth.appleAvailable = false;
  });

  it('preserves the Kakao button layout and press feedback through iOS NativeWind', () => {
    const resolve = createNativeStyleInteropProbe();
    const root = NativeLoginAction({ label: '카카오로 시작하기', hint: '', onPress: vi.fn() });
    const button = nodes(root).find((node) => node.type === 'pressable');
    expect(resolve(button.props).style).toMatchObject({
      flexDirection: 'row',
      backgroundColor: '#FEE500',
    });
    expect(resolve(button.props, true).style.opacity).toBe(0.75);
  });

  it('renders the common header brand, copy, share-to-place illustration and safe-area-aware layout', () => {
    const root = NativeLoginScreen({ headingRef: { current: null }, children: null, onClose: vi.fn() });
    expect(text(root)).toContain('SNS에서 발견한 장소들을\n도토링크로 수집하세요');
    expect(text(root)).toContain('게시글 속 정보와 방문에 필요한\n정보를 알아서 채워줘요.');
    const logo = nodes(root).find(n => n.type === 'image' && n.props.accessibilityLabel === '도토링크');
    expect(logo.props.source).toBeDefined();
    expect(logo.props.style).toMatchObject({width: 140, height: 140 * 819 / 1920});
    expect(nodes(root).some(n => n.props.accessibilityLabel === '로그인 닫기')).toBe(false);
    expect(nodes(root).filter((n) => n.type === LoginSaveStory)).toHaveLength(1);
    expect(root.props.contentContainerStyle[1].paddingBottom).toBe(34);
    expect(root.props.testID).toBe('native-login-screen');
  });

  it('keeps the current login target and presentation generation', () => {
    const close = vi.fn();
    const root = NativeAuthSurface({ presentationGeneration: 13, onClose: close });
    expect(root.type).toBe(NativeLoginScreen);
    expect(root.props.onClose).toBe(close);
    const kakao = nodes(root).find((n) => n.type === NativeLoginAction);
    expect(kakao.props.label).toBe('카카오로 시작하기');
    expect(nodes(root).find((n) => n.type === NativeAppleLoginAction).props.disabled).toBe(true);
    kakao.props.onPress();
    expect(auth.login).toHaveBeenCalledWith('me', 13);
  });

  it('keeps cancellation accessible without a visible message below the login button', () => {
    auth.state = { phase: 'anonymous', notice: 'cancelled' };
    const root = NativeAuthSurface();
    const kakao = NativeLoginAction(nodes(root).find((n) => n.type === NativeLoginAction).props);
    expect(text(kakao)).toBe('카카오로 시작하기');
    expect(nodes(kakao).find((n) => n.type === 'pressable').props.accessibilityHint).toContain(
      '카카오 로그인을 취소했습니다.',
    );
  });

  it.each(['opening-browser', 'waiting-for-link', 'exchanging-ticket'])(
    'disables duplicate login during %s',
    (phase) => {
      auth.state = { phase };
      const root = NativeAuthSurface();
      expect(root.type).toBe(NativeLoginScreen);
      expect(nodes(root).find((n) => n.type === NativeLoginAction).props.disabled).toBe(true);
      expect(auth.login).not.toHaveBeenCalled();
    },
  );

  it('preserves the existing recovery operation, including retry-after disablement', () => {
    auth.state = { phase: 'retryable-error', reason: 'browser', canRetry: true, retryAt: null };
    let root = NativeAuthSurface();
    expect(root.type).toBe(NativeAuthLanding);
    nodes(root)
      .find((n) => n.type === NativeAuthAction && n.props.label === '다시 시도')
      .props.onPress();
    expect(auth.retry).toHaveBeenCalledOnce();
    expect(auth.login).not.toHaveBeenCalled();
    auth.state.retryAt = Date.now() + 60_000;
    root = NativeAuthSurface();
    expect(
      nodes(root).find((n) => n.type === NativeAuthAction && n.props.label === '잠시 후 재시도')
        .props.disabled,
    ).toBe(true);
  });

  it('keeps signup consent opt-in and retains both policy links and cancellation', () => {
    const policy = {
      terms: 'https://example.com/terms',
      privacy: 'https://example.com/privacy',
      termsVersion: 'v1',
      privacyVersion: 'v1',
    };
    auth.state = { phase: 'signup-policy-required', policy };
    const root = NativeAuthSurface();
    expect(root.type).toBe(NativeSignupScreen);
    expect(root.props.accepted).toBe(false);
    const screen = NativeSignupScreen(root.props);
    const submit = nodes(screen).find((n) => n.type === 'pressable' && text(n) === '동의하고 계속');
    expect(submit.props.disabled).toBe(true);
    nodes(screen)
      .find((n) => n.type === 'pressable' && text(n) === '이용약관 보기')
      .props.onPress();
    expect(auth.openPolicy).toHaveBeenCalledWith('terms');
    nodes(screen)
      .find((n) => n.type === 'pressable' && text(n) === '가입 취소')
      .props.onPress();
    expect(auth.cancelSignup).toHaveBeenCalledOnce();
    expect(auth.completeSignup).not.toHaveBeenCalled();
  });
});

it('offers Apple at equal width and locks both entry points during either provider flow', () => {
  auth.appleAvailable = true;
  auth.provider = 'apple';
  auth.state = { phase: 'anonymous', notice: 'none' };
  const root = NativeAuthSurface({ presentationGeneration: 7 });
  const actions = nodes(root).filter(
    (n) => n.type === NativeLoginAction || n.type === NativeAppleLoginAction,
  );
  expect(actions).toHaveLength(2);
  actions[1].props.onPress();
  expect(auth.loginApple).toHaveBeenCalledWith('me', 7);
  for (const provider of ['apple', 'kakao']) {
    auth.provider = provider;
    auth.state = { phase: 'opening-browser' };
    expect(
      nodes(NativeAuthSurface())
        .filter((n) => n.type === NativeLoginAction || n.type === NativeAppleLoginAction)
        .every((n) => n.props.disabled),
    ).toBe(true);
  }
});

it('uses provider-specific consent and explains local deletion plus bounded revoke', () => {
  auth.provider = 'apple';
  auth.appleAvailable = true;
  auth.state = { phase: 'deletion-pending' };
  const descriptions = nodes(NativeAuthSurface())
    .map((n) => n.props.description ?? '')
    .join('');
  expect(descriptions).toContain('계정과 세션은 삭제');
  expect(descriptions).toContain('30일');
  expect(descriptions).toContain('Apple 설정');
  auth.state = { phase: 'anonymous', notice: 'deleted-provider-action-required' };
  expect(nodes(NativeAuthSurface()).find((n) => n.type === NativeLoginAction).props.hint).toContain(
    'Apple 설정',
  );
  auth.state = { phase: 'anonymous', notice: 'apple-revoked-storage' };
  expect(
    nodes(NativeAuthSurface()).some((n) => n.props.label === 'Apple 로그인 정보 정리 다시 시도'),
  ).toBe(true);
  expect(nodes(NativeAuthSurface()).some((n) => n.type === NativeAppleLoginAction)).toBe(false);
});

it('announces Apple progress, cancellation and errors through the iOS accessibility API', () => {
  auth.provider = 'apple';
  auth.appleAvailable = true;
  for (const [state, message] of [
    [{ phase: 'opening-browser' }, 'Apple 인증을 진행합니다.'],
    [{ phase: 'anonymous', notice: 'cancelled' }, 'Apple 로그인을 취소했습니다.'],
    [
      { phase: 'retryable-error', reason: 'browser', canRetry: true, retryAt: null },
      '로그인을 완료하지 못했습니다. 다시 시도해 주세요.',
    ],
  ] as const) {
    effects.callbacks = [];
    effects.announce.mockClear();
    auth.state = state;
    NativeAuthSurface();
    effects.callbacks.forEach((effect) => effect());
    expect(effects.announce).toHaveBeenCalledWith(message);
  }
});

it('restarts Apple recovery with the original return target and presentation generation', () => {
  auth.login.mockClear();
  auth.loginApple.mockClear();
  auth.provider = 'apple';
  auth.state = { phase: 'login-recovery', returnTarget: 'archive' };
  const action = nodes(NativeAuthSurface({ presentationGeneration: 17 })).find(
    (n) => n.type === NativeAppleLoginAction,
  );
  action.props.onPress();
  expect(auth.loginApple).toHaveBeenCalledWith('archive', 17);
  expect(auth.login).not.toHaveBeenCalled();
});

it('retains signup cancellation and disables completion when Apple admission stops', () => {
  auth.cancelSignup.mockClear();
  auth.provider = 'apple';
  auth.state = {
    phase: 'signup-policy-required',
    canComplete: false,
    policy: {
      terms: 'https://example.test/terms',
      privacy: 'https://example.test/privacy',
      termsVersion: 'v1',
      privacyVersion: 'v1',
    },
  };
  const surface = NativeAuthSurface();
  const screen = NativeSignupScreen({ ...surface.props, accepted: true });
  const submit = nodes(screen).find((n) => n.type === 'pressable' && text(n) === '동의하고 계속');
  expect(submit.props.disabled).toBe(true);
  expect(text(screen)).toContain('현재 Apple 가입을 완료할 수 없습니다.');
  nodes(screen)
    .find((n) => n.type === 'pressable' && text(n) === '가입 취소')
    .props.onPress();
  expect(auth.cancelSignup).toHaveBeenCalledOnce();
});

it.each(['browser', 'membership-ticket', 'signup-completion', 'storage'])(
  'uses the official Apple control only for the captured %s fresh-login retry',
  (reason) => {
    vi.clearAllMocks();
    auth.provider = 'kakao';
    auth.appleAvailable = false;
    auth.state =
      reason === 'storage'
        ? {
            phase: 'storage-unavailable',
            canRetry: true,
            canClearLocal: true,
            retryAction: 'apple-login',
          }
        : {
            phase: 'retryable-error',
            reason,
            canRetry: true,
            retryAt: null,
            retryAction: 'apple-login',
          };
    let root = NativeAuthSurface();
    const action = nodes(root).find((n) => n.type === NativeAppleLoginAction);
    expect(action).toBeDefined();
    if (reason === 'browser') expect(root.props.description).toContain('연결을 확인한 뒤');
    action.props.onPress();
    expect(auth.retry).toHaveBeenCalledOnce();
    expect(auth.login).not.toHaveBeenCalled();
    expect(auth.loginApple).not.toHaveBeenCalled();
    if (reason !== 'storage') {
      auth.state.retryAt = Date.now() + 60_000;
      if (reason === 'browser')
        expect(NativeAuthSurface().props.heading).toContain('잠시 후 다시 시도');
      expect(
        nodes(NativeAuthSurface()).find((n) => n.type === NativeAppleLoginAction).props.disabled,
      ).toBe(true);
    }
    delete auth.state.retryAction;
    auth.provider = 'apple';
    root = NativeAuthSurface();
    expect(nodes(root).some((n) => n.type === NativeAppleLoginAction)).toBe(false);
  },
);

it.each(['ticket-terminal', 'signup-terminal'])(
  'keeps Apple %s restart on the official control',
  (reason) => {
    vi.clearAllMocks();
    auth.provider = 'apple';
    auth.state = { phase: 'terminal-error', reason };
    nodes(NativeAuthSurface({ presentationGeneration: 21 }))
      .find((n) => n.type === NativeAppleLoginAction)
      .props.onPress();
    expect(auth.loginApple).toHaveBeenCalledExactlyOnceWith('me', 21);
    expect(auth.login).not.toHaveBeenCalled();
  },
);

it('shows Apple complete deletion-pending without changing the ambient provider', () => {
  auth.provider = 'kakao';
  auth.state = { phase: 'deletion-pending', provider: 'apple' };
  const copy = nodes(NativeAuthSurface())
    .map((n) => n.props.description ?? '')
    .join('');
  expect(copy).toContain('Apple 설정');
  expect(copy).not.toContain('카카오');
  expect(auth.provider).toBe('kakao');
});

it('does not claim successful account deletion when only Apple local cleanup is confirmed', () => {
  auth.provider = 'apple';
  auth.state = { phase: 'anonymous', notice: 'apple-withdrawal-result-unknown' };
  const copy = nodes(NativeAuthSurface()).find((n) => n.type === NativeLoginAction).props.hint;
  expect(copy).toContain('최종 결과를 확인하지 못했습니다');
  expect(copy).toContain('Apple 설정');
  expect(copy).not.toContain('계정과 세션은 삭제');
});

it('announces withdrawal Back as returning to account management and only cancels confirmation', () => {
  auth.state = { phase: 'withdrawal-confirmation' };
  const close = vi.fn();
  const root = NativeAuthSurface({ onClose: close });
  const header = nodes(root).find((n) => n.props.title === '계정 탈퇴 확인');
  const back = header.props.leading;
  expect(back.props.accessibilityLabel).toBe('계정 관리로 돌아가기');
  back.props.onPress();
  expect(auth.cancelWithdrawalConfirmation).toHaveBeenCalledOnce();
  expect(close).not.toHaveBeenCalled();
});

it('routes account Back through native navigation and closes only after an accepted pop', () => {
  auth.state = { phase: 'authenticated' };
  effects.callbacks = [];
  const close = vi.fn(),
    requestBack = vi.fn();
  let policy: import('../../components/layout/page-navigation').PageBackPolicy | undefined;
  const root = NativeAuthSurface({
    onClose: close,
    navigation: {
      requestBack,
      setPolicy: (next) => {
        policy = next;
        return () => undefined;
      },
    },
  });
  effects.callbacks.forEach((effect) => effect());
  expect(policy?.disabled).toBe(false);
  const header = nodes(root).find((n) => n.props.title === '계정 관리');
  header.props.leading.props.onPress();
  expect(requestBack).toHaveBeenCalledOnce();
  expect(close).not.toHaveBeenCalled();
  policy!.onBack();
  expect(close).toHaveBeenCalledOnce();
});

it.each([true, false])(
  'withdrawal swipe cancels only confirmation when the owner accepts=%s',
  (accepted) => {
    auth.state = { phase: 'withdrawal-confirmation' };
    auth.cancelWithdrawalConfirmation.mockReset().mockReturnValue(accepted);
    effects.callbacks = [];
    const close = vi.fn(),
      nativeCancel = vi.fn(),
      nativeAccept = vi.fn();
    let policy: import('../../components/layout/page-navigation').PageBackPolicy | undefined;
    NativeAuthSurface({
      onClose: close,
      navigation: {
        requestBack: vi.fn(),
        setPolicy: (next) => {
          policy = next;
          return () => undefined;
        },
      },
    });
    effects.callbacks.forEach((effect) => effect());
    expect(policy).toMatchObject({ guarded: true, disabled: false });
    expect(auth.cancelWithdrawalConfirmation).not.toHaveBeenCalled();
    policy!.confirmBack!(nativeAccept, nativeCancel);
    expect(auth.cancelWithdrawalConfirmation).toHaveBeenCalledOnce();
    expect(nativeCancel).toHaveBeenCalledOnce();
    expect(nativeAccept).not.toHaveBeenCalled();
    expect(close).not.toHaveBeenCalled();
  },
);

it.each(['logging-out', 'preparing-withdrawal', 'withdrawing'])(
  'locks native Back during %s',
  (phase) => {
    auth.state = { phase };
    effects.callbacks = [];
    let policy: import('../../components/layout/page-navigation').PageBackPolicy | undefined;
    NativeAuthSurface({
      closeDisabled: true,
      onClose: vi.fn(),
      navigation: {
        requestBack: vi.fn(),
        setPolicy: (next) => {
          policy = next;
          return () => undefined;
        },
      },
    });
    effects.callbacks.forEach((effect) => effect());
    expect(policy?.disabled).toBe(true);
  },
);

it.each([
  { phase: 'anonymous', notice: 'none' },
  { phase: 'opening-browser' },
  { phase: 'waiting-for-link' },
  { phase: 'exchanging-ticket' },
  { phase: 'signup-policy-required', canComplete: true, policy: {} },
  { phase: 'retryable-error', reason: 'browser', retryAt: null },
  { phase: 'retryable-error', reason: 'link', retryAt: null },
])('excludes login/signup without a Back header: $phase $reason', (state) => {
  auth.state = state;
  effects.callbacks = [];
  let policy: import('../../components/layout/page-navigation').PageBackPolicy | undefined;
  const root = NativeAuthSurface({
    onClose: vi.fn(),
    navigation: {
      requestBack: vi.fn(),
      setPolicy: (next) => {
        policy = next;
        return () => undefined;
      },
    },
  });
  effects.callbacks.forEach((effect) => effect());
  expect([NativeLoginScreen, NativeSignupScreen, NativeAuthLanding]).toContain(root.type);
  expect(policy?.disabled).toBe(true);
});


it('SDK progress exposes a 44dp cancel action bound to this attempt and cleanup owner', () => {
  effects.callbacks.length = 0;
  auth.state = { phase: 'opening-browser', kakaoAttempt: 71 };
  const root = NativeAuthSurface({ presentationGeneration: 15 });
  const cancel = nodes(root).find(n => n.type === NativeAuthAction && n.props.label === '로그인 취소');
  expect(cancel).toBeDefined();
  cancel.props.onPress();
  expect(auth.cancelKakaoLogin).toHaveBeenCalledWith(71);
  const cleanups = effects.callbacks.map(effect => effect()).filter(fn => typeof fn === 'function') as Array<() => void>;
  cleanups.forEach(fn => fn());
  expect(auth.cancelKakaoLogin).toHaveBeenLastCalledWith(71);
});

it.each(['kakao-capability', 'kakao-busy'])('offers explicit browser login for %s', reason => {
  auth.state = { phase: 'retryable-error', reason, canRetry: true, retryAt: null };
  const root = NativeAuthSurface({ presentationGeneration: 31 });
  const button = nodes(root).find(n => n.props.label === '브라우저로 로그인');
  expect(button).toBeDefined();
  button.props.onPress();
  expect(auth.loginBrowser).toHaveBeenCalledWith('me', 31);
});

it('unknown completion explains fresh login without offering automatic browser fallback', () => {
  auth.state = { phase: 'retryable-error', reason: 'kakao-result-unknown', canRetry: true, retryAt: null };
  const root = NativeAuthSurface();
  expect(root.props.description).toContain('새로 시작');
  expect(nodes(root).some(n => n.props.label === '브라우저로 로그인')).toBe(false);
});
