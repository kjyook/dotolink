import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { mountReact } from '../app-launch/react-mount.test-support';
import type { NativeAuthState, NativeAuthResidualRecovery } from './auth-runtime';
import { createNativeStyleInteropProbe } from '../../components/ui/native-style-interop.test-helper';

const auth = vi.hoisted(() => ({
  state: { phase: 'bootstrapping' } as NativeAuthState,
  residualRecovery: null as NativeAuthResidualRecovery | null,
  principalBindingEpoch: 1,
  provider: 'kakao',
  appleAvailable: false,
  retry: vi.fn(),
  retryResidualCleanup: vi.fn(),
  clearLocalSession: vi.fn(),
  cancelLoginRecovery: vi.fn(),
  login: vi.fn(),
  loginApple: vi.fn(),
}));
vi.mock('./auth-provider', () => ({ useNativeAuth: () => auth }));
vi.mock('react-native', () => ({
  View: 'View',
  Image: 'Image',
  Text: 'Text',
  ScrollView: 'ScrollView',
  Pressable: 'Pressable',
  ActivityIndicator: 'ActivityIndicator',
  StyleSheet: { create: (styles: unknown) => styles },
  useWindowDimensions: () => ({ width: 402, height: 874 }),
  Platform: { OS: 'ios' },
  AccessibilityInfo: { announceForAccessibility: vi.fn(), setAccessibilityFocus: vi.fn() },
  findNodeHandle: () => null,
  InteractionManager: { runAfterInteractions: () => ({ cancel() {} }) },
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 44, bottom: 34, left: 0, right: 0 }),
}));
vi.mock('../../components/ui', () => ({ Text: 'Text', Button: 'Button', Surface: 'Surface' }));
vi.mock('../../components/layout/feature-header', () => ({ FeatureHeader: 'FeatureHeader' }));
vi.mock('../../components/ui/dp-icon', () => ({ DpIcon: 'Icon' }));
vi.mock('./native-login-screen', () => ({
  NativeLoginScreen: 'LoginGuidance',
  NativeLoginAction: 'LoginAction',
  NativeAppleLoginAction: 'AppleAction',
  NativeSignupScreen: 'Signup',
}));
vi.mock('./account-content', () => ({
  AccountControls: 'AccountControls',
  AccountIntroduction: 'AccountIntroduction',
  WithdrawalIntroduction: 'WithdrawalIntroduction',
}));

import { NativeAuthSurface } from './auth-surface';
import { NativeAuthAction } from './native-auth-landing';

let host: ReturnType<typeof mountReact>;
const buttons = () => host.all().filter((node) => node.type === 'Pressable');
const labels = () => buttons().map((node) => node.props.accessibilityLabel);
function press(label: string) {
  const button = buttons().find((node) => node.props.accessibilityLabel === label);
  expect(button, label).toBeDefined();
  if (!button!.props.disabled) host.flush(() => (button!.props.onPress as () => void)());
}
function render(props: Parameters<typeof NativeAuthSurface>[0] = { closeDisabled: true }) {
  host.render(<NativeAuthSurface {...props} />);
}
beforeEach(() => {
  vi.clearAllMocks();
  host = mountReact();
  auth.state = { phase: 'bootstrapping' };
  auth.residualRecovery = null;
  auth.provider = 'kakao';
});
afterEach(() => {
  host.unmount();
  vi.useRealTimers();
});

