export type NativeUserLocationPermissionResult =
  | 'granted'
  | 'requestable'
  | 'denied-settings-required'
  | 'restricted-settings-required'
  | 'service-unavailable';

export type NativeUserLocationPermissionInspection =
  NativeUserLocationPermissionResult | 'indeterminate';

export type NativeUserLocationPhase =
  | 'unknown'
  | 'entry-solicitation-visible'
  | 'rationale-save-failed'
  | 'acknowledgment-saving'
  | 'entry-solicitation-dismissed'
  | 'requesting'
  | 'granted-waiting-fix'
  | 'visible'
  | 'denied-requestable'
  | 'denied-settings-required'
  | 'restricted-settings-required'
  | 'service-unavailable'
  | 'background'
  | 'unmounted';

export interface NativeUserLocationRuntimePort {
  readonly readRationaleAcknowledgment?: () => Promise<boolean>;
  readonly rememberRationaleAcknowledgment?: () => Promise<boolean>;
  /** OS authority check, only in an explicit location-button action. */
  readonly inspectPermissionForAction?: () => Promise<NativeUserLocationPermissionResult>;
  /** iOS's explicit action uses an OS request; Android's action is read-only. */
  readonly actionPermissionUsesOsRequest?: boolean;
  /** Read-only. It must never open an OS permission sheet. */
  readonly inspectPermission: () => Promise<NativeUserLocationPermissionInspection>;
  /**
   * Re-checks permission after the explicit Settings round trip. On iOS the
   * installed MapLibre API has no read-only authorization-status method, so
   * the adapter may reuse the already user-initiated permission operation.
   */
  readonly inspectPermissionAfterSettings: () => Promise<NativeUserLocationPermissionResult>;
  /** Called only from an explicit app-owned CTA. */
  readonly requestPermission: () => Promise<NativeUserLocationPermissionResult>;
  readonly openSettings: () => Promise<void>;
  /** Returns only whether a fix exists; coordinates stay inside the adapter. */
  readonly hasCurrentFix: () => Promise<boolean>;
  /** The callback deliberately carries no coordinate payload. */
  readonly observeFix: (onFix: () => void) => () => void;
}

export interface NativeUserLocationContext {
  readonly principalEpoch?: number;
  readonly entryEpoch: number;
  readonly foreground: boolean;
  readonly mounted: boolean;
  /** Explicit in-app secondary page; never inferred from inactivity/background. */
  readonly secondaryPageCovered?: boolean;
}

export interface NativeUserLocationSnapshot {
  readonly focusRequestId: number;
  readonly entryEpoch: number;
  readonly phase: NativeUserLocationPhase;
  readonly permission: NativeUserLocationPermissionResult | 'unknown';
  readonly shouldMountUserLocation: boolean;
  readonly shouldRenderSquirrel: boolean;
}

type Listener = () => void;

type PermissionTransitionSource = 'acknowledgment' | 'action-check' | 'request' | 'settings-return';

interface ActivePermissionTransition {
  readonly entryEpoch: number;
  readonly id: number;
  readonly priorPermission: NativeUserLocationPermissionResult | 'unknown';
  readonly source: PermissionTransitionSource;
}

const INITIAL_SNAPSHOT: NativeUserLocationSnapshot = Object.freeze({
  focusRequestId: 0,
  entryEpoch: 0,
  phase: 'unmounted',
  permission: 'unknown',
  shouldMountUserLocation: false,
  shouldRenderSquirrel: false,
});

function isSettingsRequired(
  permission: NativeUserLocationPermissionResult | 'unknown',
): permission is 'denied-settings-required' | 'restricted-settings-required' {
  return permission === 'denied-settings-required' || permission === 'restricted-settings-required';
}

function preserveSettingsRequiredPermission(
  current: NativeUserLocationPermissionResult | 'unknown',
  inspected: NativeUserLocationPermissionResult,
): NativeUserLocationPermissionResult {
  if (
    isSettingsRequired(current) &&
    (inspected === 'requestable' || inspected === 'denied-settings-required')
  ) {
    return current;
  }

  return inspected;
}

function resolvePermissionInspection(
  current: NativeUserLocationPermissionResult | 'unknown',
  inspected: NativeUserLocationPermissionInspection,
): NativeUserLocationPermissionResult {
  if (inspected === 'indeterminate') {
    if (current === 'granted' || isSettingsRequired(current)) return current;
    return 'requestable';
  }

  return preserveSettingsRequiredPermission(current, inspected);
}

