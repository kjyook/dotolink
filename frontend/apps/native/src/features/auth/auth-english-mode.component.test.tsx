vi.mock('expo-image', () => ({ Image: 'Image' }));
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const runtime = vi.hoisted(() => ({ effects: [] as Array<() => unknown>, announce: vi.fn() }));
const auth = vi.hoisted(() => ({
  state: { phase: 'anonymous', notice: 'none' } as Record<string, unknown>,
  residualRecovery: null,
  principalBindingEpoch: 1,
  provider: 'kakao',
  appleAvailable: true,
  login: vi.fn(),
  loginApple: vi.fn(),
  loginBrowser: vi.fn(),
  cancelKakaoLogin: vi.fn(),
  retry: vi.fn(),
  completeSignup: vi.fn(),
  cancelSignup: vi.fn(),
  cancelWithdrawalConfirmation: vi.fn(() => true),
  openPolicy: vi.fn(),
}));
vi.mock('expo-apple-authentication', () => ({
  AppleAuthenticationButton: 'AppleAuthenticationButton',
  AppleAuthenticationButtonType: { CONTINUE: 2 },
  AppleAuthenticationButtonStyle: { BLACK: 2 },
}));
vi.mock('./auth-provider', () => ({ useNativeAuth: () => auth }));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useEffect: (effect: () => unknown) => {
    runtime.effects.push(effect);
  },
  useRef: (value: unknown) => ({ current: value }),
  useState: (value: unknown) => [typeof value === 'function' ? (value as () => unknown)() : value, () => undefined],
}));
vi.mock('react-native', () => {
  class AnimatedValue {
    interpolate() {
      return 0;
    }
    setValue() {}
  }
  const animation = { start: () => undefined, stop: () => undefined, reset: () => undefined };
  return {
    AccessibilityInfo: {
      announceForAccessibility: runtime.announce,
      setAccessibilityFocus: () => undefined,
      addEventListener: () => ({ remove: () => undefined }),
      isReduceMotionEnabled: async () => true,
    },
    Animated: {
      Value: AnimatedValue,
      View: 'AnimatedView',
      Image: 'AnimatedImage',
      timing: () => animation,
      sequence: () => animation,
      parallel: () => animation,
      delay: () => animation,
      loop: () => animation,
    },
    AppState: { currentState: 'active', addEventListener: () => ({ remove: () => undefined }) },
    Easing: { out: () => () => 0, in: () => () => 0, inOut: () => () => 0, cubic: () => 0, quad: () => 0, linear: () => 0 },
    Image: 'Image',
    InteractionManager: { runAfterInteractions: () => ({ cancel: () => undefined }) },
    Platform: { OS: 'ios' },
    Pressable: 'Pressable',
    ScrollView: 'ScrollView',
    StyleSheet: {
      absoluteFill: {},
      create: (styles: unknown) => styles,
      flatten: (style: unknown) => (Array.isArray(style) ? Object.assign({}, ...style.filter(Boolean)) : style),
    },
    Text: 'NativeText',
    View: 'View',
    findNodeHandle: () => 1,
    useWindowDimensions: () => ({ width: 390, height: 844, fontScale: 1 }),
  };
});
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 44, bottom: 34, left: 0, right: 0 }),
}));
vi.mock('../../components/ui', async () => ({
  Text: (await import('../../components/ui/text')).Text,
  Button: (await import('../../components/ui/button')).Button,
  Surface: 'Surface',
}));
vi.mock('../../components/ui/checkbox-mark', () => ({ CheckboxMark: 'CheckboxMark' }));
vi.mock('../../components/ui/dp-icon', () => ({ DpIcon: 'DpIcon' }));
vi.mock('../../components/layout/page-navigation', () => ({ usePageBack: () => () => undefined }));
// 로그인 화면의 벡터는 렌더 중에 `react-native-svg`를 직접 불러온다.
const localRequire = require('node:module').createRequire(import.meta.url);
localRequire.cache[localRequire.resolve('react-native-svg')] = { exports: { SvgXml: 'SvgXml' } };

import {
  displayedStrings,
  expandTree,
  installEnglishMode,
  koreanStrings,
  restoreKoreanMode,
} from '../../app/english-mode.test-support';
import { containsHangul } from '../../components/ui/localization';
import NativeAppleLoginButton from './apple-login-button';
import { NativeAuthSurface } from './auth-surface';
import { englishCopy } from './copy.en';

const policy = {
  termsVersion: '2026-08-01',
  privacyVersion: '2026-08-01',
  termsPath: '/legal/terms/2026-08-01',
  privacyPath: '/legal/privacy/2026-08-01',
  terms: 'https://example.test/legal/terms/2026-08-01',
  privacy: 'https://example.test/legal/privacy/2026-08-01',
};

