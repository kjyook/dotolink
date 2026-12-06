import type { UpdatePolicyController } from '../features/app-update';
import type { ShareLinkSource } from '../features/share-intent';
// Match only Expo's public entry host; do not couple root composition to feature internals.
function isExpoSharingEntry(url: string | null): url is string {
  if (url === null) return false;
  try {
    return new URL(url).hostname === 'expo-sharing';
  } catch {
    return false;
  }
}

/** Bounded routing deferral, never a queue of product mutations. Existing owners revalidate on release. */
export class UpdateEntryDeferral {
  private readonly pending = new Map<
    'share' | 'auth' | 'auth-ready' | 'notification',
    { expires: number; valid: () => boolean; run: () => void; discard: () => void }
  >();
  constructor(
    private readonly policy: UpdatePolicyController | null,
    private readonly now = Date.now,
  ) {}
  route(
    kind: 'share' | 'auth' | 'auth-ready' | 'notification',
    valid: () => boolean,
    run: () => void,
    discard: () => void = () => {},
  ): void {
    if (!this.policy?.blocked()) {
      if (valid()) run();
      else discard();
      return;
    }
    this.pending.get(kind)?.discard();
    this.pending.set(kind, { expires: this.now() + 15 * 60_000, valid, run, discard });
  }
  flush(): void {
    if (this.policy?.blocked()) return;
    // OAuth return consumes its presentation before the generic session-ready fallback.
    for (const key of ['auth', 'auth-ready', 'share', 'notification'] as const) {
      const item = this.pending.get(key);
      if (!item) continue;
      this.pending.delete(key);
      if (item.expires > this.now() && item.valid()) item.run();
      else item.discard();
    }
  }
  clear(): void {
    for (const item of this.pending.values()) item.discard();
    this.pending.clear();
  }
}

export function deferShareLinks(
  source: ShareLinkSource,
  queue: UpdateEntryDeferral,
  owner: () => string,
): ShareLinkSource {
  return {
    addEventListener: (name, listener) => {
      let active = true;
      const subscription = source.addEventListener(name, (event) => {
        if (!isExpoSharingEntry(event.url)) {
          listener(event);
          return;
        }
        if (event.url.length > 4096) return;
        const captured = owner();
        queue.route(
          'share',
          () => active && owner() === captured,
          () => listener(event),
        );
      });
      return {
        remove: () => {
          active = false;
          subscription.remove();
        },
      };
    },
    getInitialURL: async () => {
      const url = await source.getInitialURL();
      if (!isExpoSharingEntry(url)) return url;
      if (url.length > 4096) return null;
      const captured = owner();
      return new Promise<string | null>((resolve) =>
        queue.route(
          'share',
          () => true,
          () => resolve(owner() === captured ? url : null),
          () => resolve(null),
        ),
      );
    },
  };
}
