import { CheckboxMark } from '../../components/ui/checkbox-mark';
import { Pressable, StyleSheet, View } from 'react-native';
import { Text } from '../../components/ui';
import { homeColors } from './home-ui';
import { translateText } from '../../components/ui/localization';

/** Category and ownership are independent: checking ownership keeps the active category visible. */
export function HomeCatalogFilters({
  category,
  ownedOnly,
  onCategory,
  onOwnedOnly,
  disabled = false,
}: {
  readonly category: 'BODY' | 'OUTFIT' | 'THEME';
  readonly ownedOnly: boolean;
  readonly onCategory: (category: 'BODY' | 'OUTFIT') => void;
  readonly onOwnedOnly: () => void;
  readonly disabled?: boolean;
}) {
  const squirrel = category === 'BODY' || category === 'OUTFIT';
  return (
    <View style={s.row} testID="home-catalog-filters">
      {squirrel ? (
        <View style={s.segment}>
          {(['BODY', 'OUTFIT'] as const).map((value) => (
            <Pressable
              key={value}
              accessibilityRole="tab"
              accessibilityLabel={translateText(value === 'BODY' ? '몸색' : '의상')}
              accessibilityState={{ selected: category === value, disabled }}
              disabled={disabled}
              onPress={() => onCategory(value)}
              style={s.target}
            >
              <View style={[s.option, category === value && s.selected]}>
                <Text style={[s.label, category === value && s.selectedLabel]}>
                  {value === 'BODY' ? '몸색' : '의상'}
                </Text>
              </View>
            </Pressable>
          ))}
        </View>
      ) : (
        <Text style={s.label}>전체</Text>
      )}
      <Pressable
        accessibilityRole="checkbox"
        accessibilityLabel={translateText('내 것만')}
        accessibilityState={{ checked: ownedOnly, disabled }}
        disabled={disabled}
        onPress={onOwnedOnly}
        style={s.ownedTarget}
      >
        <View style={[s.owned, ownedOnly && s.ownedSelected]}>
          <CheckboxMark checked={ownedOnly} disabled={disabled} />
          <Text style={[s.label, ownedOnly && s.selectedLabel]}>내 것만</Text>
        </View>
      </Pressable>
    </View>
  );
}
const s = StyleSheet.create({
  row: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    alignItems: 'center',
    justifyContent: 'space-between',
    gap: 12,
    paddingHorizontal: 24,
    marginHorizontal: -16,
    paddingBottom: 0,
    backgroundColor: homeColors.surface,
  },
  segment: {
    flexDirection: 'row',
    paddingHorizontal: 4,
    borderRadius: 16,
    backgroundColor: homeColors.page,
    flexShrink: 1,
  },
  target: { minHeight: 44, minWidth: 74, justifyContent: 'center', flexShrink: 1 },
  option: {
    minHeight: 36,
    paddingVertical: 8,
    paddingHorizontal: 12,
    alignItems: 'center',
    justifyContent: 'center',
    borderRadius: 12,
  },
  selected: { backgroundColor: homeColors.surface },
  label: { color: homeColors.textSecondary, fontSize: 13, lineHeight: 18, fontWeight: '700' },
  selectedLabel: { color: homeColors.brand },
  ownedTarget: { minHeight: 44, justifyContent: 'center' },
  owned: {
    minWidth: 102,
    minHeight: 40,
    paddingHorizontal: 12,
    paddingVertical: 8,
    borderRadius: 999,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 8,
  },
  ownedSelected: { backgroundColor: homeColors.accentSoft },
  check: {
    width: 18,
    height: 18,
    borderRadius: 6,
    borderWidth: 1.2,
    borderColor: homeColors.borderSubtle,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: homeColors.surface,
  },
  checked: { backgroundColor: homeColors.brand, borderColor: homeColors.brand },
});