describe('native auth landing recovery', () => {
  it.each(['bootstrapping', 'refreshing', 'confirming-session'] as const)(
    'shows only the brand and native progress status while %s',
    (phase) => {
      auth.state = { phase };
      render();
      expect(host.all().filter((node) => node.type === 'ActivityIndicator')).toHaveLength(1);
      expect(
        host
          .all()
          .some(
            (node) =>
              node.props.accessibilityLabel === '로그인 상태 확인 중' &&
              (node.props.accessibilityState as { busy: boolean }).busy,
          ),
      ).toBe(true);
      expect(host.all().some((node) => node.type === 'FeatureHeader')).toBe(false);
      expect(buttons()).toHaveLength(0);
      expect(auth.retry).not.toHaveBeenCalled();
    },
  );

  it('keeps retry-after disabled until the deadline with a real hook rerender', () => {
    vi.useFakeTimers();
    auth.state = {
      phase: 'retryable-error',
      reason: 'refresh',
      canRetry: true,
      retryAt: Date.now() + 1_000,
    };
    render();
    press('잠시 후 재시도');
    expect(auth.retry).not.toHaveBeenCalled();
    host.flush(() => vi.advanceTimersByTime(1_001));
    expect(labels()).toEqual(['닫기', '다시 시도']);
    press('다시 시도');
    expect(auth.retry).toHaveBeenCalledOnce();
    expect(auth.login).not.toHaveBeenCalled();
  });

  it.each([
    [false, true, ['닫기', '다시 시도']],
    [true, true, ['로그인 정보 삭제', '다시 시도']],
    [true, false, ['닫기', '로그인 정보 삭제']],
  ] as const)(
    'keeps storage capabilities explicit (clear=%s, retry=%s)',
    (canClearLocal, canRetry, actions) => {
      auth.state = { phase: 'storage-unavailable', canClearLocal, canRetry };
      render();
      expect(labels()).toEqual(actions);
      expect(host.all().some((node) => node.type === 'FeatureHeader')).toBe(false);
      expect(host.all().some((node) => node.type === 'ActivityIndicator')).toBe(false);
      if (canRetry) press('다시 시도');
      expect(auth.clearLocalSession).not.toHaveBeenCalled();
      if (canClearLocal) {
        press('로그인 정보 삭제');
        expect(auth.clearLocalSession).toHaveBeenCalledOnce();
      }
    },
  );

  it('closes a cold error as presentation only, keeping login behind the unresolved recovery', () => {
    auth.state = { phase: 'storage-unavailable', canClearLocal: true, canRetry: false };
    const state = auth.state;
    const close = vi.fn();
    render({ closeDisabled: true, onClose: close });
    press('닫기');
    expect(host.all().some((node) => node.type === 'LoginGuidance')).toBe(true);
    expect(
      host.all().some((node) => node.type === 'LoginAction' || node.type === 'AppleAction'),
    ).toBe(false);
    expect(auth.state).toBe(state);
    expect(close).not.toHaveBeenCalled();
    expect(auth.login).not.toHaveBeenCalled();
    expect(auth.clearLocalSession).not.toHaveBeenCalled();
    press('로그인 상태 확인');
    expect(labels()).toEqual(['닫기', '로그인 정보 삭제']);
    press('닫기');
    auth.state = { phase: 'storage-unavailable', canClearLocal: false, canRetry: true };
    render();
    expect(labels()).toEqual(['닫기', '다시 시도']);
  });

  it('actually retries the dismissed recoverable login state instead of only reopening its error', () => {
    auth.state = {phase: 'retryable-error', reason: 'refresh', canRetry: true, retryAt: null};
    render({closeDisabled: true});
    press('닫기');
    press('로그인 상태 확인');
    expect(auth.retry).toHaveBeenCalledOnce();
    expect(auth.clearLocalSession).not.toHaveBeenCalled();
  });

  it('closes a warm error through the existing page Back owner', () => {
    auth.state = { phase: 'retryable-error', reason: 'refresh', canRetry: true, retryAt: null };
    const close = vi.fn(),
      requestBack = vi.fn();
    let policy: import('../../components/layout/page-navigation').PageBackPolicy | undefined;
    render({
      onClose: close,
      navigation: {
        requestBack,
        setPolicy: (next) => {
          policy = next;
          return () => undefined;
        },
      },
    });
    press('닫기');
    expect(requestBack).toHaveBeenCalledOnce();
    expect(close).not.toHaveBeenCalled();
    policy!.onBack();
    expect(close).toHaveBeenCalledOnce();
    expect(auth.clearLocalSession).not.toHaveBeenCalled();
  });

  it.each(['residual-session-warning', 'residual-storage-cleanup'] as const)(
    'keeps %s ahead of authenticated content and invokes only selected cleanup',
    (phase) => {
      auth.state = { phase: 'authenticated', policyAcceptanceRequired: false };
      auth.residualRecovery = { phase, canRetryCleanup: true };
      render();
      expect(labels()).toEqual(['로그인 정보 삭제', '정리 재시도']);
      expect(host.all().some((node) => node.type === 'AccountControls')).toBe(false);
      press('정리 재시도');
      expect(auth.retryResidualCleanup).toHaveBeenCalledOnce();
      expect(auth.clearLocalSession).not.toHaveBeenCalled();
      expect(auth.login).not.toHaveBeenCalled();
    },
  );

  it.each(['contract', 'account-unavailable'] as const)(
    'does not invent a retry for terminal %s',
    (reason) => {
      auth.state = { phase: 'terminal-error', reason };
      render();
      expect(labels()).toEqual(['닫기']);
      press('닫기');
      expect(auth.retry).not.toHaveBeenCalled();
      expect(auth.login).not.toHaveBeenCalled();
      expect(auth.clearLocalSession).not.toHaveBeenCalled();
    },
  );

  it('retains recovered login target, generation, and cancellation', () => {
    auth.state = { phase: 'login-recovery', returnTarget: 'archive' };
    render({ presentationGeneration: 7 });
    press('다시 로그인');
    expect(auth.login).toHaveBeenCalledExactlyOnceWith('archive', 7);
    press('로그인 취소');
    expect(auth.cancelLoginRecovery).toHaveBeenCalledOnce();
  });

  it('keeps link recovery on its existing Kakao entry and does not invent an Apple retry', () => {
    auth.provider = 'apple';
    auth.state = { phase: 'retryable-error', reason: 'link', canRetry: false, retryAt: null };
    render({ presentationGeneration: 9 });
    press('다시 로그인');
    expect(auth.login).toHaveBeenCalledExactlyOnceWith('me', 9);
    expect(auth.loginApple).not.toHaveBeenCalled();
    auth.state = { ...auth.state, retryAction: 'apple-login' };
    render();
    expect(labels()).toEqual(['닫기']);
    expect(auth.retry).not.toHaveBeenCalled();
  });

  it('keeps the compact white close button visible and pressable through NativeWind', () => {
    const resolve = createNativeStyleInteropProbe();
    const button = NativeAuthAction({
      label: '닫기',
      variant: 'close',
      minWidth: 80,
      onPress: vi.fn(),
    });
    expect(resolve(button.props).style).toMatchObject({
      backgroundColor: '#FFFFFF',
      borderColor: '#B7ADA0',
      borderWidth: 1,
      minHeight: 44,
      minWidth: 80,
    });
    expect(resolve(button.props, true).style.opacity).toBe(0.75);
  });
});