/**
 * Root-owned, memory-only lifecycle coordinator. The public state intentionally
 * contains no coordinate, heading, speed, altitude or raw native error.
 */
export class NativeUserLocationSession {
  private readonly listeners = new Set<Listener>();
  private snapshot: NativeUserLocationSnapshot = INITIAL_SNAPSHOT;
  private context: NativeUserLocationContext = {
    entryEpoch: 0,
    foreground: true,
    mounted: false,
  };
  private generation = 0;
  // A button's permission operation must not invalidate the retained fix listener.
  private observationGeneration = 0;
  private lastPresentedEpoch = 0;
  private lastDismissedEpoch = 0;
  private lastRequestedEpoch = 0;
  private lastSettingsEpoch = 0;
  private permissionTransitionSequence = 0;
  private activePermissionTransition: ActivePermissionTransition | null = null;
  private pendingPermissionResult: {
    readonly entryEpoch: number;
    readonly fromRequest: boolean;
    readonly permission: NativeUserLocationPermissionResult;
    readonly requestAfterInspection: boolean;
  } | null = null;
  private settingsReturnPendingEpoch = 0;
  private stopFixObservation: (() => void) | null = null;
  private disposed = false;
  private usageEnabled = true;
  private usageManaged = false;
  private explicitActionRequired = false;
  private solicitationRequested = false;
  private rationaleAcknowledged = false;
  private checkingLocationAction = false;
  private pendingFocusIntent = false;
  private focusRequestSequence = 0;
  private focusRequestGeneration: number | null = null;
  private secondaryDisplayReturn: { entryEpoch: number; principalEpoch?: number } | null = null;

  constructor(private readonly port: NativeUserLocationRuntimePort) {}

  readonly getSnapshot = (): NativeUserLocationSnapshot => this.snapshot;

  /** Guidance reads do not supersede an explicit permission or Settings round trip. */
  readonly isExplicitPermissionActionPending = (): boolean =>
    this.checkingLocationAction ||
    this.activePermissionTransition !== null ||
    this.pendingPermissionResult !== null ||
    this.settingsReturnPendingEpoch !== 0;

  /** A numeric intent may outlive a batched background/foreground render. */
  readonly isFocusRequestCurrent = (requestId: number): boolean =>
    requestId > 0 &&
    requestId === this.focusRequestSequence &&
    this.focusRequestGeneration !== null &&
    this.isActiveGeneration(this.focusRequestGeneration) &&
    this.snapshot.permission === 'granted';

  readonly subscribe = (listener: Listener): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  /** The entry adapter supplies a fresh read-only grant in this exact active context. */
  readonly acceptAlreadyGrantedEntry = (
    entryEpoch: number,
    principalEpoch: number | undefined,
  ): boolean => {
    if (
      this.disposed ||
      !this.usageEnabled ||
      !this.context.mounted ||
      !this.context.foreground ||
      this.context.secondaryPageCovered ||
      this.context.entryEpoch !== entryEpoch ||
      this.context.principalEpoch !== principalEpoch ||
      this.activePermissionTransition !== null ||
      this.pendingPermissionResult !== null ||
      this.settingsReturnPendingEpoch !== 0
    )
      return false;
    this.invalidateAsyncWork();
    this.explicitActionRequired = false;
    this.applyPermission('granted', this.generation, false);
    return true;
  };

  /** A newer read-only observation can revoke authority but cannot issue a grant. */
  readonly rejectObservedPermission = (
    permission: Exclude<NativeUserLocationPermissionInspection, 'granted'>,
  ): void => {
    if (this.disposed) return;
    this.secondaryDisplayReturn = null;
    this.invalidateAsyncWork();
    this.cancelPermissionTransition();
    this.stopObservingFix();
    this.checkingLocationAction = false;
    this.solicitationRequested = false;
    this.explicitActionRequired = true;
    this.focusRequestGeneration = null;
    this.applyPermission(
      permission === 'indeterminate' ? 'service-unavailable' : permission,
      this.generation,
      false,
    );
  };

