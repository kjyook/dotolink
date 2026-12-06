import {
  LogManager,
  TransformRequestManager,
  type LogLevel,
} from '@maplibre/maplibre-react-native';
import { MAPTILER_BASEMAP_DEFINITION } from '@pinpop/shared';

import { readNativeBasemapConfig } from './basemap-env';
import {
  beginNativeV3DefaultStyleRedirect,
  type NativeV3ZeroNetworkSessionResult,
} from './native-v3-network-session';

/**
 * R13 stable transform identity. The registration lives for the whole
 * root/process lifetime, so the id is a module constant rather than something
 * derived from a renderer revision.
 */
export const MAPTILER_USER_AGENT_TRANSFORM_ID = 'pinpop-maptiler-user-agent';
export const MAPTILER_USER_AGENT_MATCH = '^https://api\\.maptiler\\.com/';
export const MAPTILER_USER_AGENT_HEADER = 'User-Agent';
export const MAPTILER_USER_AGENT_VALUE = 'PinPopNativeMap/1';

export interface MapLibreLogEvent {
  readonly level: LogLevel;
  readonly tag: string;
  readonly message: string;
}

/**
 * The two tags MLRN 11.3.6 uses for request-transform diagnostics: iOS logs
 * under `TransformRequest`, Android under `TransformRequestInterceptor`. Their
 * debug output enumerates the final URL and every applied header.
 */
const TRANSFORM_DIAGNOSTIC_TAGS: ReadonlySet<string> = new Set([
  'TransformRequest',
  'TransformRequestInterceptor',
]);

const PROVIDER_HOST = MAPTILER_BASEMAP_DEFINITION.resourceHosts[0];
const KEY_QUERY_MARKER = 'key=';

/**
 * R12 guard decision, kept pure so the boolean contract is verifiable without a
 * renderer. `true` suppresses the event and stops MLRN's default console path;
 * `false` lets an unrelated MapLibre event through unchanged.
 *
 * Two rules apply. Request-transform debug events are dropped outright because
 * they exist to echo URLs and headers. Every other event is dropped only when
 * its message could carry the keyed style URL, so ordinary renderer warnings and
 * errors stay visible.
 */
export function shouldSuppressMapLibreLog(event: MapLibreLogEvent): boolean {
  if (event.level === 'debug' && TRANSFORM_DIAGNOSTIC_TAGS.has(event.tag)) {
    return true;
  }

  return event.message.includes(PROVIDER_HOST) || event.message.includes(KEY_QUERY_MARKER);
}

/**
 * `LogManager.onLog` has a single handler slot, so this module is the only
 * owner of it in the process. It is installed before `registerRootComponent` so
 * no renderer can subscribe first and lose the guard.
 *
 * Native log sinks (`Log.e`, `NSLog`) are written before the JS bridge sees the
 * event and are outside this guard; R17/AC8 delegate that observation to the
 * post-merge execution.
 */
export function installMapLibreLogGuard(): void {
  LogManager.onLog((event) => shouldSuppressMapLibreLog(event));
}

/**
 * Keeps transport mutation in the existing single-owner bootstrap module while
 * the development validation screen owns the exact redirect lifetime.
 */
export function acquireNativeV3PreviewDefaultStyleRedirect(): NativeV3ZeroNetworkSessionResult {
  return beginNativeV3DefaultStyleRedirect(TransformRequestManager);
}

let userAgentTransformRegistered = false;

/**
 * R11/R13. Registers the host-scoped User-Agent exactly once, for the whole
 * root/process lifetime, and only when the resolved config is a release-safe
 * provider candidate. A debug runtime, a missing key or an invalid mode resolves
 * to a failure, so no transform is registered at all.
 *
 * `addHeader` returns a locally generated id synchronously and says nothing
 * about the native bridge, so the return value is deliberately discarded rather
 * than treated as a readiness acknowledgement. The public key is never passed
 * here or to `addUrlSearchParam`; it only ever reaches the documented style URL
 * query.
 */
export function configureMapTilerUserAgentIfReleaseSafe(): void {
  if (userAgentTransformRegistered) {
    return;
  }

  if (readNativeBasemapConfig().kind !== 'provider') {
    return;
  }

  TransformRequestManager.addHeader({
    id: MAPTILER_USER_AGENT_TRANSFORM_ID,
    match: MAPTILER_USER_AGENT_MATCH,
    name: MAPTILER_USER_AGENT_HEADER,
    value: MAPTILER_USER_AGENT_VALUE,
  });

  userAgentTransformRegistered = true;
}

/**
 * R34. The only path allowed to remove the transport registration. Renderer
 * revisions, provider retries, errors and the local fallback keep it, because
 * re-registering per revision would reintroduce the first-request race that has
 * no acknowledgement to wait on. Repeat calls are no-ops.
 *
 * The log guard is intentionally left installed: `LogManager` exposes no
 * removal, and dropping it would be a regression rather than cleanup.
 */
export function disposeMapTilerBootstrap(): void {
  if (!userAgentTransformRegistered) {
    return;
  }

  userAgentTransformRegistered = false;
  TransformRequestManager.removeHeader(MAPTILER_USER_AGENT_TRANSFORM_ID);
}

/** Test-only inspection of the single-registration guard. */
export function isMapTilerUserAgentRegistered(): boolean {
  return userAgentTransformRegistered;
}

let activeRootOwners = 0;

/**
 * R34 root ownership. Registration state and ownership are deliberately two
 * separate things: `index.ts` registers the transform before the root exists,
 * which leaves it registered with zero owners, so the first root acquiring
 * ownership is a no-op and the last root releasing it is what removes the
 * stable ID.
 *
 * The count exists because a root can be torn down and recreated inside the
 * same JS runtime — Android recreates the Activity for locale, font-scale and
 * density changes — and the two lifetimes can overlap. Counting means a late
 * release from the old root cannot remove a transform the new root just
 * registered.
 *
 * The returned release is idempotent, so a repeated cleanup cannot drive the
 * count negative.
 */
export function acquireMapTilerBootstrap(): () => void {
  activeRootOwners += 1;
  configureMapTilerUserAgentIfReleaseSafe();

  let released = false;

  return () => {
    if (released) {
      return;
    }

    released = true;
    activeRootOwners -= 1;

    if (activeRootOwners === 0) {
      disposeMapTilerBootstrap();
    }
  };
}

/** Test-only inspection of the root ownership count. */
export function getActiveRootOwnerCount(): number {
  return activeRootOwners;
}
