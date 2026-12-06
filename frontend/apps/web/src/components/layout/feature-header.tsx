'use client';

import type { ReactNode } from 'react';
import Image from 'next/image';
import { useHeaderTitleRow } from './use-header-title-row';

export function DotoLinkLogo() {
  return (
    <Image
      alt="DotoLink"
      className="h-[27px] w-[80px] object-contain"
      height={27}
      src="/branding/dotolink-logo.png"
      unoptimized
      width={80}
    />
  );
}

export function FeatureHeader({
  leading = null,
  title,
  titleVisuallyHidden = false,
  trailing = null,
}: {
  readonly leading?: ReactNode;
  readonly title: string;
  readonly titleVisuallyHidden?: boolean;
  readonly trailing?: ReactNode;
}) {
  const { headerRef, measurementRef, expanded } = useHeaderTitleRow(112, !titleVisuallyHidden);
  return (
    <header
      ref={headerRef}
      className={`relative flex w-full shrink-0 flex-wrap items-center justify-between px-5 ${expanded ? 'min-h-14 gap-y-2 pt-1.5 pb-3' : 'h-14'}`}
    >
      <span
        ref={measurementRef}
        aria-hidden="true"
        className="pointer-events-none invisible absolute w-max text-[22px] leading-6 font-bold tracking-normal whitespace-nowrap"
      >
        {title}
      </span>
      <div className="relative z-[1] flex min-h-11 min-w-6 items-center justify-start">
        {leading}
      </div>
      <h1
        className={
          titleVisuallyHidden
            ? 'sr-only'
            : `pointer-events-none text-center text-[22px] leading-6 font-bold tracking-normal text-[var(--pp-color-header-content)] ${expanded ? 'order-3 w-full break-words' : 'absolute inset-0 flex items-center justify-center px-[112px]'}`
        }
      >
        <span className={titleVisuallyHidden ? 'truncate' : undefined}>{title}</span>
      </h1>
      <div
        aria-hidden={trailing == null ? 'true' : undefined}
        className="relative z-[1] flex min-h-11 min-w-6 items-center justify-end"
      >
        {trailing}
      </div>
    </header>
  );
}