  readonly setUsageEnabled = (enabled: boolean): void => {
    if (this.disposed) return;
    this.usageManaged = true;
    if (this.usageEnabled === enabled) return;
    this.secondaryDisplayReturn = null;
    this.usageEnabled = enabled;
    this.invalidateAsyncWork();
    this.cancelPermissionTransition();
    this.stopObservingFix();
    this.checkingLocationAction = false;
    this.solicitationRequested = false;
    this.explicitActionRequired = true;
    this.focusRequestGeneration = null;
    this.publish(enabled ? 'unknown' : 'unmounted', 'unknown');
  };

  readonly setContext = (next: NativeUserLocationContext): void => {
    if (this.disposed) return;

    const previous = this.context;
    const entryChanged =
      next.entryEpoch !== previous.entryEpoch || next.principalEpoch !== previous.principalEpoch;
    const covered = next.secondaryPageCovered === true;
    const wasCovered = previous.secondaryPageCovered === true;
    const coverChanged = covered !== wasCovered;
    if (!this.usageEnabled || !next.foreground || entryChanged || (!covered && !next.mounted)) {
      this.secondaryDisplayReturn = null;
    } else if (covered && !wasCovered && previous.mounted && this.snapshot.shouldMountUserLocation) {
      this.secondaryDisplayReturn = {
        entryEpoch: next.entryEpoch,
        principalEpoch: next.principalEpoch,
      };
    }
    const restoreDisplay = wasCovered && !covered && next.mounted &&
      this.secondaryDisplayReturn?.entryEpoch === next.entryEpoch &&
      this.secondaryDisplayReturn.principalEpoch === next.principalEpoch;
    const sameEpochRouteRemount =
      next.entryEpoch > 0 &&
      next.entryEpoch === previous.entryEpoch &&
      next.mounted &&
      !previous.mounted;
    const activationChanged =
      next.mounted !== previous.mounted || next.foreground !== previous.foreground || coverChanged;
    this.context = next;
    if (!this.usageEnabled) {
      this.invalidateAsyncWork();
      this.cancelPermissionTransition();
      this.stopObservingFix();
      this.publish('unmounted', 'unknown');
      return;
    }

    if (!entryChanged && !activationChanged) return;

    this.invalidateAsyncWork();
    this.stopObservingFix();

    if (
      entryChanged ||
      sameEpochRouteRemount ||
      covered ||
      !next.mounted ||
      (!next.foreground &&
        (this.activePermissionTransition?.source === 'acknowledgment' ||
          (this.activePermissionTransition?.source === 'action-check' &&
            (!this.port.actionPermissionUsesOsRequest ||
              this.activePermissionTransition.priorPermission === 'granted'))))
    ) {
      this.cancelPermissionTransition();
    }
    // An ordinary route/foreground return cannot reuse an earlier location tap.
    // Preserve only an explicit OS permission/settings round trip still in flight.
    if (
      this.usageManaged &&
      (entryChanged ||
        sameEpochRouteRemount ||
        !next.mounted ||
        (this.activePermissionTransition === null &&
          this.pendingPermissionResult === null &&
          this.settingsReturnPendingEpoch === 0))
    )
      this.explicitActionRequired = true;
    this.checkingLocationAction = false;
    if (entryChanged || sameEpochRouteRemount || covered || !next.mounted || !next.foreground) {
      if (
        this.activePermissionTransition === null &&
        this.settingsReturnPendingEpoch === 0 &&
        this.pendingPermissionResult === null
      )
        this.solicitationRequested = false;
      if (
        this.activePermissionTransition === null &&
        this.pendingPermissionResult === null &&
        this.settingsReturnPendingEpoch === 0
      )
        this.pendingFocusIntent = false;
    }

    // Every route entry owns fresh one-shot interaction markers. This includes
    // a root reconstruction whose local numeric epoch restarted and collided
    // with an older value retained by this root-owned session. A provider or
    // MapLibre object remount never calls this route boundary.
    if (entryChanged || sameEpochRouteRemount) {
      this.lastPresentedEpoch = 0;
      this.lastDismissedEpoch = 0;
      this.lastRequestedEpoch = 0;
      this.lastSettingsEpoch = 0;
    }

    if (!next.mounted || covered) {
      this.publish('unmounted', this.snapshot.permission);
      return;
    }

    if (!next.foreground) {
      this.publish('background', this.snapshot.permission);
      return;
    }

    const pendingPermission = this.pendingPermissionResult;
    if (pendingPermission?.entryEpoch === next.entryEpoch) {
      this.pendingPermissionResult = null;
      this.applyPermission(
        pendingPermission.permission,
        this.generation,
        pendingPermission.fromRequest,
      );
      if (pendingPermission.permission === 'granted') this.issuePendingFocus();
      else if (pendingPermission.requestAfterInspection) this.activatePrimaryAction();
      return;
    }

    const activePermission = this.activePermissionTransition;
    if (activePermission?.entryEpoch === next.entryEpoch) {
      this.publish(
        'requesting',
        activePermission.source === 'request' ? 'requestable' : activePermission.priorPermission,
      );
      return;
    }

    this.publish('unknown', this.snapshot.permission);

    if (restoreDisplay) {
      this.inspectSecondaryDisplayReturn();
      return;
    }

    if (
      previous.mounted &&
      !previous.foreground &&
      this.settingsReturnPendingEpoch === next.entryEpoch
    ) {
      this.lastSettingsEpoch = 0;
      this.beginSettingsReturnInspection();
      return;
    }

    this.inspectCurrentPermission();
  };

