import type { PlaygroundState } from '@pinpop/shared/acorn-playground';

/**
 * Owner reset registry: every piece of private playground state (the Acorn Ten slot, cached
 * results) registers a clearer here; app composition runs them on owner change and logout.
 */
export class PlaygroundResetRegistry {
  private readonly clearers = new Set<() => void | Promise<void>>();
  register(clear: () => void | Promise<void>): () => void {
    this.clearers.add(clear);
    return () => this.clearers.delete(clear);
  }
  async reset(): Promise<void> {
    await Promise.all([...this.clearers].map((clear) => Promise.resolve().then(clear).catch(() => undefined)));
  }
}

/** A hub entry hook may claim the hub entry (for example the weekly celebration screen). */
export type HubEntryHook = (state: PlaygroundState) => boolean;

/** Hub entry hooks run in registration order each time the hub receives fresh state. */
export class HubEntryRegistry {
  private readonly hooks: HubEntryHook[] = [];
  register(hook: HubEntryHook): () => void {
    this.hooks.push(hook);
    return () => {
      const index = this.hooks.indexOf(hook);
      if (index >= 0) this.hooks.splice(index, 1);
    };
  }
  /** Runs hooks until one claims the entry. */
  enter(state: PlaygroundState): void {
    for (const hook of this.hooks) if (hook(state)) return;
  }
}
