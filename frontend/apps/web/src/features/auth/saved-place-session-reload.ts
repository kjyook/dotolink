export interface SavedPlaceSessionReloadDependencies {
  readonly begin: () => boolean;
  readonly finish: () => void;
  readonly currentPrincipalEpoch: () => number;
  readonly principalActive: () => boolean;
  readonly random: () => number;
  readonly reload: () => Promise<boolean>;
  readonly wait: (delayMs: number) => Promise<void>;
}

export type SavedPlaceSessionReloadResult = 'failed' | 'not-started' | 'reloaded';

const MINIMUM_JITTER_MS = 200;
const JITTER_RANGE_MS = 101;

function reloadJitterMs(random: number): number {
  const unit = Number.isFinite(random) && random >= 0 && random < 1 ? random : 0.5;
  return MINIMUM_JITTER_MS + Math.floor(unit * JITTER_RANGE_MS);
}

export class SavedPlaceSessionReloadAuthority {
  private inFlight = false;

  constructor(private readonly dependencies: SavedPlaceSessionReloadDependencies) {}

  async reload(expectedPrincipalEpoch: number): Promise<SavedPlaceSessionReloadResult> {
    if (
      this.inFlight ||
      !Number.isSafeInteger(expectedPrincipalEpoch) ||
      expectedPrincipalEpoch < 0 ||
      !this.dependencies.principalActive() ||
      this.dependencies.currentPrincipalEpoch() !== expectedPrincipalEpoch ||
      !this.dependencies.begin()
    ) {
      return 'not-started';
    }

    this.inFlight = true;
    let reloaded = false;
    try {
      await this.dependencies.wait(reloadJitterMs(this.dependencies.random()));
      if (
        !this.dependencies.principalActive() ||
        this.dependencies.currentPrincipalEpoch() !== expectedPrincipalEpoch
      ) {
        return 'failed';
      }
      reloaded = await this.dependencies.reload();
    } catch {
      reloaded = false;
    } finally {
      this.inFlight = false;
      this.dependencies.finish();
    }
    return reloaded &&
      this.dependencies.principalActive() &&
      this.dependencies.currentPrincipalEpoch() === expectedPrincipalEpoch
      ? 'reloaded'
      : 'failed';
  }
}