  readonly dismissSolicitation = (): void => {
    if (
      this.snapshot.phase !== 'entry-solicitation-visible' &&
      this.snapshot.phase !== 'rationale-save-failed' &&
      this.snapshot.phase !== 'acknowledgment-saving' &&
      this.snapshot.phase !== 'denied-requestable' &&
      this.snapshot.phase !== 'denied-settings-required' &&
      this.snapshot.phase !== 'restricted-settings-required'
    ) {
      return;
    }

    this.lastDismissedEpoch = this.context.entryEpoch;
    this.invalidateAsyncWork();
    this.cancelPermissionTransition();
    this.solicitationRequested = false;
    this.pendingFocusIntent = false;
    this.publish('entry-solicitation-dismissed', this.snapshot.permission);
  };

  readonly activateLocationControl = (): void => {
    if (
      this.disposed ||
      !this.usageEnabled ||
      !this.context.mounted ||
      !this.context.foreground ||
      this.context.secondaryPageCovered ||
      this.checkingLocationAction ||
      this.activePermissionTransition !== null ||
      this.snapshot.phase === 'requesting'
    )
      return;
    this.explicitActionRequired = false;
    this.checkingLocationAction = true;
    this.invalidateAsyncWork();
    this.cancelPermissionTransition();
    const generation = this.generation;
    const entryEpoch = this.context.entryEpoch;
    let actionTransitionId: number | null = null;
    void (async () => {
      const acknowledged =
        this.rationaleAcknowledged ||
        (await (this.port.readRationaleAcknowledgment?.() ?? Promise.resolve(false)).catch(
          () => false,
        ));
      if (!this.isActiveGeneration(generation)) return;
      this.rationaleAcknowledged = acknowledged;
      this.pendingFocusIntent = true;
      this.solicitationRequested = true;
      this.lastPresentedEpoch = 0;
      this.lastDismissedEpoch = 0;
      this.lastRequestedEpoch = 0;
      this.lastSettingsEpoch = 0;
      if (!acknowledged) {
        this.stopObservingFix();
        const permission = this.snapshot.permission;
        this.publish(
          isSettingsRequired(permission) ? permission : 'entry-solicitation-visible',
          permission === 'unknown' ? 'requestable' : permission,
        );
        return;
      }
      const transitionId = ++this.permissionTransitionSequence;
      actionTransitionId = transitionId;
      this.activePermissionTransition = {
        entryEpoch,
        id: transitionId,
        priorPermission: this.snapshot.permission,
        source: 'action-check',
      };
      if (this.stopFixObservation === null) this.publish('requesting', this.snapshot.permission);
      const permission = await (this.port.inspectPermissionForAction?.() ??
        this.port.inspectPermission());
      this.completePermissionTransition(
        transitionId,
        entryEpoch,
        // An indeterminate read can preserve display observation on entry, but
        // cannot authorize an explicit camera intent from a historical grant.
        permission === 'indeterminate'
          ? 'service-unavailable'
          : preserveSettingsRequiredPermission(this.snapshot.permission, permission),
      );
    })()
      .catch(() => {
        if (actionTransitionId !== null) {
          this.completePermissionTransition(actionTransitionId, entryEpoch, 'service-unavailable');
        } else if (this.isActiveGeneration(generation)) {
          this.pendingFocusIntent = false;
          this.stopObservingFix();
          this.publish('entry-solicitation-visible', 'requestable');
        }
      })
      .finally(() => {
        if (generation === this.generation) this.checkingLocationAction = false;
      });
  };

