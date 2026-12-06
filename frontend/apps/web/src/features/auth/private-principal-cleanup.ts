export type PrivatePrincipalCleanup = () => void;

/**
 * Auth owns the lifetime of private principal state, while app-root
 * composition supplies feature-specific cleanup callbacks without making
 * feature modules import each other.
 */
export class PrivatePrincipalCleanupRegistry {
  private readonly cleanups = new Map<object, PrivatePrincipalCleanup>();

  register(owner: object, cleanup: PrivatePrincipalCleanup): () => void {
    this.cleanups.set(owner, cleanup);
    return () => {
      if (this.cleanups.get(owner) === cleanup) {
        this.cleanups.delete(owner);
      }
    };
  }

  runAll(): void {
    const pending = [...this.cleanups.values()];
    this.cleanups.clear();
    for (const cleanup of pending) {
      try {
        cleanup();
      } catch {
        // Authentication still closes every remaining private boundary.
      }
    }
  }
}
