'use client';

import { useCallback, useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { createPortal } from 'react-dom';

export function restoreProductSheetFocus(
  previousFocus: Pick<HTMLElement, 'focus' | 'isConnected'> | null,
  restoreRequested: boolean,
): void {
  if (restoreRequested && previousFocus?.isConnected) previousFocus.focus();
}

type SheetLease = Readonly<{
  root: HTMLElement;
  panel: HTMLElement;
  close(): void;
  restore(): boolean;
  blockBackground: boolean;
  previousFocus: HTMLElement | null;
  fallbacks?: readonly { target: HTMLElement | null; restore(): boolean }[];
}>;
const stack: SheetLease[] = [];
const originalBackground = new Map<HTMLElement, { inert: boolean; hidden: string | null }>();
let originalOverflow = '';
let observer: MutationObserver | null = null;
const top = () => stack.at(-1);
function restoreBackground(element: HTMLElement) {
  const original = originalBackground.get(element);
  if (!original) return;
  element.inert = original.inert;
  if (original.hidden === null) element.removeAttribute('aria-hidden');
  else element.setAttribute('aria-hidden', original.hidden);
}
function synchronizeBackground() {
  const active = top();
  if (!active) return;
  const isolated = stack.some((lease) => lease.blockBackground);
  for (const element of document.body.children) {
    if (!(element instanceof HTMLElement)) continue;
    if (!originalBackground.has(element))
      originalBackground.set(element, {
        inert: element.inert,
        hidden: element.getAttribute('aria-hidden'),
      });
    const lowerSheet = stack.some((lease) => lease.root === element);
    if (element === active.root || (!isolated && !lowerSheet)) restoreBackground(element);
    else {
      element.inert = true;
      element.setAttribute('aria-hidden', 'true');
    }
  }
}
function focusPanel(lease: SheetLease) {
  if (lease.panel.isConnected) lease.panel.focus({ preventScroll: true });
}
function onFocus(event: FocusEvent) {
  const active = top();
  if (active && event.target instanceof Node && !active.panel.contains(event.target))
    focusPanel(active);
}
function onKey(event: KeyboardEvent) {
  const active = top();
  if (!active) return;
  if (event.key === 'Escape') {
    event.preventDefault();
    event.stopImmediatePropagation();
    active.close();
    return;
  }
  if (event.key !== 'Tab') return;
  const targets = [
    ...active.panel.querySelectorAll<HTMLElement>(
      'button, a[href], input, textarea, select, [tabindex]',
    ),
  ].filter(
    (target) =>
      target.tabIndex >= 0 &&
      !target.matches(':disabled, [type="hidden"]') &&
      target.closest('[inert], [hidden], [aria-hidden="true"]') === null &&
      target.getClientRects().length > 0,
  );
  const first = targets[0],
    last = targets.at(-1);
  if (!first || !last) {
    event.preventDefault();
    focusPanel(active);
    return;
  }
  if (!targets.includes(document.activeElement as HTMLElement)) {
    event.preventDefault();
    (event.shiftKey ? last : first).focus();
  } else if (event.shiftKey && document.activeElement === first) {
    event.preventDefault();
    last.focus();
  } else if (!event.shiftKey && document.activeElement === last) {
    event.preventDefault();
    first.focus();
  }
}
function acquire(lease: SheetLease) {
  if (stack.length === 0) {
    originalOverflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    document.addEventListener('keydown', onKey, true);
    document.addEventListener('focusin', onFocus, true);
    observer = new MutationObserver(synchronizeBackground);
    observer.observe(document.body, { childList: true });
  }
  const previous = top();
  lease = {
    ...lease,
    fallbacks: previous
      ? [
          { target: previous.previousFocus, restore: previous.restore },
          ...(previous.fallbacks ?? []),
        ]
      : [],
  };
  stack.push(lease);
  synchronizeBackground();
  focusPanel(lease);
  return () => {
    const wasTop = top() === lease;
    const index = stack.indexOf(lease);
    if (index !== -1) stack.splice(index, 1);
    if (stack.length === 0) {
      observer?.disconnect();
      observer = null;
      document.removeEventListener('keydown', onKey, true);
      document.removeEventListener('focusin', onFocus, true);
      document.body.style.overflow = originalOverflow;
      for (const element of originalBackground.keys()) restoreBackground(element);
      originalBackground.clear();
    } else synchronizeBackground();
    if (!wasTop) return;
    const active = top();
    let restore = false;
    try {
      restore = lease.restore();
    } catch {
      /* A disposed owner cannot receive focus. */
    }
    if (active) {
      if (restore && lease.previousFocus?.isConnected && active.panel.contains(lease.previousFocus))
        lease.previousFocus.focus({ preventScroll: true });
      else focusPanel(active);
    } else if (restore) {
      if (lease.previousFocus?.isConnected) restoreProductSheetFocus(lease.previousFocus, true);
      else {
        for (const fallback of lease.fallbacks ?? []) {
          let accepted = false;
          try {
            accepted = fallback.restore();
          } catch {
            /* A disposed lower owner cannot receive focus. */
          }
          if (accepted && fallback.target?.isConnected) {
            restoreProductSheetFocus(fallback.target, true);
            break;
          }
        }
      }
    }
  };
}

/** Bounded product dialog with stacked focus, background and scroll leases. */
export function ProductSheet({
  children,
  blockBackground = false,
  geometry = 'default',
  label,
  onClose,
  restoreFocusWhen = () => true,
  tone = 'white',
}: {
  readonly children: ReactNode;
  readonly blockBackground?: boolean;
  readonly geometry?: 'default' | 'candidate';
  readonly label: string;
  readonly onClose: () => void;
  readonly restoreFocusWhen?: () => boolean;
  readonly tone?: 'white' | 'canvas';
}) {
  const panel = useRef<HTMLDivElement>(null);
  const close = useRef(onClose);
  const shouldRestoreFocus = useRef(restoreFocusWhen);
  const [portalRoot, setPortalRoot] = useState<HTMLDivElement | null>(null);
  useLayoutEffect(() => {
    close.current = onClose;
    shouldRestoreFocus.current = restoreFocusWhen;
  }, [onClose, restoreFocusWhen]);
  const attachHost = useCallback((host: HTMLSpanElement | null) => {
    if (host === null) return;
    const root = document.createElement('div');
    root.dataset.productSheetRoot = 'true';
    document.body.append(root);
    setPortalRoot(root);
    return () => {
      root.remove();
    };
  }, []);
  useEffect(() => {
    if (portalRoot === null || panel.current === null) return;
    return acquire({
      root: portalRoot,
      blockBackground,
      panel: panel.current,
      close: () => close.current(),
      restore: () => shouldRestoreFocus.current(),
      previousFocus: document.activeElement instanceof HTMLElement ? document.activeElement : null,
    });
  }, [blockBackground, portalRoot]);
  const content = (
    <div
      className={`fixed inset-0 z-[100] mx-auto flex w-full max-w-[480px] items-end justify-center ${tone === 'canvas' ? 'bg-[#1e1b18]/36' : 'bg-[rgba(20,26,28,.28)]'}`}
      onClick={(event) => {
        if (
          event.target === event.currentTarget &&
          (portalRoot === null || top()?.root === portalRoot)
        )
          close.current();
      }}
    >
      <div
        aria-label={label}
        aria-modal="true"
        className={`flex w-full max-w-[390px] flex-col overflow-hidden rounded-t-3xl outline-none ${geometry === 'candidate' ? 'max-h-[min(540px,90dvh)] gap-3 px-5 pt-5 pb-[max(20px,env(safe-area-inset-bottom))]' : 'max-h-[90dvh] gap-4 overflow-y-auto p-6 pb-[max(24px,env(safe-area-inset-bottom))]'} ${tone === 'canvas' ? 'bg-[#f7f3ec]' : 'bg-white'}`}
        ref={panel}
        role="dialog"
        tabIndex={-1}
      >
        {children}
      </div>
    </div>
  );
  // Identical server and initial client markup; portal ownership starts after mount.
  return (
    <>
      <span hidden aria-hidden="true" ref={attachHost} />
      {portalRoot === null ? content : createPortal(content, portalRoot)}
    </>
  );
}