  readonly activatePrimaryAction = (): void => {
    if (this.disposed || !this.usageEnabled || !this.context.mounted || !this.context.foreground || this.context.secondaryPageCovered)
      return;

    if (isSettingsRequired(this.snapshot.permission)) {
      if (this.lastSettingsEpoch === this.context.entryEpoch) return;
      this.lastSettingsEpoch = this.context.entryEpoch;
      this.settingsReturnPendingEpoch = this.context.entryEpoch;
      const entryEpoch = this.context.entryEpoch;
      const generation = this.generation;
      void this.port.openSettings().catch(() => {
        if (this.isActiveGeneration(generation) && this.settingsReturnPendingEpoch === entryEpoch) {
          this.settingsReturnPendingEpoch = 0;
          this.lastSettingsEpoch = 0;
          this.publish('service-unavailable', 'service-unavailable');
        }
      });
      return;
    }

    if (
      (this.snapshot.phase !== 'entry-solicitation-visible' &&
        this.snapshot.phase !== 'rationale-save-failed') ||
      this.lastRequestedEpoch === this.context.entryEpoch
    ) {
      return;
    }

    this.lastRequestedEpoch = this.context.entryEpoch;
    const entryEpoch = this.context.entryEpoch;
    const transitionId = ++this.permissionTransitionSequence;
    this.activePermissionTransition = {
      entryEpoch,
      id: transitionId,
      priorPermission: this.snapshot.permission,
      source: this.rationaleAcknowledged ? 'request' : 'acknowledgment',
    };
    this.pendingPermissionResult = null;
    this.publish(
      this.rationaleAcknowledged ? 'requesting' : 'acknowledgment-saving',
      'requestable',
    );
    void (async () => {
      const remembered =
        this.rationaleAcknowledged ||
        (await (this.port.rememberRationaleAcknowledgment?.() ?? Promise.resolve(true)).catch(
          () => false,
        ));
      if (this.activePermissionTransition?.id !== transitionId || !this.context.foreground)
        return null;
      if (!remembered) {
        this.activePermissionTransition = null;
        this.lastRequestedEpoch = 0;
        this.solicitationRequested = true;
        this.publish('rationale-save-failed', 'requestable');
        return null;
      }
      this.rationaleAcknowledged = true;
      this.activePermissionTransition = { ...this.activePermissionTransition, source: 'request' };
      this.publish('requesting', 'requestable');
      return this.port.requestPermission();
    })()
      .then((permission) => {
        if (permission === null) return;
        this.completePermissionTransition(transitionId, entryEpoch, permission);
      })
      .catch(() => {
        this.completePermissionTransition(transitionId, entryEpoch, 'service-unavailable');
      });
  };

  readonly dispose = (): void => {
    if (this.disposed) return;
    this.disposed = true;
    this.secondaryDisplayReturn = null;
    this.invalidateAsyncWork();
    this.cancelPermissionTransition();
    this.stopObservingFix();
    this.listeners.clear();
  };

  private inspectSecondaryDisplayReturn(): void {
    const generation = this.generation;
    void this.port.inspectPermission().then((permission) => {
      if (!this.isActiveGeneration(generation)) return;
      this.secondaryDisplayReturn = null;
      // A prior grant or indeterminate result cannot authorize a new observation.
      if (permission !== 'granted') {
        this.applyPermission(permission === 'indeterminate' ? 'service-unavailable' : permission, generation, false);
        return;
      }
      this.explicitActionRequired = false;
      this.applyPermission('granted', generation, false);
      // Display only: never issuePendingFocus or replay the entry-focus owner.
    }).catch(() => {
      if (!this.isActiveGeneration(generation)) return;
      this.secondaryDisplayReturn = null;
      this.publish('service-unavailable', 'service-unavailable');
    });
  }

