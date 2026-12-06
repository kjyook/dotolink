export const DEV_VALIDATION_SURFACES = ['MAP', 'URL_PREVIEW'] as const;

export type DevValidationSurface = (typeof DEV_VALIDATION_SURFACES)[number];

/**
 * Validation 화면은 positive development proof와 exact allowlist가 모두 있을 때만 엽니다.
 * 값이 없거나 잘못됐거나 release임을 확인할 수 없는 환경은 제품 홈으로 fail closed합니다.
 */
export function selectDevValidationSurface(
  rawSurface: string | undefined,
  isDevelopment: boolean,
): DevValidationSurface | null {
  if (!isDevelopment) {
    return null;
  }

  return rawSurface === 'MAP' || rawSurface === 'URL_PREVIEW' ? rawSurface : null;
}

export function readDevValidationSurface(): DevValidationSurface | null {
  return selectDevValidationSurface(
    process.env.EXPO_PUBLIC_PINPOP_DEV_VALIDATION_SURFACE,
    (globalThis as { __DEV__?: boolean }).__DEV__ === true,
  );
}
