const SHARE_TTL_MS = 15 * 60_000;

export interface AndroidNaverImportEntry {
  readonly url: string;
  readonly revision: number;
  readonly owner: number | null;
  readonly createdAt: number;
}

export function isNaverShareSource(url: string): boolean {
  try {
    const source = new URL(url);
    return source.protocol === 'https:' && ['naver.me', 'map.naver.com', 'pages.map.naver.com'].includes(source.hostname);
  } catch { return false; }
}

export function advanceAndroidNaverOwner(previous: number | null, owner: number | null,
  profile: string | undefined, authPhase: string): { owner: number | null } | null {
  if (['logging-out', 'preparing-withdrawal', 'withdrawal-confirmation', 'withdrawing',
    'deletion-pending', 'storage-unavailable', 'terminal-error', 'retryable-error'].includes(authPhase)) return null;
  if (previous !== null && previous !== owner) return null;
  return owner === null || profile === 'NAVER_V1' ? { owner } : null;
}

export function bindAndroidNaverShare(entry: AndroidNaverImportEntry, owner: number | null,
  profile: string | undefined, authPhase: string, now = Date.now()): AndroidNaverImportEntry | null {
  if (now < entry.createdAt || now - entry.createdAt >= SHARE_TTL_MS) return null;
  const binding = advanceAndroidNaverOwner(entry.owner, owner, profile, authPhase);
  return binding === null ? null : binding.owner === entry.owner ? entry : { ...entry, owner: binding.owner };
}
