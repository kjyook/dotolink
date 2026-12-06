import { readFileSync } from 'node:fs';

import { describe, expect, it } from 'vitest';

const root = new URL('../../../', import.meta.url);
const read = (path: string): string => readFileSync(new URL(path, root), 'utf8');

describe('Native auth source boundaries', () => {
  it('uses the approved SecureStore accessibility and only a non-secret AsyncStorage marker', () => {
    const platform = read('src/features/auth/auth-platform.ts');
    const vault = read('src/features/auth/auth-vault.ts');
    expect(platform).toContain('SecureStore.WHEN_UNLOCKED_THIS_DEVICE_ONLY');
    expect(platform).toContain('requireAuthentication: false');
    expect(platform).toContain('AsyncStorage.getItem(key)');
    expect(platform).toContain('AsyncStorage.setItem(key, value)');
    expect(vault).toContain("NATIVE_AUTH_INSTALL_MARKER_KEY = 'pinpop.auth.install.v1'");
    expect(vault).toContain("NATIVE_AUTH_INSTALL_MARKER_VALUE = '1'");
    expect(platform).not.toMatch(/AsyncStorage\.(?:multiSet|mergeItem)/);
  });

  it('has no credential logging, analytics, custom scheme or embedded WebView path', () => {
    const sources = [
      'src/features/auth/auth-api.ts',
      'src/features/auth/auth-provider.tsx',
      'src/features/auth/auth-runtime.ts',
      'src/features/auth/auth-surface.tsx',
      'src/features/auth/auth-url.ts',
      'src/features/auth/auth-vault.ts',
    ]
      .map(read)
      .join('\n');
    expect(sources).not.toMatch(
      /console\.|logger\.|analytics|sendBeacon|crashReporter|WebView|pinpop:\/\//,
    );
    expect(sources).not.toMatch(
      /location\.(?:search|hash)|document\.cookie|credentials:\s*['"]include/,
    );
  });

  it('registers cold/warm verified links and synchronous principal invalidation at app root', () => {
    const provider = read('src/features/auth/auth-provider.tsx');
    const app = read('App.tsx');
    expect(provider).toContain("Linking.addEventListener?.('url'");
    expect(provider).toContain('Linking.getInitialURL()');
    expect(provider).toContain("if (nextState !== 'active')");
    expect(provider).toContain('setSavedPlaceLibraryRuntimeActive(false)');
    expect(provider).toContain('runtime?.invalidatePrincipalBindings()');
    expect(provider).toContain('await runtime.boot()');
    expect(provider).toContain('setSavedPlaceLibraryRuntimeActive(true)');
    expect(provider).toContain(
      'savedPlaceForegroundAttemptGeneration === bootForegroundAttemptGeneration',
    );
    expect(provider).toContain('else if (initializationFailed)');
    expect(provider).toContain(
      "import { AppState, Linking, Platform, type AppStateStatus } from 'react-native';",
    );
    expect(provider).not.toContain("await import('react-native')");
    expect(provider).toContain('projectNativeSavedPlaceLibraryAuthMode(');
    expect(provider).toContain('savedPlaceLibraryRuntimeActive,');
    expect(app).toContain('<NativeAuthProvider onReturnTarget={returnFromAuth}>');
    expect(app).toContain('<NativeAuthSurface');
    expect(app.match(/<NativeAuthProvider/g) ?? []).toHaveLength(1);
    expect(app.match(/<NativeAuthSurface/g) ?? []).toHaveLength(1);
  });

  it('keeps the detail Bearer requester solely constructed by Auth and exposes token-free ports', () => {
    const appEntry = read('index.ts');
    const platform = read('src/features/auth/auth-platform.ts');
    const provider = read('src/features/auth/auth-provider.tsx');
    const runtime = read('src/features/auth/auth-runtime.ts');
    const index = read('src/features/auth/index.ts');
    const requester = read('src/features/auth/saved-place-card-detail-request.ts');
    const feature = [
      'src/features/saved-place-card-detail/saved-place-card-detail-controller.ts',
      'src/features/saved-place-card-detail/saved-place-card-detail-feature.tsx',
      'src/features/saved-place-card-detail/saved-place-card-detail-screen.tsx',
      'src/features/saved-place-card-detail/index.ts',
    ]
      .map(read)
      .join('\n');

    expect(platform).toContain('new AuthenticatedNativeSavedPlaceCardDetailRequester({');
    expect(platform).toContain('savedPlaceDetailRequester:');
    expect(platform).toContain("import { fetch as expoFetch } from 'expo/fetch';");
    expect(platform).toContain('globalThis.fetch !== expoFetch');
    expect(platform).toContain('throw new NativeAuthConfigViolation()');
    expect(platform.indexOf('globalThis.fetch !== expoFetch')).toBeLessThan(
      platform.indexOf('new NativeAuthRuntime'),
    );
    expect(platform).toContain('fetch: globalThis.fetch');
    expect(appEntry).toContain("import { registerRootComponent } from 'expo';");
    expect(appEntry).not.toContain('EXPO_PUBLIC_USE_RN_FETCH');
    expect(runtime).toContain('this.dependencies.savedPlaceDetailRequester.request(');
    expect(provider).toContain('readonly requestSavedPlaceCardDetail:');
    expect(provider).toContain('runtime.requestSavedPlaceCardDetail(');
    expect(provider).toContain(
      'runtime.requestSavedPlaceCardDetail(path, expectedCanonicalCardId, signal, owner)',
    );
    expect(requester).toContain('Authorization: authorization(accessToken)');
    expect(requester).toContain("cache: 'no-store'");
    expect(requester).toContain("redirect: 'error'");
    expect(requester).toContain("credentials: 'omit'");
    expect(index).not.toContain('NativeSavedPlaceForegroundLease');
    expect(runtime).toContain('private readonly savedPlaceForegroundLeases = new WeakMap');
    expect(runtime).toContain('Object.freeze(Object.create(null))');
    expect(feature).not.toMatch(
      /process\.env|EXPO_PUBLIC|globalThis\.fetch|Authorization|accessToken|ownerId|NativeSavedPlaceForegroundLease/,
    );
    expect(feature).toContain("BackHandler.addEventListener('hardwareBackPress'");
    expect(feature).toContain('cleanupMarker.owner === requestOwnerRef.current');
    expect(feature).toContain('controller.back();\n      return true;');
    expect(feature).toContain('<ContentImage');
    const image = readFileSync(new URL('../../components/ui/content-image.tsx', import.meta.url), 'utf8');
    expect(image).toContain('source={{ uri }}');
    expect(image).not.toMatch(/headers|Bearer|accessToken/);
    expect(feature).not.toMatch(/source=\{\{[^}]*headers|Image[^>]*(?:cache|download|file:)/s);
  });

  it('keeps presentation generation in the app-local public/provider/runtime boundary only', () => {
    const index = read('src/features/auth/index.ts');
    const provider = read('src/features/auth/auth-provider.tsx');
    const runtime = read('src/features/auth/auth-runtime.ts');
    const surface = read('src/features/auth/auth-surface.tsx');
    const forbiddenPersistenceAndWireSources = [
      'src/features/auth/auth-api.ts',
      'src/features/auth/auth-config.ts',
      'src/features/auth/auth-platform.ts',
      'src/features/auth/auth-url.ts',
      'src/features/auth/auth-vault.ts',
    ]
      .map(read)
      .join('\n');

    expect(index).toContain('NativeAuthPresentationGeneration');
    expect(index).toContain('NativeAuthReturnEvent');
    expect(runtime).toContain('export type NativeAuthPresentationGeneration = number;');
    expect(runtime).toContain('presentationGeneration: NativeAuthPresentationGeneration | null;');
    expect(provider).toContain('runtime.startLogin(returnTarget, presentationGeneration)');
    expect(surface).toContain("auth.login('me', presentationGeneration)");
    expect(forbiddenPersistenceAndWireSources).not.toMatch(
      /presentationGeneration|NativeAuthReturnEvent/,
    );
  });

  it('keeps withdrawal cancellation token-independent and local to the Native runtime', () => {
    const provider = read('src/features/auth/auth-provider.tsx');
    const runtime = read('src/features/auth/auth-runtime.ts');
    const surface = read('src/features/auth/auth-surface.tsx');
    expect(provider).toContain('readonly cancelWithdrawalConfirmation: () => boolean;');
    expect(provider).toContain('runtimeRef.current?.cancelWithdrawalConfirmation() ?? false');
    expect(runtime).toContain('cancelWithdrawalConfirmation(): boolean');
    expect(runtime).toContain('this.publicationEpoch += 1;');
    expect(surface).toContain('label="탈퇴 취소"');
    expect(surface).toContain('auth.cancelWithdrawalConfirmation()');
    expect(runtime).not.toMatch(/cancelWithdrawalConfirmation\([^)]*(?:token|confirmation)/);
  });

  it('keeps consent unchecked, exposes distinct recovery copy and preserves 44px controls', () => {
    const provider = read('src/features/auth/auth-provider.tsx');
    const runtime = read('src/features/auth/auth-runtime.ts');
    const surface = read('src/features/auth/auth-surface.tsx');
    expect(surface).toContain('useState(false)');
    expect(surface).toContain('minHeight: 44');
    expect(surface).toContain('accessibilityRole="checkbox"');
    const login = read('src/features/auth/native-login-screen.tsx');
    expect(login).toContain('카카오톡 또는 브라우저');
    expect(login).toContain('약관을 확인해 주세요');
    expect(surface).toContain('<NativeSignupScreen');
    expect(login).toContain('accessibilityRole="checkbox"');
    expect(surface).toContain('계정 삭제 처리 중');
    expect(surface).toContain('이 기기의 도토링크 로그인 세션을 종료하고 있습니다.');
    expect(surface).toContain('모든 기기의 도토링크 로그인 세션을 종료하고 있습니다.');
    expect(surface).toContain('로그인 정보를 불러올 수 없어요');
    expect(surface).toContain('이전 로그인이 남아 있어요');
    expect(surface).toContain('if (auth.residualRecovery !== null)');
    expect(surface).toContain('로그인을 마무리하지 못했어요');
    expect(surface).toContain('로그인 정보 정리가 필요해요');
    expect(surface).toContain('auth.retryResidualCleanup()');
    expect(surface).toContain('auth.clearLocalSession()');
    expect(surface).toContain('auth.state.canRetry ?');
    expect(surface).toContain('disabled={retryBlocked}');
    expect(surface).toContain('retryAt - current + 1');
    expect(runtime).toContain('canRetry: retry !== null');
    expect(runtime).toContain('this.dependencies.now() < this.state.retryAt');
    expect(runtime).toContain('this.residualCleanupLedger.values().next().value');
    expect(runtime).toContain('ownerAccessToken: binding.accessToken');
    expect(runtime).toContain(
      'this.openTrustedPolicyUrl(url, returnState, binding, operationEpoch)',
    );
    expect(provider).toContain('readonly residualRecovery: NativeAuthResidualRecovery | null');
    expect(provider).toContain('runtime.getResidualSnapshot()');
    expect(provider).toContain('runtime.retryResidualCleanup()');
  });
});
