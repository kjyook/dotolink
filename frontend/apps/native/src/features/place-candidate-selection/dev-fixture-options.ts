import type { NativePlaceResolutionDevFixtureId } from './dev-fixtures';

export interface NativePlaceResolutionDevFixtureOption {
  readonly id: NativePlaceResolutionDevFixtureId;
  readonly label: string;
}

export const NATIVE_PLACE_RESOLUTION_DEV_FIXTURE_OPTIONS: readonly NativePlaceResolutionDevFixtureOption[] =
  [
    { id: 'ready', label: '선택 가능한 결과' },
    { id: 'partial', label: '일부 결과' },
    { id: 'no-places', label: '후보 미확인' },
    { id: 'failed', label: '요청 실패' },
  ];
