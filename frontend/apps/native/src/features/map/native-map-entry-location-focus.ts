export type NativeMapEntryAdmission = 'pending' | 'enabled' | 'blocked';

export interface NativeMapLocationEntry {
  readonly owner: object & {
    readonly subscribeInvalidation?: (listener: () => void) => () => void;
  };
  readonly epoch: number;
  readonly admission: NativeMapEntryAdmission;
}

interface EntryContext {
  readonly epoch: number;
  readonly principalEpoch?: number;
  readonly admission: NativeMapEntryAdmission;
  readonly active: boolean;
  readonly isCurrent: () => boolean;
}

type StartFocus = (
  requestId: number,
  isCurrent: () => boolean,
  onComplete: (moved: boolean) => void,
) => () => void;

/** Root-entry lifetime, independent of native map objects. No fix or coordinate enters this model. */
export class NativeMapEntryLocationFocus {
  private context: EntryContext | null = null;
  private renderer: { token: object; ready: boolean; start: StartFocus } | null = null;
  private attempted = false;
  private cancelled = false;
  private blockedEpoch = 0;
  private sequence = 0;
  private lease: { id: number; renderer: object } | null = null;
  private stopFocus: (() => void) | null = null;

  readonly setContext = (next: EntryContext): void => {
    const previous = this.context;
    const newEntry = next.epoch > 0 && next.epoch !== previous?.epoch;
    if (newEntry) {
      this.stop();
      this.attempted = false;
      this.cancelled = this.blockedEpoch === next.epoch;
    }
    this.context = next;
    if (
      !next.active ||
      next.admission === 'blocked' ||
      (this.attempted && !next.isCurrent()) ||
      (!newEntry &&
        previous !== null &&
        previous.principalEpoch !== next.principalEpoch &&
        (previous.principalEpoch !== undefined || this.attempted))
    )
      this.cancel();
    this.tryStart();
  };

  readonly attachRenderer = (token: object, start: StartFocus): (() => void) => {
    if (this.renderer?.token !== token && this.lease !== null) this.cancel();
    this.renderer = { token, start, ready: false };
    return () => {
      if (this.renderer?.token !== token) return;
      if (this.lease !== null) this.cancel();
      this.renderer = null;
    };
  };

  readonly rendererReady = (token: object): void => {
    if (this.renderer?.token !== token) return;
    this.renderer.ready = true;
    this.tryStart();
  };

  readonly rendererPreparing = (token: object): void => {
    if (this.renderer?.token !== token) return;
    this.renderer.ready = false;
    if (this.lease !== null) this.cancel();
  };

  readonly rendererFailed = (token: object): void => {
    if (this.renderer?.token !== token) return;
    this.renderer.ready = false;
    this.cancel();
  };

  readonly cancel = (epoch = this.context?.epoch ?? 0): void => {
    if (this.context && epoch > 0 && epoch < this.context.epoch) return;
    if (epoch > 0) this.blockedEpoch = epoch;
    this.cancelled = true;
    this.stop();
  };

  readonly isCurrent = (id: number): boolean =>
    this.lease?.id === id &&
    !this.cancelled &&
    this.context?.active === true &&
    this.context.admission === 'enabled' &&
    this.renderer?.ready === true &&
    this.renderer.token === this.lease.renderer &&
    this.context.isCurrent();

  private stop(): void {
    const stop = this.stopFocus;
    this.stopFocus = null;
    this.lease = null;
    stop?.();
  }

  private tryStart(): void {
    const context = this.context;
    const renderer = this.renderer;
    if (
      context === null ||
      context.epoch <= 0 ||
      !context.active ||
      context.admission !== 'enabled' ||
      !context.isCurrent() ||
      renderer?.ready !== true ||
      this.attempted ||
      this.cancelled
    )
      return;
    this.attempted = true;
    const lease = { id: ++this.sequence, renderer: renderer.token };
    this.lease = lease;
    try {
      const stop = renderer.start(
        lease.id,
        () => this.isCurrent(lease.id),
        () => {
          if (this.lease === lease) this.stop();
        },
      );
      // A synchronous cached fix or callback may already have finished this lease.
      if (this.lease === lease) this.stopFocus = stop;
      else stop();
    } catch {
      this.cancel();
    }
  }
}

const roots = new WeakMap<object, NativeMapEntryLocationFocus>();

/** The opaque owner comes from root composition; same-entry route reconstruction cannot replay. */
export function getNativeMapEntryLocationFocus(
  owner: NativeMapLocationEntry['owner'],
): NativeMapEntryLocationFocus {
  let runtime = roots.get(owner);
  if (!runtime) {
    runtime = new NativeMapEntryLocationFocus();
    roots.set(owner, runtime);
    owner.subscribeInvalidation?.(() => runtime!.cancel());
  }
  return runtime;
}
