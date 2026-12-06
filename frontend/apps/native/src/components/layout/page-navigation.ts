import { useEffect, useRef } from 'react';
import type { ComponentType, ReactNode } from 'react';

/** Presentation port. Feature state and leave decisions stay with their owner. */
export interface PageBackPolicy {
  readonly onBack: () => void;
  readonly confirmBack?: (accept: (commit: () => void) => void, cancel: () => void) => void;
  readonly guarded?: boolean;
  readonly disabled?: boolean;
}
export interface PageNavigation {
  readonly requestBack: () => void;
  readonly setPolicy: (policy: PageBackPolicy) => () => void;
  /** Keep a page-owned controller alive until an accepted native pop commits Back. */
  readonly disposeAfterPop?: (dispose: () => void) => void;
}
export interface NativePage {
  /** Local presentation identity only; never a credential or domain payload. */
  readonly id: string;
  readonly render: (navigation?: PageNavigation) => ReactNode;
}
export interface PageStackProps {
  readonly pages: readonly NativePage[];
  readonly active: boolean;
}
export type PageStackComponent = ComponentType<PageStackProps>;

export function usePageBack(navigation: PageNavigation | undefined, policy: PageBackPolicy) {
  const latest = useRef(policy);
  latest.current = policy;
  useEffect(
    () =>
      navigation?.setPolicy({
        onBack: () => latest.current.onBack(),
        confirmBack: (accept, cancel) => latest.current.confirmBack?.(accept, cancel),
        guarded: policy.guarded,
        disabled: policy.disabled,
      }),
    [navigation, policy.guarded, policy.disabled],
  );
  return navigation?.requestBack ?? policy.onBack;
}
