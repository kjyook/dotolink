import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
const dimensions = vi.hoisted(() => ({ width: 390, fontScale: 1 }));
vi.mock('react-native', async () => {
  const web = await import('react-native-web');
  const React = await import('react');
  return {
    ...web,
    Platform: { ...web.Platform, OS: 'ios' },
    Text: (props: any) => {
      const style = web.StyleSheet.flatten(props.style) ?? {};
      return React.createElement(web.Text, {
        ...props,
        style: {
          ...style,
          fontSize:
            typeof style.fontSize === 'number' ? style.fontSize * dimensions.fontScale : undefined,
          lineHeight:
            typeof style.lineHeight === 'number'
              ? style.lineHeight * dimensions.fontScale
              : undefined,
        },
      });
    },
    useWindowDimensions: () => ({ ...dimensions, height: 568, scale: 1 }),
    AccessibilityInfo: {
      announceForAccessibility: () => undefined,
      setAccessibilityFocus: () => undefined,
    },
  };
});
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 47, bottom: 34, left: 4, right: 4 }),
}));
vi.mock('../../components/ui', async () => ({
  Text: (await import('../../components/ui/text')).Text,
  Button: (await import('../../components/ui/button')).Button,
  ...(await import('../../components/ui/squirrel-progress')),
}));
const localRequire = require('node:module').createRequire(import.meta.url);
localRequire.cache[localRequire.resolve('../../../assets/branding/dotolink-logo.png')] = {
  exports: 'dotolink-logo.png',
};
localRequire.cache[localRequire.resolve('react-native-svg')] = {
  exports: {
    SvgXml: ({ xml }: any) => createElement('span', { dangerouslySetInnerHTML: { __html: xml } }),
  },
};
import { NativeLoginScreen, NativeLoginAction, NativeSignupScreen } from './native-login-screen';
import NativeAppleLoginButton from './apple-login-button';
import { StyleSheet } from 'react-native-web';
vi.mock('expo-apple-authentication', async () => {
  const web = await import('react-native-web');
  const React = await import('react');
  return {
    AppleAuthenticationButton: (props: any) =>
      React.createElement(
        web.Pressable,
        { ...props, accessibilityRole: 'button' },
        React.createElement(web.Text, {}, 'Apple로 계속하기'),
      ),
    AppleAuthenticationButtonType: { CONTINUE: 2 },
    AppleAuthenticationButtonStyle: { BLACK: 2 },
  };
});
describe('production Apple login layout through Native Web renderer', () => {
  it.each([320, 390].flatMap((width) => [1, 2].map((fontScale) => ({ width, fontScale }))))(
    'retains scrollable login and consent actions at $width dp and font scale $fontScale',
    ({ width, fontScale }) => {
      dimensions.width = width;
      dimensions.fontScale = fontScale;
      const login = renderToStaticMarkup(
        createElement(NativeLoginScreen, {
          headingRef: { current: null },
          children: [
            createElement(NativeLoginAction, {
              key: 'kakao',
              label: '카카오로 시작하기',
              hint: '',
              onPress() {},
            }),
            createElement(NativeAppleLoginButton, { key: 'apple', onPress() {} }),
          ],
        }),
      );
      expect(login).toContain('카카오로 시작하기');
      expect(login).toContain('Apple로 계속하기');
      expect(login).toContain('data-testid="native-login-screen"');
      expect(login).toContain(`font-size:${20 * fontScale}px`);
      expect(StyleSheet.getSheet().textContent).toContain('width:100%');
      const consent = renderToStaticMarkup(
        createElement(NativeSignupScreen, {
          provider: 'apple',
          headingRef: { current: null },
          accepted: false,
          policy: {
            terms: 'https://example.test/terms',
            privacy: 'https://example.test/privacy',
            termsPath: '/terms',
            privacyPath: '/privacy',
            termsVersion: 'v1',
            privacyVersion: 'v1',
          },
          onAccepted() {},
          onOpen() {},
          onSubmit() {},
          onCancel() {},
        }),
      );
      for (const text of [
        'Apple 인증이 완료됐어요.',
        '이용약관 보기',
        '개인정보 처리방침 보기',
        '동의하고 계속',
        '가입 취소',
      ])
        expect(consent).toContain(text);
      expect(consent).toContain('role="checkbox"');
      expect(consent).toContain('aria-disabled="true"');
      expect(consent).toContain(`font-size:${14 * fontScale}px`);
      expect(StyleSheet.getSheet().textContent).toContain('overflow-y:auto');
      expect(StyleSheet.getSheet().textContent).toContain('min-height:56px');
    },
  );
});
