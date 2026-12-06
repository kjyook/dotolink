import type { NativeDevFixtureId } from './dev-fixtures';

export interface NativeDevFixtureOption {
  readonly id: NativeDevFixtureId;
  readonly label: string;
}

export const NATIVE_DEV_FIXTURE_OPTIONS: readonly NativeDevFixtureOption[] = [
  { id: 'ready-one', label: '후보 1개' },
  { id: 'ready-five', label: '후보 5개' },
  { id: 'ready-ten', label: '후보 10개' },
  { id: 'source-disabled', label: 'Provider off' },
  { id: 'cleanup-failed', label: '정리 실패' },
  { id: 'extraction-timeout', label: '추출 timeout' },
  { id: 'no-candidate', label: '후보 없음' },
  { id: 'caption-missing', label: 'Caption 없음' },
];