function surface(state: Record<string, unknown>, provider: 'kakao' | 'apple' = 'kakao') {
  auth.state = state;
  auth.provider = provider;
  runtime.effects = [];
  const tree = expandTree(NativeAuthSurface({ presentationGeneration: 1, onClose: () => undefined }));
  runtime.effects.splice(0).forEach((effect) => effect());
  return tree;
}

beforeEach(() => {
  vi.clearAllMocks();
  auth.appleAvailable = true;
});
afterEach(() => restoreKoreanMode());

describe('login in English mode', () => {
  it.each<[string, Record<string, unknown>, readonly string[]]>([
    [
      'the login screen',
      { phase: 'anonymous', notice: 'none' },
      [
        'Dotolink login',
        'Collect places you find\non social media with Dotolink',
        'We fill in details from the post\nand what you need for your visit.',
        'Start with Kakao',
        'New here? You can sign up right after logging in. Kakao verification continues in KakaoTalk or your browser.',
        // 로그인 화면의 예시 카드
        'Terrace cafe',
        'Share a post link',
      ],
    ],
    [
      'a cancelled login',
      { phase: 'anonymous', notice: 'cancelled' },
      ['Kakao login was cancelled. Kakao verification continues in KakaoTalk or your browser.'],
    ],
    ['the Kakao handoff', { phase: 'opening-browser', kakaoAttempt: 1 }, ['Opening Kakao', 'Cancel login']],
    ['finishing login', { phase: 'exchanging-ticket' }, ['Finishing login']],
    [
      'the sign-up consent',
      { phase: 'signup-policy-required', policy, provider: 'kakao' },
      [
        'Review the terms\nbefore you start',
        'Kakao verification is complete.\nReview the terms to use the service.',
        'I agree to the Terms of Service and Privacy Policy.',
        'View Terms of Service',
        'View Privacy Policy',
        'Agree and continue',
        'Cancel sign-up',
      ],
    ],
    [
      'a retryable error',
      { phase: 'retryable-error', reason: 'network', canRetry: true, retryAt: null },
      ["Couldn't check login status", 'Check your connection and try again.', 'Try again'],
    ],
    [
      'an unavailable account',
      { phase: 'terminal-error', reason: 'account-unavailable' },
      ["Can't log in with this account", 'Check your account status.'],
    ],
    [
      'account management',
      { phase: 'authenticated' },
      [
        'Your account, kept safe',
        'Kakao account',
        'Logged in with Kakao',
        'Log out on this device',
        'Log out on all devices',
        'Logging out keeps your account.\nLog in again to use the service.',
        'Review account deletion',
        'Kakao login and account',
      ],
    ],
    [
      'the account deletion check',
      { phase: 'withdrawal-confirmation' },
      ['Before you go,\nplease check once more', 'Your account and login sessions will be deleted', 'Delete account', 'Cancel deletion', 'Back to account'],
    ],
    ['logging out', { phase: 'logging-out', scope: 'all' }, ['Logging out', 'Ending Dotolink login sessions on all devices.']],
  ])('shows %s without Korean', (_name, state, expected) => {
    installEnglishMode([englishCopy]);
    const tree = surface(state);

    expect(koreanStrings(tree)).toEqual([]);
    expect(displayedStrings(tree)).toEqual(expect.arrayContaining([...expected]));
  });

  it('names an Apple account in English', () => {
    installEnglishMode([englishCopy]);
    const shown = displayedStrings(surface({ phase: 'authenticated' }, 'apple'));

    expect(shown).toEqual(expect.arrayContaining(['Apple account', 'Logged in with Apple', 'Apple login and account']));
  });

  it('labels the Apple button in English', () => {
    installEnglishMode([englishCopy]);
    const tree = expandTree(NativeAppleLoginButton({ disabled: false, onPress: () => undefined }));

    expect(koreanStrings(tree)).toEqual([]);
    expect(displayedStrings(tree)).toEqual(
      expect.arrayContaining(['Continue with Apple', 'After Apple verification, you sign up for or log in to Dotolink.']),
    );
  });

  it('announces login progress in the display language', () => {
    surface({ phase: 'opening-browser', kakaoAttempt: 1 });
    expect(runtime.announce).toHaveBeenCalledWith('카카오 인증을 진행합니다.');

    runtime.announce.mockClear();
    installEnglishMode([englishCopy]);
    surface({ phase: 'opening-browser', kakaoAttempt: 1 });
    surface({ phase: 'anonymous', notice: 'signed-out' });
    surface({ phase: 'retryable-error', reason: 'network', canRetry: true, retryAt: null });
    const messages = runtime.announce.mock.calls.map(([message]) => String(message));

    expect(messages).toEqual(
      expect.arrayContaining(['Continuing with Kakao verification.', 'Logged out.', "Couldn't finish logging in. Please try again."]),
    );
    expect(messages.filter(containsHangul)).toEqual([]);
  });
});