  private inspectCurrentPermission(): void {
    const generation = this.generation;
    void this.port
      .inspectPermission()
      .then((permission) => {
        if (!this.isActiveGeneration(generation)) return;

        // Android check() and MapLibre's iOS surface cannot recover permanent
        // denial granularity. Preserve a known settings-only result until a
        // later inspection proves that foreground permission was granted.
        const effectivePermission = resolvePermissionInspection(
          this.snapshot.permission,
          permission,
        );
        this.applyPermission(effectivePermission, generation, false);
      })
      .catch(() => {
        if (!this.isActiveGeneration(generation)) return;
        this.publish('service-unavailable', 'service-unavailable');
      });
  }

  private beginSettingsReturnInspection(): void {
    const entryEpoch = this.context.entryEpoch;
    const priorPermission = this.snapshot.permission;
    const transitionId = ++this.permissionTransitionSequence;
    this.settingsReturnPendingEpoch = 0;
    this.activePermissionTransition = {
      entryEpoch,
      id: transitionId,
      priorPermission,
      source: 'settings-return',
    };
    this.pendingPermissionResult = null;
    this.publish('requesting', priorPermission);
    void this.port
      .inspectPermissionAfterSettings()
      .then((permission) => {
        this.completePermissionTransition(transitionId, entryEpoch, permission);
      })
      .catch(() => {
        this.completePermissionTransition(transitionId, entryEpoch, 'service-unavailable');
      });
  }

  private completePermissionTransition(
    transitionId: number,
    entryEpoch: number,
    permission: NativeUserLocationPermissionResult,
  ): void {
    const transition = this.activePermissionTransition;
    if (
      this.disposed ||
      !this.usageEnabled ||
      transition?.id !== transitionId ||
      transition.entryEpoch !== entryEpoch
    ) {
      return;
    }

    this.activePermissionTransition = null;
    this.checkingLocationAction = false;
    if (!this.context.mounted || this.context.entryEpoch !== entryEpoch) return;

    const fromRequest = transition.source === 'request';
    const effectivePermission = fromRequest
      ? permission
      : preserveSettingsRequiredPermission(transition.priorPermission, permission);
    const requestAfterInspection =
      transition.source === 'action-check' && effectivePermission === 'requestable';

    if (!this.context.foreground) {
      this.pendingPermissionResult = {
        entryEpoch,
        fromRequest,
        permission: effectivePermission,
        requestAfterInspection,
      };
      return;
    }

    this.invalidateAsyncWork();
    this.applyPermission(effectivePermission, this.generation, fromRequest);
    if (effectivePermission === 'granted') this.issuePendingFocus();
    else if (requestAfterInspection) this.activatePrimaryAction();
  }

  private applyPermission(
    permission: NativeUserLocationPermissionResult,
    generation: number,
    fromRequest: boolean,
  ): void {
    if (permission === 'granted') {
      if (this.explicitActionRequired) {
        this.publish('unknown', 'unknown');
        return;
      }
      if (this.stopFixObservation === null) this.startFixLifecycle(generation);
      return;
    }

    this.stopObservingFix();
    if (permission === 'service-unavailable') {
      this.publish('service-unavailable', permission);
      return;
    }

    // Route entry and foreground inspection never solicit. Only the location
    // button owns this UI, including known-denied and first-launch states.
    if (!this.solicitationRequested) {
      this.publish('entry-solicitation-dismissed', permission);
      return;
    }

    if (permission === 'denied-settings-required') {
      if (this.lastDismissedEpoch === this.context.entryEpoch) {
        this.publish('entry-solicitation-dismissed', permission);
        return;
      }
      this.markSolicitationPresented();
      this.publish('denied-settings-required', permission);
      return;
    }

    if (permission === 'restricted-settings-required') {
      if (this.lastDismissedEpoch === this.context.entryEpoch) {
        this.publish('entry-solicitation-dismissed', permission);
        return;
      }
      this.markSolicitationPresented();
      this.publish('restricted-settings-required', permission);
      return;
    }

    if (this.lastDismissedEpoch === this.context.entryEpoch) {
      this.publish('entry-solicitation-dismissed', permission);
      return;
    }

    if (fromRequest || this.lastRequestedEpoch === this.context.entryEpoch) {
      this.publish('denied-requestable', permission);
      return;
    }

    if (this.lastPresentedEpoch !== this.context.entryEpoch) {
      this.markSolicitationPresented();
      this.publish('entry-solicitation-visible', permission);
      return;
    }

    this.publish('entry-solicitation-dismissed', permission);
  }

