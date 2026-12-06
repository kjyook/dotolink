import {
  IOS_RELEASE_POLICY_PATH,
  parseClientReleasePolicy,
  type ClientReleasePolicy,
} from '@pinpop/shared';

export type PolicyFetch = (input: string, init: RequestInit) => Promise<Response>;
/** The supplied origin has already passed Native's origin validation. Never uses the auth requester. */
export async function requestClientReleasePolicy(
  origin: string,
  fetcher: PolicyFetch,
  signal: AbortSignal,
): Promise<ClientReleasePolicy> {
  const response = await fetcher(origin + IOS_RELEASE_POLICY_PATH, {
    method: 'GET',
    credentials: 'omit',
    redirect: 'error',
    cache: 'no-store',
    headers: { Accept: 'application/json' },
    signal,
  });
  if (
    response.status !== 200 ||
    response.redirected ||
    response.headers.get('content-type')?.split(';')[0]?.trim().toLowerCase() !== 'application/json'
  ) {
    void response.body?.cancel().catch(() => undefined);
    throw new Error('invalid_policy');
  }
  const declared = response.headers.get('content-length');
  if (declared !== null && (!/^[0-9]+$/.test(declared) || Number(declared) > 4096)) {
    void response.body?.cancel().catch(() => undefined);
    throw new Error('invalid_policy');
  }
  const reader = response.body?.getReader();
  if (!reader) throw new Error('invalid_policy');
  const bytes = new Uint8Array(4096);
  let length = 0;
  try {
    while (true) {
      const part = await reader.read();
      if (signal.aborted) throw new Error('timeout');
      if (part.done) break;
      if (length + part.value.byteLength > bytes.length) throw new Error('invalid_policy');
      bytes.set(part.value, length);
      length += part.value.byteLength;
    }
    const policy = parseClientReleasePolicy(
      JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(bytes.subarray(0, length))),
    );
    if (!policy) throw new Error('invalid_policy');
    return policy;
  } finally {
    void reader.cancel().catch(() => undefined);
    reader.releaseLock();
  }
}
