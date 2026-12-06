const INVALID_BROWSER_TARGET = Object.freeze(Object.create(null));

export function readSavedPlaceCardDetailBrowserTarget(
  location: Pick<Location, 'pathname' | 'search'>,
): unknown {
  if (location.search !== '') return INVALID_BROWSER_TARGET;
  const match = /^\/archive\/([^/]+)$/.exec(location.pathname);
  if (match === null) return INVALID_BROWSER_TARGET;
  try {
    return decodeURIComponent(match[1]!);
  } catch {
    return INVALID_BROWSER_TARGET;
  }
}
