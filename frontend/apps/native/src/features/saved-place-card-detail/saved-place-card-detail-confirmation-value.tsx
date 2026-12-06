import { StyleSheet, View, type StyleProp, type TextStyle, type ViewStyle } from 'react-native';
import { Text } from '../../components/ui';
import { translateText } from '../../components/ui/localization';
import { displayCellValue } from './display-content';
import {
  formatSavedPlaceCardDetailConfirmationIndicator,
  type SavedPlaceCardDetailGridCell,
} from '@pinpop/shared/saved-place-card-detail-client';

export function DetailConfirmationValue({ cell, serverText, style, containerStyle }: {
  readonly cell: SavedPlaceCardDetailGridCell;
  /** 값이 서버가 준 문장이면 참. 그런 값은 표시 언어로 바꾸지 않는다. */
  readonly serverText: boolean;
  readonly style: StyleProp<TextStyle>;
  readonly containerStyle?: StyleProp<ViewStyle>;
}) {
  const progress = cell.confirmationProgress;
  if (progress === null) return <Text style={style} translate={false}>{displayCellValue(cell.value, serverText)}</Text>;
  const { label, dots } = formatSavedPlaceCardDetailConfirmationIndicator(progress);
  return (
    <View style={containerStyle}>
      <Text
        accessible
        accessibilityLiveRegion="none"
        accessibilityLabel={translateText(label)}
        style={[style, styles.indicator]}
      >
        {label}{dots}
      </Text>
    </View>
  );
}

const styles = StyleSheet.create({
  indicator: { flexShrink: 1, minWidth: 80 },
});
