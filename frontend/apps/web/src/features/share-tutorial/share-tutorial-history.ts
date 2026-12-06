export const SHARE_TUTORIAL_HISTORY_MARKER = '__dotolinkShareTutorial';

type PopStateListener = () => void;

export interface ShareTutorialHistoryEnvironment {
  readonly currentState: () => unknown;
  readonly currentUrl: () => string;
  readonly pushState: (state: Record<string, unknown>, url: string) => void;
  readonly back: () => void;
  readonly addPopStateListener: (listener: PopStateListener, once: boolean) => void;
  readonly removePopStateListener: (listener: PopStateListener) => void;
  readonly bodyOverflow: () => string;
  readonly setBodyOverflow: (value: string) => void;
  readonly defer: (work: () => void) => void;
}

function stateRecord(value: unknown): Record<string, unknown> {
  return value !== null && typeof value === 'object'
    ? { ...(value as Record<string, unknown>) }
    : {};
}

function createOwnershipToken(): string {
  return typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function'
    ? crypto.randomUUID()
    : `${Date.now()}-${Math.random()}`;
}

/** Owns one same-URL history entry across React effect replay and real unmount. */
export class ShareTutorialHistoryAuthority {
  private activation = 0;
  private owned = false;
  private originalBodyOverflow: string | null = null;
  private readonly ownershipToken: string;

  constructor(
    private readonly environment: ShareTutorialHistoryEnvironment,
    ownershipToken = createOwnershipToken(),
  ) {
    this.ownershipToken = ownershipToken;
  }

  private ownsState(value: unknown): boolean {
    return stateRecord(value)[SHARE_TUTORIAL_HISTORY_MARKER] === this.ownershipToken;
  }

  activate(onExit: () => void): () => void {
    const activation = ++this.activation;
    this.originalBodyOverflow ??= this.environment.bodyOverflow();
    if (!this.owned || !this.ownsState(this.environment.currentState())) {
      this.environment.pushState(
        {
          ...stateRecord(this.environment.currentState()),
          [SHARE_TUTORIAL_HISTORY_MARKER]: this.ownershipToken,
        },
        this.environment.currentUrl(),
      );
    }
    this.owned = true;
    this.environment.setBodyOverflow('hidden');

    const onPopState = () => {
      if (!this.owned) return;
      this.owned = false;
      onExit();
    };
    this.environment.addPopStateListener(onPopState, false);

    let disposed = false;
    return () => {
      if (disposed) return;
      disposed = true;
      this.environment.removePopStateListener(onPopState);
      this.environment.defer(() => {
        // React StrictMode runs setup -> cleanup -> setup with the same authority.
        // The successor setup retains the one owned entry and original body style.
        if (this.activation !== activation) return;
        const originalBodyOverflow = this.originalBodyOverflow;
        this.originalBodyOverflow = null;
        if (originalBodyOverflow !== null) {
          this.environment.setBodyOverflow(originalBodyOverflow);
        }
        if (this.owned && this.ownsState(this.environment.currentState())) {
          this.owned = false;
          this.environment.back();
          return;
        }
        this.owned = false;
      });
    };
  }

  requestExit(onExit: () => void): void {
    if (this.owned && this.ownsState(this.environment.currentState())) {
      this.owned = false;
      this.environment.addPopStateListener(onExit, true);
      this.environment.back();
      return;
    }
    onExit();
  }
}

export function createBrowserShareTutorialHistoryAuthority(): ShareTutorialHistoryAuthority {
  return new ShareTutorialHistoryAuthority({
    currentState: () => window.history.state,
    currentUrl: () => window.location.href,
    pushState: (state, url) => window.history.pushState(state, '', url),
    back: () => window.history.back(),
    addPopStateListener: (listener, once) =>
      window.addEventListener('popstate', listener, { once }),
    removePopStateListener: (listener) => window.removeEventListener('popstate', listener),
    bodyOverflow: () => document.body.style.overflow,
    setBodyOverflow: (value) => {
      document.body.style.overflow = value;
    },
    defer: (work) => queueMicrotask(work),
  });
}
