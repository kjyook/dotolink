import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';

vi.mock('react-native', () => import('react-native-web'));
vi.mock('../../components/ui', async () => ({
  Text: (await import('../../components/ui/text')).Text,
  Button: (await import('../../components/ui/button')).Button,
}));
import { NativeShareReadinessNotice, shareReadinessNoticeVisible } from './native-share-readiness-notice';
import type { NativeShareGrantRegistrationController } from './use-native-share-grant-registration';

describe('share readiness presentation', () => {
  it.each(['idle', 'ready'] as const)('does not show a notice when %s', status => {
    expect(renderToStaticMarkup(createElement(NativeShareReadinessNotice, {
      registration: { status, canRetry: false, retry: vi.fn() },
    }))).toBe('');
  });

  it('announces preparation without offering a duplicate request', () => {
    const html = renderToStaticMarkup(createElement(NativeShareReadinessNotice, {
      registration: { status: 'preparing', canRetry: false, retry: vi.fn() },
    }));
    expect(html).toContain('공유 기능을 준비하고 있어요');
    expect(html).toContain('aria-live="polite"');
    expect(html).not.toContain('다시 시도');
  });

  it('stays quiet while an already ready grant is checked again', () => {
    const registration: NativeShareGrantRegistrationController = { status: 'preparing', revalidating: true, canRetry: false, retry: vi.fn() };
    expect(shareReadinessNoticeVisible(registration)).toBe(false);
    expect(renderToStaticMarkup(createElement(NativeShareReadinessNotice, { registration }))).toBe('');
    expect(shareReadinessNoticeVisible({ ...registration, revalidating: false })).toBe(true);
    expect(shareReadinessNoticeVisible({ ...registration, status: 'unavailable' })).toBe(true);
  });

  it('only exposes the controller-approved retry action after cooldown', () => {
    const retry = vi.fn();
    const registration: NativeShareGrantRegistrationController = { status: 'unavailable', canRetry: true, retry };
    const html = renderToStaticMarkup(createElement(NativeShareReadinessNotice, { registration }));
    expect(html).toContain('공유 준비를 마치지 못했어요');
    expect(html).toContain('다시 시도');
    const tree = NativeShareReadinessNotice({ registration })!;
    const button = tree.props.children[2];
    button.props.onPress();
    expect(retry).toHaveBeenCalledOnce();
    expect(renderToStaticMarkup(createElement(NativeShareReadinessNotice, {
      registration: { ...registration, canRetry: false },
    }))).not.toContain('다시 시도');
  });

  it('shows the nonsecret support code only while preparation failed', () => {
    const registration: NativeShareGrantRegistrationController = {
      status: 'unavailable', canRetry: false, retry: vi.fn(), diagnosticCode: '409-GGC-PRS',
    };
    const html = renderToStaticMarkup(createElement(NativeShareReadinessNotice, { registration }));
    expect(html).toContain('진단 코드 409-GGC-PRS');
    expect(html).toContain('문의 시 진단 코드를 알려 주세요.');
    expect(html).toContain('aria-label="진단 코드 409-GGC-PRS. 문의 시 진단 코드를 알려 주세요."');
    expect(renderToStaticMarkup(createElement(NativeShareReadinessNotice, {
      registration: { ...registration, status: 'preparing' },
    }))).not.toContain('진단 코드');
    expect(renderToStaticMarkup(createElement(NativeShareReadinessNotice, {
      registration: { ...registration, diagnosticCode: null },
    }))).not.toContain('진단 코드');
  });
});
