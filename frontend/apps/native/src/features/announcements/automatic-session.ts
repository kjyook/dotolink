import { AppState } from 'react-native';
import type { AnnouncementPort } from './model';
import { AutomaticAnnouncementController, type AutomaticAnnouncementContext } from './automatic-controller';
import { AnnouncementConfirmationStore } from './confirmation-store';

let installed: AnnouncementConfirmationStore | null = null;
export function createInstalledAnnouncementConfirmationStore() {
  installed ??= new AnnouncementConfirmationStore({
    getItem: async key => (await import('@react-native-async-storage/async-storage')).default.getItem(key),
    setItem: async (key, value) => (await import('@react-native-async-storage/async-storage')).default.setItem(key, value),
  });
  return installed;
}

/** Root lifetime survives temporary Primary page removal; installation writes survive owners. */
export function createAutomaticAnnouncementSession(store: AnnouncementConfirmationStore) {
  let port: AnnouncementPort | null = null;
  let context: AutomaticAnnouncementContext = { owner: null, entry: null, foreground: false, available: false };
  let lease: object | null = null;
  let lastEntry: string | null = null;
  let rootLease: object | null = null;
  let nativePresentation: string | null = null;
  let acceptedLogin = 0;
  const controller = new AutomaticAnnouncementController(store, {
    request: (request, signal) => port?.request(request, signal)
      ?? Promise.resolve({ kind: 'auth-required' }),
  });
  return {
    store, controller,
    currentContext: () => context,
    acceptLogin(revision: number) {
      if (revision <= acceptedLogin) return;
      acceptedLogin = revision;
      void store.foreground();
    },
    isPresentationBusy: () => nativePresentation !== null,
    presentationShown(identity: string) { nativePresentation = identity; },
    presentationDismissed(identity: string) { if (nativePresentation === identity) nativePresentation = null; },
    update(next: AutomaticAnnouncementContext, requestPort: AnnouncementPort) {
      port = requestPort;
      context = next;
      const identity = next.owner === null || next.entry === null ? null : JSON.stringify([next.owner, next.entry]);
      if (identity !== lastEntry) {
        lastEntry = identity;
        if (identity !== null) void store.foreground();
      }
      controller.update(next);
    },
    attach() {
      const current = {};
      lease = current;
      return () => {
        if (lease !== current) return;
        lease = null;
        port = null;
        context = { ...context, available: false };
        controller.update(context); // Abort immediately, including uncooperative transports.
        queueMicrotask(() => {
          // React effect replay can reattach before this microtask. A real root
          // removal discards its UI but cannot admit a second snapshot this entry.
          if (lease === null) { nativePresentation = null; controller.dismiss(); }
        });
      };
    },
    mountStorage() {
      const current = {};
      rootLease = current;
      void store.initialize();
      const subscription = AppState.addEventListener('change', state => {
        if (state === 'active') void store.foreground();
      });
      return () => {
        subscription.remove();
        if (rootLease !== current) return;
        rootLease = null;
        queueMicrotask(() => { if (rootLease === null) controller.dispose(); });
      };
    },
    dispose() { port = null; lease = null; nativePresentation = null; controller.dispose(); },
  };
}
export type AutomaticAnnouncementSession = ReturnType<typeof createAutomaticAnnouncementSession>;
