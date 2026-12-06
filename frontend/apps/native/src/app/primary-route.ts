/**
 * PP-108 R19, R22. Native primary route는 기존 `MAP | URL_PREVIEW` secondary validation
 * flow와 분리된 별도 state입니다. 초기 primary 화면은 map이며 새 navigation library를
 * 사용하지 않습니다.
 */
export const PRIMARY_ROUTES = ['map', 'archive', 'queue', 'community', 'me'] as const;
export type PrimaryRoute = (typeof PRIMARY_ROUTES)[number];

export const INITIAL_PRIMARY_ROUTE: PrimaryRoute = 'map';

export function selectPrimaryRoute(route: PrimaryRoute): PrimaryRoute {
  return route;
}