  private startFixLifecycle(generation: number): void {
    if (!this.isActiveGeneration(generation)) return;

    this.stopObservingFix();
    const observationGeneration = this.observationGeneration;
    this.publish('granted-waiting-fix', 'granted');

    try {
      this.stopFixObservation = this.port.observeFix(() => {
        if (!this.isActiveObservation(observationGeneration)) return;
        this.publish('visible', 'granted');
      });
    } catch {
      this.publish('service-unavailable', 'service-unavailable');
      return;
    }

    void this.port
      .hasCurrentFix()
      .then((hasFix) => {
        if (!hasFix || !this.isActiveObservation(observationGeneration)) return;
        this.publish('visible', 'granted');
      })
      .catch(() => {
        if (!this.isActiveObservation(observationGeneration)) return;
        this.stopObservingFix();
        this.publish('service-unavailable', 'service-unavailable');
      });
  }

  private markSolicitationPresented(): void {
    this.lastPresentedEpoch = this.context.entryEpoch;
  }

  private invalidateAsyncWork(): void {
    this.generation += 1;
  }

  private cancelPermissionTransition(): void {
    this.permissionTransitionSequence += 1;
    this.activePermissionTransition = null;
    this.pendingPermissionResult = null;
    this.settingsReturnPendingEpoch = 0;
    this.pendingFocusIntent = false;
  }

  private issuePendingFocus(): void {
    if (
      !this.pendingFocusIntent ||
      !this.context.mounted ||
      !this.context.foreground ||
      this.context.secondaryPageCovered ||
      this.snapshot.permission !== 'granted'
    )
      return;
    this.pendingFocusIntent = false;
    this.focusRequestSequence += 1;
    this.focusRequestGeneration = this.generation;
    this.publish(this.snapshot.phase, this.snapshot.permission);
  }

  private isActiveGeneration(generation: number): boolean {
    return (
      !this.disposed &&
      this.usageEnabled &&
      generation === this.generation &&
      this.context.mounted &&
      !this.context.secondaryPageCovered &&
      this.context.foreground
    );
  }

  private stopObservingFix(): void {
    this.observationGeneration += 1;
    this.stopFixObservation?.();
    this.stopFixObservation = null;
  }

  private isActiveObservation(generation: number): boolean {
    return (
      !this.disposed &&
      this.usageEnabled &&
      generation === this.observationGeneration &&
      this.context.mounted &&
      !this.context.secondaryPageCovered &&
      this.context.foreground
    );
  }

  private publish(
    phase: NativeUserLocationPhase,
    permission: NativeUserLocationPermissionResult | 'unknown',
  ): void {
    // A failed operation cannot make a known Settings-only denial requestable.
    // A prior grant is deliberately not preserved through a service failure.
    const authority =
      phase === 'service-unavailable' &&
      permission === 'service-unavailable' &&
      isSettingsRequired(this.snapshot.permission)
        ? this.snapshot.permission
        : permission;
    const next = Object.freeze({
      focusRequestId: this.focusRequestSequence,
      entryEpoch: this.context.entryEpoch,
      phase,
      permission: authority,
      shouldMountUserLocation:
        authority === 'granted' &&
        this.usageEnabled &&
        !this.explicitActionRequired &&
        this.context.mounted &&
        !this.context.secondaryPageCovered &&
        this.context.foreground,
      shouldRenderSquirrel:
        phase === 'visible' &&
        this.usageEnabled &&
        !this.explicitActionRequired &&
        this.context.mounted &&
        !this.context.secondaryPageCovered &&
        this.context.foreground,
    });

    if (
      next.entryEpoch === this.snapshot.entryEpoch &&
      next.focusRequestId === this.snapshot.focusRequestId &&
      next.phase === this.snapshot.phase &&
      next.permission === this.snapshot.permission &&
      next.shouldMountUserLocation === this.snapshot.shouldMountUserLocation &&
      next.shouldRenderSquirrel === this.snapshot.shouldRenderSquirrel
    ) {
      return;
    }

    this.snapshot = next;
    this.listeners.forEach((listener) => listener());
  }
}
