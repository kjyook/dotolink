export interface NativeV3ImageRegistrationEvent {
  readonly registrationId: string;
  readonly status: 'ready' | 'failed';
  readonly requestedImageCount: number;
}

export interface NativeV3ImageRegistrationGate {
  readonly onMapLoaded: () => void;
  readonly onMapFullyRendered: () => void;
  readonly onNativeRegistration: (event: unknown) => void;
  readonly dispose: () => void;
}

interface NativeV3ImageRegistrationGateOptions {
  readonly registrationId: string;
  readonly requestedImageCount: number;
  readonly isCurrent: () => boolean;
  readonly onReady: () => void;
  readonly onFailure: () => void;
}

function isNativeV3ImageRegistrationEvent(event: unknown): event is NativeV3ImageRegistrationEvent {
  if (event == null || typeof event !== 'object') return false;

  const candidate = event as Record<string, unknown>;
  return (
    typeof candidate.registrationId === 'string' &&
    (candidate.status === 'ready' || candidate.status === 'failed') &&
    Number.isSafeInteger(candidate.requestedImageCount)
  );
}

export function createNativeV3RegistrationId(rendererRevision: number): string | null {
  return Number.isSafeInteger(rendererRevision) && rendererRevision >= 0
    ? `pinpop-v3-registration-${rendererRevision}`
    : null;
}

/**
 * Local rendering is visible immediately. A provider renderer stays concealed
 * until the terminal registration gate marks this exact registration attempt
 * ready. Comparing IDs instead of retaining a boolean prevents a prior attempt
 * from revealing a replacement renderer.
 */
export function canRevealNativeV3ProviderMap(
  providerMode: boolean,
  registrationId: string | null,
  revealedRegistrationId: string | null,
): boolean {
  return (
    !providerMode ||
    (registrationId != null &&
      revealedRegistrationId != null &&
      registrationId === revealedRegistrationId)
  );
}

/**
 * Joins the native real-bitmap acknowledgement with MapLibre's two render
 * signals. No one signal can reveal the provider map by itself, and every
 * callback is ignored after this renderer revision is stale or disposed.
 */
export function createNativeV3ImageRegistrationGate(
  options: NativeV3ImageRegistrationGateOptions,
): NativeV3ImageRegistrationGate {
  let disposed = false;
  let terminal = false;
  let mapLoaded = false;
  let postRegistrationRender = false;
  let registrationReceived = false;
  let registrationReady = false;

  const isCurrentAttempt = () => !disposed && options.isCurrent();
  const isActive = () => !terminal && isCurrentAttempt();

  const failClosed = () => {
    if (!isActive()) return;
    terminal = true;
    options.onFailure();
  };

  const maybeReady = () => {
    if (!isActive() || !mapLoaded || !postRegistrationRender || !registrationReady) {
      return;
    }

    terminal = true;
    options.onReady();
  };

  return {
    onMapLoaded: () => {
      if (!isActive()) return;
      mapLoaded = true;
      maybeReady();
    },
    onMapFullyRendered: () => {
      if (!isActive() || !registrationReady) return;
      postRegistrationRender = true;
      maybeReady();
    },
    onNativeRegistration: (event) => {
      // Only callbacks from an already replaced/disposed attempt are stale and
      // may be dropped. Any malformed, mismatched or duplicate terminal event
      // in the current attempt violates the native bridge contract and must
      // close the provider renderer through its existing local fallback.
      if (!isCurrentAttempt() || terminal) return;

      if (
        registrationReceived ||
        !isNativeV3ImageRegistrationEvent(event) ||
        event.registrationId !== options.registrationId ||
        event.requestedImageCount !== options.requestedImageCount
      ) {
        failClosed();
        return;
      }

      registrationReceived = true;
      if (event.status === 'failed') {
        failClosed();
        return;
      }

      registrationReady = true;
    },
    dispose: () => {
      disposed = true;
    },
  };
}
