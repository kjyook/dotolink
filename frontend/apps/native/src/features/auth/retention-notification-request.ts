import { decodeAuthJson } from '@pinpop/shared/auth';
import { parseRetentionDestination, parseRetentionResolveRequest } from '@pinpop/shared/retention-notification';
import { requireNativeAuthMediaType } from './auth-api';
import { readPrivateJsonBytes } from './my-home-request';
import { nativeRequestIdentity, type NativePrivateRequestDependencies } from './saved-place-library-ux-request/native-request-identity';

const RESOLVE_PATH = '/api/v1/native-retention-notifications/resolve';
const UUID = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/;

interface InstallationBinding {
  readonly installationId: string;
  readonly installationGeneration: string;
  readonly deviceRegistrationId: string;
  readonly clientGeneration: number;
}

export async function readRetentionInstallation(): Promise<InstallationBinding | null> {
  const { default: native } = await import('../../../modules/pinpop-share-ingestion');
  const registered = await native.readDeviceRegistrationMetadata();
  if (registered === null) return null;
  const installation = await native.prepareInstallation();
  return {
    ...installation,
    deviceRegistrationId: registered.deviceRegistrationId,
    clientGeneration: registered.clientGeneration,
  };
}

function usable(binding: InstallationBinding | null): binding is InstallationBinding {
  return binding !== null && UUID.test(binding.installationId) &&
    UUID.test(binding.installationGeneration) && UUID.test(binding.deviceRegistrationId) &&
    Number.isSafeInteger(binding.clientGeneration) && binding.clientGeneration > 0;
}

function sameBinding(first: InstallationBinding, after: InstallationBinding | null): boolean {
  return after !== null &&
    first.installationId === after.installationId &&
    first.installationGeneration === after.installationGeneration &&
    first.deviceRegistrationId === after.deviceRegistrationId &&
    first.clientGeneration === after.clientGeneration;
}

export class NativeRetentionNotificationRequester {
  constructor(
    private readonly dependencies: NativePrivateRequestDependencies,
    private readonly readInstallation = readRetentionInstallation,
  ) {}

  async resolve(accessToken: string, locator: string, signal: AbortSignal, ownsSession: () => boolean) {
    const body = parseRetentionResolveRequest({ locator });
    if (body === null || signal.aborted || !ownsSession()) return null;

    const controller = new AbortController();
    let stopWaiting!: (value: null) => void;
    const stopped = new Promise<null>(resolve => { stopWaiting = resolve; });
    const stop = () => {
      controller.abort();
      stopWaiting(null);
    };
    signal.addEventListener('abort', stop, { once: true });
    const timer = setTimeout(stop, 5_000);
    const active = () => !controller.signal.aborted && !signal.aborted && ownsSession();

    const perform = async () => {
      try {
        const { origin, authorization } = nativeRequestIdentity(this.dependencies, accessToken);
        const before = await this.readInstallation();
        if (!usable(before) || !active()) return null;

        const target = origin + RESOLVE_PATH;
        const response = await this.dependencies.fetch(target, {
          method: 'POST',
          credentials: 'omit',
          cache: 'no-store',
          redirect: 'error',
          signal: controller.signal,
          headers: {
            Authorization: authorization,
            Accept: 'application/json',
            'Content-Type': 'application/json',
            'X-PinPop-Installation-Id': before.installationId,
          },
          body: JSON.stringify(body),
        });
        if (!active() || response.status !== 200 || response.redirected ||
          (response.url !== '' && response.url !== target) ||
          !response.headers.get('Cache-Control')?.split(',').some(value => value.trim().toLowerCase() === 'no-store'))
          return null;

        requireNativeAuthMediaType(response.headers.get('Content-Type'), 'application/json');
        const destination = parseRetentionDestination(
          decodeAuthJson(await readPrivateJsonBytes(response, 1024), 'success'),
        );
        if (destination === null || !active()) return null;
        const after = await this.readInstallation();
        return active() && sameBinding(before, after) ? destination : null;
      } catch {
        return null;
      }
    };

    try {
      return await Promise.race([perform(), stopped]);
    } finally {
      clearTimeout(timer);
      signal.removeEventListener('abort', stop);
    }
  }
}
