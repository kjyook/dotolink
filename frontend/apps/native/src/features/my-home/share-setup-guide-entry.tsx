import type { Ref } from 'react';
import { Pressable, type View } from 'react-native';
import { nativeLightTokens as tokens } from '@pinpop/design-system/native';
import { Text } from '../../components/ui';
import { translateText } from '../../components/ui/localization';

/** The existing My Info fallback supplies this slot even when My Home is disabled. */
export function NativeShareSetupGuideEntry({
  entryRef,
  onPress,
}: {
  readonly entryRef?: Ref<View>;
  readonly onPress: () => void;
}) {
  return (
    <Pressable
      ref={entryRef}
      accessibilityRole="button"
      accessibilityLabel={translateText('공유 메뉴에 도토링크 추가하는 방법')}
      onPress={onPress}
      style={entryStyle}
      testID="my-info-share-setup-guide"
    >
      <Text textRole="label">안내 보기</Text>
      <Text color="contentSecondary">공유 메뉴에 도토링크 추가하는 방법</Text>
    </Pressable>
  );
}

const entryStyle = {
  minHeight: 44,
  gap: 4,
  padding: 16,
  borderRadius: 16,
  backgroundColor: tokens.color.surface,
};
