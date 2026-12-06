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
localRequire.cache[localRequire.resolve('react-native-svg')] = {
  exports: {
    SvgXml: ({ xml }: any) => createElement('span', { dangerouslySetInnerHTML: { __html: xml } }),
  },
};
import { ExtractionLoadingScreen } from './extraction-loading-screen';
import { notificationJob } from './extraction-job.test-fixtures';
import { StyleSheet } from 'react-native-web';
describe('production loading through Native Web renderer', () => {
  it.each([320, 390].flatMap((width) => [1, 2].map((fontScale) => ({ width, fontScale }))))(
    'renders all content at $width dp and font scale $fontScale',
    ({ width, fontScale }) => {
      dimensions.width = width;
      dimensions.fontScale = fontScale;
      const markup = renderToStaticMarkup(
        createElement(ExtractionLoadingScreen, {
          state: {
            generation: 1,
            jobId: 'layout',
            job: notificationJob(),
            stage: 'UNKNOWN',
            position: 0.9,
            phase: 'error',
          },
          onClose() {},
          onReload() {},
          onRetry() {},
        }),
      );
      expect(markup).toContain('후보 다시 불러오기');
      expect(markup).toContain('나중에 알림에서 확인하기');
      expect(markup).toContain('aria-label="닫기"');
      expect(markup).toContain('role="button"');
      expect(markup).toContain(`font-size:${30 * fontScale}px`);
      expect(markup).toContain('data-testid="extraction-loading-scroll"');
      expect(markup.match(/data-testid="squirrel-footprint-\d+"/g)).toHaveLength(12);
      expect(markup.match(/<svg\b/g)).toHaveLength(25);
      expect(markup).toContain('<ellipse');
      const css = StyleSheet.getSheet().textContent;
      expect(css).toContain('overflow-y:auto');
      expect(css).toContain('min-height:48px');
    },
  );
});
