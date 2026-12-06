import { Segmented } from './schedule-ui';

export function CreationMethodTabs({ selected, disabled, onSelect }: {
  selected: 'recommendation' | 'manual'; disabled: boolean;
  onSelect: (method: 'recommendation' | 'manual') => void;
}) {
  return <Segmented options={[['recommendation', '추천받기'], ['manual', '직접 고르기']]} selected={selected}
    disabled={disabled} onSelect={onSelect} testIDPrefix="creation-method-" height={38} />;
}
