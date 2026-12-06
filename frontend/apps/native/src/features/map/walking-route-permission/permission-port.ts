/** Structural public handoff: app root supplies Auth authority, Map receives no credentials. */
export interface NativeMapWalkingRoutePermissionLease {
  readonly signal: AbortSignal;
  readonly requestPermission: (request: () => Promise<boolean>) => Promise<boolean>;
  readonly canRetainIntent: () => boolean;
  readonly currentPrincipalEpoch: () => number | null;
  readonly timedOut: () => boolean;
  readonly release: () => void;
}

export interface NativeMapWalkingRoutePermissionPort {
  readonly begin: (signal: AbortSignal) => NativeMapWalkingRoutePermissionLease | null;
  readonly currentPrincipalEpoch: () => number | null;
}
