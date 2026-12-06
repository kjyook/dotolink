import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';

// Structural contract checks complement the TypeScript port tests; these do not
// claim to execute UIKit or verify pixels, OS gestures or notification settings.
const swift = readFileSync(new URL('../../../modules/pinpop-share-ingestion/ios/PinPopOnboardingShareModule.swift', import.meta.url), 'utf8');
it('restricts native sharing to the public demonstration URL and request-scoped dismissal', () => {
  expect(swift.match(/URL\(string: "https:\/\/[^"\n]+"\)/g)).toEqual([
    'URL(string: "https://dev.dotolink.example")',
  ]);
  expect(swift).toContain('guard self.activeShare?.id == requestID else { return }');
  expect(swift).toContain('UIApplication.openNotificationSettingsURLString');
  expect(swift).not.toMatch(/prefs:|App-Prefs:/);
});
it('propagates activity errors while preserving cancellation and single settlement', () => {
  expect(swift).toMatch(/completionWithItemsHandler = \{ \[weak self\] _, _, _, error in[\s\S]*?self\.activityError = error/);
  expect(swift).toMatch(/guard !finished else \{ return \}\s+finished = true/);
  expect(swift).toMatch(/if activityError != nil \{\s+promise\.reject\("ERR_ONBOARDING_SHARE", "Share activity failed"\)\s+\} else \{\s+promise\.resolve\(nil\)/);
  expect(swift).toContain('onFinish(id)');
});
it('uses one measured notification detent and the system grabber without intermediate stops', () => {
  const notification = swift.slice(swift.indexOf('private final class OnboardingSheetConfigurationView'), swift.indexOf('private final class OnboardingShareSession'));
  expect(notification).toContain('sheet.detents = [.custom(identifier: guide)');
  expect(notification).not.toMatch(/\.medium\(|\.large\(/);
  expect(notification).toContain('height - bottom');
  expect(notification).toContain('sheet.prefersGrabberVisible = true');
  expect(notification).toContain('sheet.prefersScrollingExpandsWhenScrolledToEdge = false');
  expect(notification).toContain('controller.isModalInPresentation = true');
});
