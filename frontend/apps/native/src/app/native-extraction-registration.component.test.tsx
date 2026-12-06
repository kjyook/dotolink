import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import appSource from '../../App.tsx?raw';

const runtime = vi.hoisted(() => ({
  phase: 'authenticated', active: true, epoch: 7,
  put: vi.fn(), remove: vi.fn(), issue: vi.fn(), notification: vi.fn(), share: vi.fn(),
}));
vi.mock('../features/auth', () => ({ useNativeAuth: () => ({
  state: { phase: runtime.phase }, savedPlaceRuntimeActive: runtime.active, principalBindingEpoch: runtime.epoch,
  putExtractionNotificationDevice: runtime.put, deleteExtractionNotificationDevice: runtime.remove, issueShareIngestionGrant: runtime.issue,
}) }));
vi.mock('../features/extraction-jobs', () => ({
  useNativeNotificationRegistration: (options: unknown) => {
    runtime.notification(options);
    return { status: 'registering', bindingReady: false, storageReady: true, deviceRegistrationId: null };
  },
  useNativeShareGrantRegistration: (options: unknown) => {
    runtime.share(options);
    return { status: 'preparing', canRetry: false, retry: runtime.issue };
  },
}));
import { NativeExtractionRegistration } from './native-extraction-registration';

describe('app-owned extraction registration', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    runtime.phase = 'authenticated'; runtime.active = true; runtime.epoch = 7;
  });

  it.each(['auth', 'tutorial', 'primary'])('owns one registration independent of its %s child', page => {
    renderToStaticMarkup(createElement(NativeExtractionRegistration, {
      children: state => createElement('div', { 'data-status': state.shareRegistration.status }, page),
    }));
    expect(runtime.notification).toHaveBeenCalledOnce();
    expect(runtime.share).toHaveBeenCalledOnce();
    expect(runtime.share).toHaveBeenCalledWith(expect.objectContaining({
      authenticated: true, sessionReady: true, principalEpoch: 7,
      storageReady: true, bindingReady: false, deviceRegistrationId: null,
    }));
    expect(appSource.indexOf('<NativeExtractionRegistration')).toBeLessThan(appSource.indexOf('<NativeAuthEntry'));
    expect(appSource.indexOf('</NativeAuthEntry>')).toBeLessThan(appSource.indexOf('</NativeExtractionRegistration>'));
    expect(appSource.slice(appSource.indexOf('function PrimaryRouteContent'))).not.toContain('useNativeShareGrantRegistration(');
  });

  it('passes confirmed session readiness and destructive phases without manufacturing auth', () => {
    runtime.phase = 'logging-out'; runtime.active = false; runtime.epoch = 8;
    renderToStaticMarkup(createElement(NativeExtractionRegistration, { children: () => null }));
    expect(runtime.share).toHaveBeenCalledWith(expect.objectContaining({
      authenticated: false, clearLocalCredential: true, sessionReady: false, principalEpoch: 8,
    }));
  });

  it('keeps standalone validation/tutorial review free of registration runtimes', () => {
    renderToStaticMarkup(createElement(NativeExtractionRegistration, { enabled: false, children: () => null }));
    expect(runtime.notification).not.toHaveBeenCalled();
    expect(runtime.share).not.toHaveBeenCalled();
  });
});
