import { createSupportIdempotencyKey } from '@pinpop/shared/support';
import type { AuthenticatedAccount, AuthProblem } from '@pinpop/shared/auth';
import { projectAuthProblemAction } from '@pinpop/shared/auth';
import { AuthApiFailure } from './auth-api';
import { COMMUNICATION_DEADLINE_MS, WebCommunicationTransport } from './communication-request';
import type {
  CommunicationOwner,
  PrivateCommunicationRequest,
  WebCommunicationResult,
} from './communication-contract';

export interface CommunicationAuthorityDependencies {
  epoch(): number | null;
  generation(): number;
  allowed(): boolean;
  csrf(): string;
  me(): Promise<AuthenticatedAccount>;
  refresh(): Promise<AuthenticatedAccount>;
  rebind(): Promise<void>;
  publish(account: AuthenticatedAccount): void;
  project(problem: AuthProblem): void;
  fetch: typeof fetch;
  origin(): string;
  now(): number;
  randomUuid(): string;
}
type Binding = Readonly<{ owner: CommunicationOwner; epoch: number; csrf: string }>;

/**
 * A communication lineage is client memory, not a server identity assertion.
 * Unsafe requests pin its CSRF header; private GET continuity is conservatively
 * checked before and after awaits and cannot prove an unseen cookie ABA.
 */
export class WebCommunicationAuthority {
  private binding: Binding | null = null;
  private preparation: Promise<CommunicationOwner | null> | null = null;
  private serial = 0;
  private readonly cleanups = new Map<object, () => void>();
  private readonly transport: WebCommunicationTransport;

  constructor(private readonly dependencies: CommunicationAuthorityDependencies) {
    this.transport = new WebCommunicationTransport({
      fetch: dependencies.fetch,
      origin: dependencies.origin,
      binding: (owner) =>
        this.dependencies.allowed() && this.checkOwner(owner) ? { csrf: this.binding!.csrf } : null,
      recover: (owner, signal) => this.recover(owner, signal),
      projectAuth: (owner, problem) => {
        if (this.checkOwner(owner)) dependencies.project(problem);
      },
    });
  }
  private matches(binding: Binding): boolean {
    try {
      return (
        this.dependencies.epoch() === binding.epoch && this.dependencies.csrf() === binding.csrf
      );
    } catch {
      return false;
    }
  }
  // Render-pure: no minting, cleanup, notification or React state updates.
  currentOwner = (): CommunicationOwner | null =>
    this.binding !== null && this.matches(this.binding) ? this.binding.owner : null;

  checkOwner = (owner: CommunicationOwner): boolean => {
    if (this.binding?.owner === owner && this.matches(this.binding)) return true;
    if (this.binding !== null && !this.matches(this.binding)) this.invalidate();
    return false;
  };
  registerCleanup = (owner: object, cleanup: () => void) => {
    this.cleanups.set(owner, cleanup);
    return () => {
      if (this.cleanups.get(owner) === cleanup) this.cleanups.delete(owner);
    };
  };

  invalidate = () => {
    this.binding = null;
    this.serial++;
    this.preparation = null;
    for (const cleanup of [...this.cleanups.values()]) {
      try {
        cleanup();
      } catch {
        /* Every reservoir must get its cleanup. */
      }
    }
  };
  prepare = (): Promise<CommunicationOwner | null> => {
    const existing = this.currentOwner();
    if (existing !== null) return Promise.resolve(existing);
    if (this.preparation !== null) return this.preparation;
    if (this.binding !== null) this.invalidate();
    const epoch = this.dependencies.epoch();
    if (epoch === null || !this.dependencies.allowed()) return Promise.resolve(null);
    const generation = this.dependencies.generation();
    const serial = this.serial;
    let finished = false;
    let timeout: ReturnType<typeof setTimeout>;
    const active = () =>
      !finished &&
      serial === this.serial &&
      this.dependencies.allowed() &&
      this.dependencies.epoch() === epoch &&
      this.dependencies.generation() === generation;
    const run = async (): Promise<CommunicationOwner | null> => {
      let csrf: string;
      try {
        csrf = this.dependencies.csrf();
      } catch {
        // No private draft is admitted before this one bounded initial rebind.
        try {
          await this.dependencies.rebind();
        } catch {
          return null;
        }
        if (!active()) return null;
        try {
          csrf = this.dependencies.csrf();
        } catch {
          return null;
        }
      }
      const same = () => {
        if (!active()) return false;
        try {
          return this.dependencies.csrf() === csrf;
        } catch {
          return false;
        }
      };
      let account: AuthenticatedAccount;
      try {
        try {
          account = await this.dependencies.me();
        } catch (failure) {
          if (!same()) return null;
          if (
            !(failure instanceof AuthApiFailure) ||
            failure.problem === null ||
            failure.problem.status !== 401 ||
            projectAuthProblemAction(failure.problem.code, 'web').next !== 'refresh-once'
          )
            throw failure;
          await this.dependencies.refresh();
          if (!same()) return null;
          account = await this.dependencies.me();
        }
        if (!same()) return null;
        this.dependencies.publish(account);
        if (account.policyAcceptanceRequired) return null;
        const owner = Object.freeze({}) as CommunicationOwner;
        this.binding = Object.freeze({ owner, epoch, csrf });
        return owner;
      } catch (failure) {
        if (same() && failure instanceof AuthApiFailure && failure.problem !== null)
          this.dependencies.project(failure.problem);
        return null;
      }
    };
    const timedOut = new Promise<null>((resolve) => {
      timeout = setTimeout(() => {
        finished = true;
        resolve(null);
      }, COMMUNICATION_DEADLINE_MS);
    });
    const operation = Promise.race([run().catch(() => null), timedOut]).finally(() => {
      finished = true;
      clearTimeout(timeout);
      if (this.preparation === operation) this.preparation = null;
    });
    this.preparation = operation;
    return operation;
  };
  private async recover(owner: CommunicationOwner, signal: AbortSignal): Promise<boolean> {
    const generation = this.dependencies.generation();
    const active = () =>
      !signal.aborted &&
      this.dependencies.allowed() &&
      this.dependencies.generation() === generation &&
      this.checkOwner(owner);
    if (!active()) return false;
    try {
      const account = await this.dependencies.refresh();
      if (!active()) return false;
      this.dependencies.publish(account);
      if (account.policyAcceptanceRequired) {
        this.invalidate();
        return false;
      }
      return true;
    } catch (failure) {
      if (active() && failure instanceof AuthApiFailure && failure.problem !== null)
        this.dependencies.project(failure.problem);
      return false;
    }
  }
  createKey = async (owner: CommunicationOwner): Promise<string> => {
    if (!this.dependencies.allowed() || !this.checkOwner(owner))
      throw new Error('Communication owner is closed');
    return createSupportIdempotencyKey(this.dependencies.now(), this.dependencies.randomUuid());
  };
  request = (
    request: PrivateCommunicationRequest,
    signal: AbortSignal,
    owner: CommunicationOwner,
  ): Promise<WebCommunicationResult> => this.transport.request(request, signal, owner);
}
