import { StyleSheet, View } from 'react-native';
import { myRoomColors } from './my-room-colors';

export function ListSeparator() {
  return <View testID="list-separator" style={styles.line} accessible={false} />;
}

const styles = StyleSheet.create({
  line: { alignSelf: 'stretch', height: StyleSheet.hairlineWidth, backgroundColor: myRoomColors.line },
});
