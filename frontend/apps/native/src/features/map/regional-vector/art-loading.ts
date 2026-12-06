import type { NativeAssetSourceResolver } from '../native-user-approved-theme-assets';
import {
  type ArtHistory,
  type ArtPage,
  type ArtStatus,
  type ArtView,
  artSelectionKey,
  selectArtPages,
  selectArtLod,
  resolveArtPage,
  preflightArt,
} from './art-pack';

/** One batch; a newer viewport replaces demand, not the in-flight batch.
 * History contains bounded manifest IDs only, never decoded images or coordinates.
 */
export function createArtLoader(options: {
  history: ArtHistory;
  resolve: NativeAssetSourceResolver;
  measure: Parameters<typeof preflightArt>[0]['measure'];
  pages: (pages: readonly ArtPage[]) => void;
  status: (status: ArtStatus) => void;
}) {
  let retired = false;
  let view: ArtView | undefined;
  let displayed: readonly ArtPage[] = [];
  let awaitingCommit: readonly ArtPage[] | null = null;
  let pending: { cancel: () => void } | null = null;
  let lastStatus: ArtStatus | undefined;
  const status = (next: ArtStatus) => {
    if (lastStatus !== next) {
      lastStatus = next;
      options.status(next);
    }
  };
  const publish = (pages: readonly ArtPage[]) => {
    if (artSelectionKey(pages) === artSelectionKey(displayed)) return;
    awaitingCommit = pages;
    options.pages(pages);
  };
  const drain = () => {
    if (retired || pending || awaitingCommit) return;
    if (selectArtLod(view) === 'off') {
      publish([]);
      status('off');
      return;
    }
    // A retired Image.getSize still owns native preparation memory. Even a
    // fully cached selection must wait; its union with that probe may not fit.
    if (options.history.probe.id !== null) {
      publish([]);
      status(
        options.history.probe.timedOut || options.history.failed.has(options.history.probe.id)
          ? 'fallback'
          : 'preparing',
      );
      return;
    }
    // Charge the displayed set until React commits its replacement. If both
    // sets do not fit, use a coarse parent first, then upgrade after commit.
    const selected = selectArtPages(view, options.history.failed, displayed);
    if (!selected.length) {
      publish([]);
      status(
        displayed.length && selectArtPages(view, options.history.failed).length
          ? 'preparing'
          : 'fallback',
      );
      return;
    }
    if (artSelectionKey(selected) === artSelectionKey(displayed)) {
      const desired = selectArtPages(view, options.history.failed);
      if (artSelectionKey(desired) !== artSelectionKey(displayed)) {
        // A coarse set can otherwise retain itself forever: its textures block
        // the detailed replacement, and equal selection stops the loader.
        // Release to already mounted overview pages, then upgrade after commit.
        publish(displayed.filter((page) => page.role === 'overview'));
        status('preparing');
        return;
      }
      status('mounted');
      return;
    }
    const pages: ArtPage[] = [];
    for (const entry of selected) {
      const resolved = resolveArtPage(entry, options.resolve);
      if (!resolved) {
        options.history.failed.add(entry.id);
        drain();
        return;
      }
      pages.push(resolved);
    }
    const unchecked = pages.filter((p) => !options.history.ready.has(p.id));
    if (!unchecked.length) {
      publish(pages);
      status('mounted');
      return;
    }
    status('preparing');
    const job = { cancel: () => {} };
    pending = job;
    const cancel = preflightArt({
      pages: unchecked,
      measure: (uri, success, failure) => {
        const probe = options.history.probe;
        const id = unchecked.find((p) => p.uri === uri)!.id;
        probe.id = id;
        probe.timedOut = false;
        let settled = false;
        // The native operation cannot be cancelled. Its deadline outlives a
        // retired batch so a replacement loader cannot silently wait forever.
        // Timeout exposes failure but never releases the charged native slot.
        const timeout = setTimeout(() => {
          probe.timedOut = true;
          options.history.failed.add(id);
          for (const listener of [...probe.listeners]) listener();
        }, 3000);
        const settle = (done: () => void) => {
          if (settled) return;
          settled = true;
          clearTimeout(timeout);
          probe.id = null;
          probe.timedOut = false;
          done();
          // done may start the next serial measurement. Each listener checks
          // the occupied slot before starting any new batch.
          for (const listener of [...probe.listeners]) listener();
        };
        try {
          options.measure(
            uri,
            (w, h) => settle(() => success(w, h)),
            () => settle(failure),
          );
        } catch {
          settle(failure);
        }
      },
      ready: () => {
        if (retired || pending !== job) return;
        for (const page of unchecked) options.history.ready.add(page.id);
        pending = null;
        drain(); // Re-read the latest demand; do not publish a stale viewport.
      },
      fail: (ids) => {
        if (retired || pending !== job) return;
        for (const id of ids) options.history.failed.add(id);
        pending = null;
        drain(); // One lower LOD or geometry, never a retry of the failed page.
      },
    });
    job.cancel = cancel;
    if (pending !== job) cancel();
  };
  options.history.probe.listeners.add(drain);
  return {
    update(next?: ArtView) {
      if (retired) return;
      view = next;
      if (selectArtLod(view) === 'off') {
        pending?.cancel();
        pending = null;
        // An intermediate commit may still arrive. It cannot restore pages.
        const hadQueued = awaitingCommit !== null;
        awaitingCommit = null;
        if (hadQueued || displayed.length) {
          awaitingCommit = [];
          options.pages([]);
        }
        status('off');
      } else drain();
    },
    commit(pages: readonly ArtPage[]) {
      if (retired) return;
      if (awaitingCommit && artSelectionKey(pages) === artSelectionKey(awaitingCommit)) {
        displayed = pages;
        awaitingCommit = null;
        drain();
      }
    },
    dispose() {
      retired = true;
      options.history.probe.listeners.delete(drain);
      pending?.cancel();
      pending = null;
      awaitingCommit = null;
      displayed = [];
      view = undefined;
    },
  };
}
