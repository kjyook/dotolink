/**
 * PP-121 R24. Bottom Navigation의 destination 계약입니다. 중앙 extraction action을 위한
 * 세 번째 visual slot은 destination collection에 포함하지 않습니다.
 */
export interface PrimaryNavigationItem {
  readonly label: string;
  readonly href: string;
  readonly visualSlot: 1 | 2 | 4 | 5;
  readonly icon: 'map' | 'archive' | 'flag' | 'user';
}

export const PRIMARY_NAVIGATION_ITEMS: readonly PrimaryNavigationItem[] = [
  { label: '지도', href: '/', visualSlot: 1, icon: 'map' },
  { label: '보관함', href: '/archive', visualSlot: 2, icon: 'archive' },
  { label: '일정', href: '/queue', visualSlot: 4, icon: 'flag' },
  { label: '내 정보', href: '/me', visualSlot: 5, icon: 'user' },
];

export const PRIMARY_NAVIGATION_LABEL = '주요 메뉴';

/**
 * R10. content reservation은 실제 bar와 **같은 단위**로 계산해야 합니다. bar 높이는
 * `min-h-18`(Tailwind `--spacing: .25rem` × 18 = 4.5rem)과 `border-t`(1px)로 정해지고
 * 문서에는 루트 `font-size` 고정이 없으므로 bar는 사용자 글꼴 설정에 비례해 커집니다.
 * 예약을 절대 px로 굳히면 글꼴을 키웠을 때 bar만 커져 content 하단이 가려집니다.
 *
 * 아래 값은 두 utility class를 미러링한 것입니다. Tailwind class 자체는 정적으로 해석돼야
 * 하므로 `bottom-navigation.tsx`가 리터럴로 유지하고, 두 곳이 조용히 어긋나지 않도록
 * test가 렌더된 markup에서 같은 class를 함께 단정합니다.
 */
export const NAVIGATION_TARGET_CLASS = 'min-h-18';
export const NAVIGATION_BORDER_CLASS = 'border-t';
export const NAVIGATION_TARGET_REM = 4.5;
export const NAVIGATION_BORDER_PX = 1;
export const NAVIGATION_BAR_HEIGHT = `${NAVIGATION_TARGET_REM}rem + ${NAVIGATION_BORDER_PX}px`;

/**
 * 중앙 action은 72px target을 bar top에서 19px 위로 띄웁니다. 따라서 action이 있는 shell은
 * bar 72px + border 1px + raised overflow 19px의 full 92px footprint를 예약해야 마지막 content와
 * 지도 attribution을 가리지 않습니다.
 */
export const NAVIGATION_ACTION_FOOTPRINT_REM = 4.5;
export const NAVIGATION_RAISED_ACTION_OFFSET_PX = 19;
export const NAVIGATION_BAR_HEIGHT_WITH_ACTION = `${NAVIGATION_ACTION_FOOTPRINT_REM}rem + ${NAVIGATION_BORDER_PX + NAVIGATION_RAISED_ACTION_OFFSET_PX}px`;

export function getNavigationBarHeight(hasExtractionAction: boolean): string {
  return hasExtractionAction ? NAVIGATION_BAR_HEIGHT_WITH_ACTION : NAVIGATION_BAR_HEIGHT;
}

/**
 * R14. URL Preview와 장소 상세는 primary navigation이 아닌 secondary flow이므로 Bottom
 * Navigation과 그 content reservation을 표시하지 않습니다.
 */
const NAVIGATION_FREE_PATHNAMES: readonly string[] = ['/url-preview', '/place-candidate-selection'];

export function shouldShowPrimaryNavigation(pathname: string): boolean {
  if (pathname !== '/archive' && pathname.startsWith('/archive/')) return false;
  return !NAVIGATION_FREE_PATHNAMES.some(
    (candidate) => pathname === candidate || pathname.startsWith(`${candidate}/`),
  );
}

/**
 * R13. 현재 route 하나에만 `aria-current="page"`를 둡니다.
 */
export function isCurrentNavigationItem(item: PrimaryNavigationItem, pathname: string): boolean {
  if (item.href === '/') {
    return pathname === '/';
  }
  return pathname === item.href || pathname.startsWith(`${item.href}/`);
}
