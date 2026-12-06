import { useEffect, useState } from 'react';
import { parseRetentionPushData, type RetentionDestination } from '@pinpop/shared/retention-notification';

function record(value: unknown): Record<string, unknown> | null {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) return null;
  const prototype: unknown = Object.getPrototypeOf(value);
  return prototype === Object.prototype || prototype === null ? value as Record<string, unknown> : null;
}

/** Expo iOS exposes the complete APNs userInfo in the push trigger. */
export function parseNativeRetentionPush(value: unknown) {
  const envelope = record(value);
  if (!envelope || Reflect.ownKeys(envelope).length !== 3) return null;
  const aps = record(envelope.aps);
  if (!aps || Reflect.ownKeys(aps).length !== 1) return null;
  const alert = record(aps.alert);
  if (!alert || Reflect.ownKeys(alert).length !== 2 ||
    typeof alert.title !== 'string' || typeof alert.body !== 'string') return null;
  return parseRetentionPushData({ family: envelope.family, locator: envelope.locator });
}

interface TapOptions {
  readonly enabled: boolean;
  readonly session: 'restoring' | 'owned' | 'none';
  readonly ready: boolean;
  readonly owner: number;
  readonly binding: string;
  readonly resolve: (owner: number, locator: string, signal: AbortSignal) => Promise<RetentionDestination | null>;
  readonly onDestination: (destination: RetentionDestination, isCurrent: () => boolean) => void;
}

interface Tap {
  readonly locator: string;
  owner: number | null;
}

/** Holds only the newest in-memory tap until its original session is ready. */
export class RetentionNotificationTaps {
  private options: TapOptions | null = null;
  private pending: Tap | null = null;
  private latest: Tap | null = null;
  private active: AbortController | null = null;
  private presentedOwner: number | null = null;
  private readonly seen = new Set<string>();

  update(options: TapOptions): void {
    const previous = this.options;
    this.options = options;
    if (!options.enabled || options.session === 'none') this.presentedOwner = null;
    else if (options.session === 'owned') this.presentedOwner = options.owner;
    else if (this.presentedOwner !== options.owner) this.presentedOwner = null;
    if (!options.enabled || options.session === 'none' ||
      (this.latest?.owner != null && this.latest.owner !== options.owner)) {
      this.discard();
      return;
    }
    if (previous && (previous.binding !== options.binding || previous.owner !== options.owner ||
      previous.ready !== options.ready || previous.session !== options.session)) {
      this.cancel();
    }
    if (this.pending?.owner === null && options.session === 'owned') this.pending.owner = options.owner;
    this.resolvePending();
  }

  consume = (identifier: string, payload: unknown): void => {
    const options = this.options;
    if (!options?.enabled || this.seen.has(identifier)) return;
    const push = parseNativeRetentionPush(payload);
    if (push === null) return;
    this.seen.add(identifier);
    if (this.seen.size > 32) this.seen.delete(this.seen.values().next().value!);
    if (options.session === 'none') return;
    this.discard();
    const tap = { locator: push.locator, owner: this.presentedOwner };
    this.pending = tap;
    this.latest = tap;
    this.resolvePending();
  };

  stop(): void {
    this.options = null;
    this.presentedOwner = null;
    this.discard();
  }

  private cancel(): void {
    this.active?.abort();
    this.active = null;
  }

  private discard(): void {
    this.cancel();
    this.pending = null;
    this.latest = null;
  }

  private resolvePending(): void {
    const options = this.options;
    const tap = this.pending;
    if (!options?.enabled || !options.ready || options.session !== 'owned' ||
      tap === null || tap.owner !== options.owner || this.active !== null) return;

    const controller = new AbortController();
    this.active = controller;
    const isCurrent = () => {
      const current = this.options;
      return !controller.signal.aborted && this.latest === tap && current?.enabled === true &&
        current.ready && current.session === 'owned' &&
        current.owner === options.owner && current.binding === options.binding;
    };
    void (async () => {
      try {
        const destination = await options.resolve(options.owner, tap.locator, controller.signal);
        if (!isCurrent()) return;
        this.pending = null;
        if (destination !== null) this.options?.onDestination(destination, isCurrent);
      } catch {
        if (isCurrent()) this.pending = null;
      } finally {
        if (this.active === controller) this.active = null;
      }
    })();
  }
}

export function useRetentionNotificationTaps(controller: RetentionNotificationTaps, options: TapOptions) {
  const [rendered] = useState(() => ({ current: options }));
  rendered.current = options;
  useEffect(() => {
    controller.update({
      ...options,
      onDestination: (destination, isCurrent) => {
        const ownsRenderedRoute = () => {
          const current = rendered.current;
          return isCurrent() && current.enabled && current.ready && current.session === 'owned' &&
            current.owner === options.owner && current.binding === options.binding;
        };
        if (ownsRenderedRoute()) rendered.current.onDestination(destination, ownsRenderedRoute);
      },
    });
  }, [controller, options, rendered]);
  useEffect(() => () => controller.stop(), [controller]);
  return options.enabled ? controller.consume : undefined;
}
