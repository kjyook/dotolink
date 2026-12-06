import {
  decideClientRelease,
  parseClientReleasePolicy,
  parseReleaseVersion,
  type ClientReleasePolicy,
  type ClientReleaseDecision,
} from '@pinpop/shared';

export type PolicyDiagnostic =
  | ClientReleaseDecision
  | 'timeout'
  | 'invalid_policy'
  | 'invalid_version'
  | 'stale_revision'
  | 'store_open_failed';
export interface UpdateSnapshot {
  readonly checking: boolean;
  readonly decision: ClientReleaseDecision;
  readonly prompt: ClientReleaseDecision;
  readonly productMounted: boolean;
}
interface Dismissal {
  installedVersion: string;
  recommendedVersion: string;
  dismissedAt: number;
}
export interface UpdatePolicyPorts {
  readonly platform: string;
  readonly installedVersion: string | null;
  readonly request: (signal: AbortSignal) => Promise<ClientReleasePolicy>;
  readonly monotonic: () => number;
  readonly wallClock: () => number;
  readonly storage: { read: () => Promise<string | null>; write: (value: string) => Promise<void> };
  readonly diagnostic?: (code: PolicyDiagnostic) => void;
}
/** Process-memory policy/high-water only. No session, mutation, grant or navigation authority. */
export class UpdatePolicyController {
  private readonly listeners = new Set<() => void>();
  private view: UpdateSnapshot;
  private policy: ClientReleasePolicy | null = null;
  private receivedAt = -Infinity;
  private highWater: ClientReleasePolicy | null = null;
  private lastAttempt = -Infinity;
  private inFlight: Promise<void> | null = null;
  private abort: AbortController | null = null;
  private expiry: ReturnType<typeof setTimeout> | null = null;
  private dismissal: Dismissal | null = null;
  private dismissalReady: Promise<void> = Promise.resolve();
  private foreground = true;
  private started = false;
  private disposed = false;
  private storeReturn = false;
  readonly subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  };
  readonly snapshot = () => this.view;
  readonly blocked = () => this.view.checking || this.view.decision === 'required';

  constructor(private readonly ports: UpdatePolicyPorts) {
    const eligible =
      ports.platform === 'ios' && parseReleaseVersion(ports.installedVersion) !== null;
    this.view = {
      checking: eligible,
      decision: 'allowed',
      prompt: 'allowed',
      productMounted: !eligible,
    };
  }
  start(): void {
    if (this.started || this.disposed) return;
    this.started = true;
    if (this.ports.platform !== 'ios') return;
    if (!parseReleaseVersion(this.ports.installedVersion)) {
      this.ports.diagnostic?.('invalid_version');
      return;
    }
    const readDismissal = this.ports.storage
      .read()
      .then((raw) => {
        if (this.disposed || this.dismissal) return;
        try {
          const d: unknown = JSON.parse(raw ?? 'null');
          if (d && typeof d === 'object' && !Array.isArray(d)) {
            const v = d as Record<string, unknown>;
            if (
              typeof v.installedVersion === 'string' &&
              typeof v.recommendedVersion === 'string' &&
              typeof v.dismissedAt === 'number' &&
              Number.isFinite(v.dismissedAt)
            )
              this.dismissal = v as unknown as Dismissal;
          }
        } catch {
          /* Unreadable storage never suppresses a prompt. */
        }
        this.publish();
      })
      .catch(() => undefined);
    let storageDeadline: ReturnType<typeof setTimeout>;
    this.dismissalReady = Promise.race([
      readDismissal,
      new Promise<void>((resolve) => {
        storageDeadline = setTimeout(resolve, 2000);
      }),
    ]).finally(() => clearTimeout(storageDeadline));
    void this.refresh(true);
  }
  setForeground(active: boolean): void {
    this.foreground = active;
    if (!active) return;
    const bypass = this.storeReturn || (this.view.decision === 'required' && !this.fresh());
    this.storeReturn = false;
    void this.refresh(bypass);
  }
  willOpenStore(): void {
    this.storeReturn = true;
  }
  storeOpenFailed(): void {
    this.ports.diagnostic?.('store_open_failed');
  }
  retry = (): Promise<void> => this.refresh(true);
  dismiss = (): void => {
    if (this.view.decision !== 'recommended' || !this.policy || !this.ports.installedVersion)
      return;
    this.dismissal = {
      installedVersion: this.ports.installedVersion,
      recommendedVersion: this.policy.recommendedVersion,
      dismissedAt: this.ports.wallClock(),
    };
    void this.ports.storage.write(JSON.stringify(this.dismissal)).catch(() => undefined);
    this.publish();
  };
  private fresh(): boolean {
    return this.policy !== null && this.ports.monotonic() - this.receivedAt < 300_000;
  }
  private publish(checking = this.view.checking): void {
    if (this.disposed) return;
    const decision =
      this.policy && this.fresh()
        ? decideClientRelease(this.policy, this.ports.installedVersion)
        : this.inFlight && this.view.decision === 'required'
          ? 'required'
          : 'allowed';
    const age = this.dismissal ? this.ports.wallClock() - this.dismissal.dismissedAt : Infinity;
    const suppressed =
      decision === 'recommended' &&
      this.dismissal?.installedVersion === this.ports.installedVersion &&
      this.dismissal?.recommendedVersion === this.policy?.recommendedVersion &&
      age >= 0 &&
      age < 86_400_000;
    const next: UpdateSnapshot = {
      checking,
      decision,
      prompt: suppressed ? 'allowed' : decision,
      productMounted: this.view.productMounted || (!checking && decision !== 'required'),
    };
    if (JSON.stringify(next) !== JSON.stringify(this.view)) {
      this.view = next;
      this.listeners.forEach((listener) => listener());
    }
  }
  private scheduleExpiry(): void {
    if (this.expiry) clearTimeout(this.expiry);
    this.expiry = null;
    if (this.view.decision !== 'required') return;
    this.expiry = setTimeout(
      () => {
        this.expiry = null;
        // Background expiry is refreshed once on return, without resetting an in-flight deadline.
        if (this.foreground) void this.refresh(true);
      },
      Math.max(0, this.receivedAt + 300_000 - this.ports.monotonic()),
    );
  }
  private refresh(force: boolean): Promise<void> {
    if (
      this.disposed ||
      this.ports.platform !== 'ios' ||
      !parseReleaseVersion(this.ports.installedVersion)
    )
      return Promise.resolve();
    if (this.inFlight) return this.inFlight;
    if (!force && this.ports.monotonic() - this.lastAttempt < 60_000) return Promise.resolve();
    this.lastAttempt = this.ports.monotonic();
    const abort = new AbortController();
    this.abort = abort;
    let deadline: ReturnType<typeof setTimeout>;
    const timeout = new Promise<never>((_, reject) => {
      deadline = setTimeout(() => {
        abort.abort();
        reject(new Error('timeout'));
      }, 2000);
    });
    this.inFlight = Promise.race([
      Promise.resolve().then(() => this.ports.request(abort.signal)),
      timeout,
    ])
      .then(async (raw) => {
        const policy = parseClientReleasePolicy(raw);
        if (!policy) throw new Error('invalid_policy');
        if (
          this.view.checking &&
          decideClientRelease(policy, this.ports.installedVersion) === 'recommended'
        )
          await this.dismissalReady;
        if (this.disposed || abort.signal.aborted) return;
        if (
          this.highWater &&
          (policy.revision < this.highWater.revision ||
            (policy.revision === this.highWater.revision &&
              JSON.stringify(policy) !== JSON.stringify(this.highWater)))
        ) {
          this.ports.diagnostic?.('stale_revision');
          return;
        }
        this.policy = policy;
        this.highWater = policy;
        this.receivedAt = this.ports.monotonic();
        this.ports.diagnostic?.(decideClientRelease(policy, this.ports.installedVersion));
      })
      .catch((error) => {
        if (!this.disposed)
          this.ports.diagnostic?.(
            error instanceof Error && error.message === 'timeout' ? 'timeout' : 'invalid_policy',
          );
      })
      .finally(() => {
        clearTimeout(deadline);
        this.abort = null;
        this.inFlight = null;
        if (this.disposed) return;
        this.publish(false);
        this.scheduleExpiry();
      });
    return this.inFlight;
  }
  dispose(): void {
    this.disposed = true;
    this.abort?.abort();
    if (this.expiry) clearTimeout(this.expiry);
    this.listeners.clear();
  }
}
