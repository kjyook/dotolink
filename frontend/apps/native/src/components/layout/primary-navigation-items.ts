import type { PrimaryRoute } from '../../app/primary-route';

/** Four destinations surround the raised map-home button. */
export interface PrimaryNavigationItem {
  readonly label: string;
  readonly route: PrimaryRoute;
  readonly visualSlot: 1 | 2 | 4 | 5;
  readonly icon: 'archive' | 'flag' | 'users' | 'user';
}

export const PRIMARY_NAVIGATION_ITEMS: readonly PrimaryNavigationItem[] = [
  { label: '보관함', route: 'archive', visualSlot: 1, icon: 'archive' },
  { label: '일정', route: 'queue', visualSlot: 2, icon: 'flag' },
  { label: '마을', route: 'community', visualSlot: 4, icon: 'users' },
  { label: '마이룸', route: 'me', visualSlot: 5, icon: 'user' },
];

export const PRIMARY_NAVIGATION_LABEL = '주요 메뉴';

/** R12. 각 target은 최소 44x44dp입니다. */
export const MINIMUM_NAVIGATION_TARGET = 44;

/** 72dp FAB의 시각적 돌출 높이입니다. 본문에 별도 19dp 여백을 예약하지 않습니다. */
export const RAISED_NAVIGATION_ACTION_OFFSET = 19;

/** R9. 480dp를 넘는 화면에서 primary content와 navigation을 중앙 정렬합니다. */
export const BOUNDED_SHELL_MAX_WIDTH = 480;
