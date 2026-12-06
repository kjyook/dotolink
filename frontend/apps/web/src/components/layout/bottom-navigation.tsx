'use client';

import Link from 'next/link';

import {
  PRIMARY_NAVIGATION_ITEMS,
  PRIMARY_NAVIGATION_LABEL,
  type PrimaryNavigationItem,
  isCurrentNavigationItem,
} from './primary-navigation-items';
import { NavigationIcon } from './navigation-icon';

function getNavigationSlotClassName(slot: PrimaryNavigationItem['visualSlot']): string {
  switch (slot) {
    case 1:
      return 'col-start-1';
    case 2:
      return 'col-start-2';
    case 4:
      return 'col-start-4';
    case 5:
      return 'col-start-5';
  }
}

/**
 * PP-121 R24. shell 하단에 고정되는 지도·보관함·실행 큐·내 정보 navigation입니다. 실제
 * link를 사용하고 현재 route 하나에만 `aria-current="page"`를 둡니다. optional extraction
 * action은 destination list 밖의 중앙 세 번째 visual slot에 둡니다.
 */
export function BottomNavigation({
  pathname,
  onExtractionAction,
}: {
  readonly pathname: string;
  readonly onExtractionAction?: () => void;
}) {
  return (
    <nav
      aria-label={PRIMARY_NAVIGATION_LABEL}
      className="fixed inset-x-0 bottom-0 z-10 mx-auto w-full max-w-[480px] border-t border-[var(--pp-color-navigation-border)] bg-[var(--pp-color-navigation-surface)] pb-[env(safe-area-inset-bottom)]"
    >
      <div className="relative min-h-18">
        <ul className="grid min-h-18 grid-cols-5 items-start px-3 pt-2">
          {PRIMARY_NAVIGATION_ITEMS.map((item) => {
            const current = isCurrentNavigationItem(item, pathname);
            const slotClassName = getNavigationSlotClassName(item.visualSlot);
            return (
              <li key={item.href} className={`row-start-1 ${slotClassName}`}>
                <Link
                  href={item.href}
                  aria-current={current ? 'page' : undefined}
                  className={`mx-auto flex h-16 w-full max-w-16 min-w-11 flex-col items-center justify-start gap-1 rounded-[var(--pp-radius-sm)] py-2 text-center text-[11px] leading-4 tracking-[0.055px] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--pp-color-focus-ring)] ${
                    current
                      ? 'text-[var(--pp-color-navigation-selected)]'
                      : 'text-[var(--pp-color-navigation-content)]'
                  }`}
                >
                  <span
                    aria-hidden="true"
                    className={`flex h-7 w-12 shrink-0 items-center justify-center rounded-[var(--pp-radius-full)] ${
                      current ? 'bg-[var(--pp-color-navigation-selected-surface)]' : ''
                    }`}
                  >
                    <NavigationIcon name={item.icon} />
                  </span>
                  <span
                    className={
                      current
                        ? 'text-[var(--pp-color-navigation-selected)]'
                        : 'text-[var(--pp-color-navigation-label)]'
                    }
                  >
                    {item.label}
                  </span>
                </Link>
              </li>
            );
          })}
        </ul>
        {onExtractionAction == null ? null : (
          <button
            aria-label="정보 추출"
            className="absolute top-[-19px] left-1/2 flex h-[72px] w-[72px] -translate-x-1/2 items-center justify-center rounded-[var(--pp-radius-full)] bg-[var(--pp-color-navigation-fab)] text-[var(--pp-color-navigation-on-fab)] shadow-[0_12px_28px_rgba(43,138,122,0.1),0_2px_4px_rgba(74,61,48,0.14)] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--pp-color-focus-ring)]"
            type="button"
            onClick={onExtractionAction}
          >
            <NavigationIcon name="plus" />
          </button>
        )}
      </div>
    </nav>
  );
}
