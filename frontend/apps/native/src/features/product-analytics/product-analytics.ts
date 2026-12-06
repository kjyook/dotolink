export type ExtractionEntryPoint = 'url_input' | 'incoming_share';
export type ExtractionResultKind = 'ready' | 'partial' | 'no_candidate';
export type SaveOrigin = 'extraction' | 'map_search';

export type ProductEvent =
  | Readonly<{ name: 'app_opened' }>
  | Readonly<{ name: 'extraction_requested'; entryPoint: ExtractionEntryPoint }>
  | Readonly<{ name: 'extraction_result_viewed'; resultKind?: ExtractionResultKind }>
  | Readonly<{ name: 'card_saved'; saveOrigin: SaveOrigin }>
  | Readonly<{ name: 'directions_requested' }>
  | Readonly<{ name: 'visit_recorded' }>;

export interface ProductAnalyticsSdk {
  track(name: ProductEvent['name'], properties: Readonly<Record<string, string | number>>): void;
  flush?(): void;
  connect?(): void;
}

export interface ProductAnalyticsDependencies {
  readonly platform: 'ios' | 'android';
  readonly appVersion: string | (() => string);
  readonly mixpanel?: (eligible: () => boolean) => Promise<ProductAnalyticsSdk | null>;
  readonly tenjin?: (eligible: () => boolean) => Promise<ProductAnalyticsSdk | null>;
}

/** The SDK owns anonymous identity, persistence and retries; no second event queue is kept here. */
export class ProductAnalytics {
  private stateChange: { promise: Promise<void>; resolve: () => void } | undefined;
  private eligible = false;
  private foreground = true;
  // Product eligibility invalidates accepted events; a foreground transition does not.
  private generation = 0;
  private mixpanel: Promise<ProductAnalyticsSdk | null> | undefined;
  private tenjin: Promise<ProductAnalyticsSdk | null> | undefined;
  private opened = false;
  private tenjinInitialized = false;
  private reconnectPending = false;

  constructor(private readonly dependencies: ProductAnalyticsDependencies) {}

  isConfigured(): boolean {
    return Boolean(this.dependencies.mixpanel || this.dependencies.tenjin);
  }

  setEligible(eligible: boolean): void {
    if (eligible === this.eligible) return;
    this.eligible = eligible;
    this.generation++;
    this.notifyStateChange();
    if (!eligible || !this.foreground) return;
    this.initialize();
  }

  setForeground(foreground: boolean): void {
    if (foreground === this.foreground) return;
    if (!foreground && this.eligible) this.flush();
    this.foreground = foreground;
    this.notifyStateChange();
    if (foreground) this.reconnectPending = true;
    if (foreground && this.eligible) {
      this.initialize();
    }
  }

  private initialize(): void {
    this.startProvider('mixpanel');
    this.startProvider('tenjin');
    if (this.tenjinInitialized && this.reconnectPending) {
      this.reconnectPending = false;
      void this.tenjin
        ?.then((sdk) => {
          if (this.eligible && this.foreground) sdk?.connect?.();
        })
        .catch(() => undefined);
    }
    if (!this.opened) {
      this.track({ name: 'app_opened' });
    }
  }

  private notifyStateChange(): void {
    const pending = this.stateChange;
    this.stateChange = undefined;
    pending?.resolve();
  }

  private async whenActive<T>(generation: number, action: () => T | Promise<T>): Promise<T | null> {
    while (this.eligible && generation === this.generation) {
      if (this.foreground) return action();
      if (!this.stateChange) {
        let resolve!: () => void;
        const promise = new Promise<void>((resume) => {
          resolve = resume;
        });
        this.stateChange = { promise, resolve };
      }
      await this.stateChange.promise;
    }
    return null;
  }

  private async prepareProvider(
    factory: NonNullable<ProductAnalyticsDependencies['mixpanel']>,
    generation: number,
  ): Promise<ProductAnalyticsSdk | null> {
    while (this.eligible && generation === this.generation) {
      let backgroundCancelled = false;
      const sdk = await this.whenActive(generation, () =>
        factory(() => {
          const current = this.eligible && generation === this.generation;
          if (current && !this.foreground) backgroundCancelled = true;
          return current && this.foreground;
        }),
      );
      // Only resume preparation cancelled before SDK initialization. SDK failures terminate.
      if (sdk || !backgroundCancelled) return sdk;
    }
    return null;
  }

  private startProvider(provider: 'mixpanel' | 'tenjin'): void {
    const factory = this.dependencies[provider];
    if (this[provider] || !factory) return;
    const generation = this.generation;
    const pending = Promise.resolve()
      .then(() => this.prepareProvider(factory, generation))
      .catch(() => null);
    this[provider] = pending;
    void pending.then((sdk) => {
      if (sdk && provider === 'tenjin') {
        this.tenjinInitialized = true;
        this.reconnectPending = false; // The first factory call already connected this session.
      }
      if (!sdk && this[provider] === pending) {
        this[provider] = undefined;
        // A previous entry's cancelled import can settle after a new entry has already begun.
        if (generation !== this.generation && this.eligible) this.startProvider(provider);
      }
    });
  }

  track(event: ProductEvent): void {
    if (!this.eligible || !this.foreground) return;
    // Explicit projection also excludes unexpected properties passed by untyped callers.
    const properties: Record<string, string | number> = {};
    switch (event.name) {
      case 'extraction_requested':
        if (event.entryPoint !== 'url_input' && event.entryPoint !== 'incoming_share') return;
        properties.entry_point = event.entryPoint;
        break;
      case 'extraction_result_viewed':
        if (
          event.resultKind === 'ready' ||
          event.resultKind === 'partial' ||
          event.resultKind === 'no_candidate'
        )
          properties.result_kind = event.resultKind;
        break;
      case 'card_saved':
        if (event.saveOrigin !== 'extraction' && event.saveOrigin !== 'map_search') return;
        properties.save_origin = event.saveOrigin;
        break;
      case 'app_opened':
      case 'directions_requested':
      case 'visit_recorded':
        break;
      default:
        return;
    }
    const generation = this.generation;
    this.deliver('mixpanel', event.name, properties, generation);
    if (event.name === 'card_saved' || event.name === 'visit_recorded')
      this.deliver('tenjin', event.name, {}, generation);
  }

  private deliver(
    provider: 'mixpanel' | 'tenjin',
    name: ProductEvent['name'],
    properties: Readonly<Record<string, string | number>>,
    generation: number,
  ): void {
    const ready = this[provider];
    void ready
      ?.then((sdk) => {
        if (!sdk) {
          if (
            generation === this.generation &&
            this.eligible &&
            this[provider] &&
            this[provider] !== ready
          ) {
            this.deliver(provider, name, properties, generation);
          }
          return;
        }
        return this.whenActive(generation, () => {
          if (name === 'app_opened') {
            if (this.opened) return;
            this.opened = true;
          }
          sdk.track(
            name,
            provider === 'mixpanel'
              ? {
                  platform: this.dependencies.platform,
                  app_version:
                    typeof this.dependencies.appVersion === 'function'
                      ? this.dependencies.appVersion()
                      : this.dependencies.appVersion,
                  event_schema_version: 1,
                  ...properties,
                }
              : properties,
          );
        });
      })
      .catch(() => undefined);
  }

  flush(): void {
    if (!this.eligible) return;
    for (const ready of [this.mixpanel, this.tenjin]) {
      void ready
        ?.then((sdk) => {
          if (this.eligible) sdk?.flush?.();
        })
        .catch(() => undefined);
    }
  }
}
