import { StyleSheet, View } from 'react-native';
import { nativeLightTokens } from '@pinpop/design-system/native';

import { Button, Surface, Text } from '../../components/ui';
import type { NativeNotificationRegistrationController } from './use-native-notification-registration';

const styles = StyleSheet.create({
  card: {
    borderColor: nativeLightTokens.color.borderSubtle,
    borderRadius: nativeLightTokens.radius.md,
    borderWidth: 1,
    gap: nativeLightTokens.spacing.md,
    padding: nativeLightTokens.spacing.lg,
  },
  copy: { gap: nativeLightTokens.spacing.xs },
});

export function ExtractionNotificationSettings({
  controller,
}: Readonly<{ controller: NativeNotificationRegistrationController }>) {
  const enabled = controller.status === 'enabled';
  const unavailable = controller.status === 'unavailable';
  const signedOut = controller.status === 'signed-out';
  const busy = controller.status === 'registering';
  const statusCopy = enabled
    ? '추출 진행·완료 알림을 받고 있어요.'
    : controller.status === 'denied'
      ? '알림 권한이 꺼져 있어요. iOS 설정에서 권한을 허용한 뒤 다시 시도해 주세요.'
      : controller.status === 'error'
        ? '알림 설정을 완료하지 못했어요. 잠시 후 다시 시도해 주세요.'
        : signedOut
          ? '로그인하면 추출 알림을 설정할 수 있어요.'
          : '앱을 닫아도 추출 진행과 완료 소식을 받을 수 있어요.';
  return (
    <Surface style={styles.card} testID="extraction-notification-settings">
      <View style={styles.copy}>
        <Text accessibilityRole="header" textRole="label">
          추출 알림
        </Text>
        <Text color="contentSecondary">{statusCopy}</Text>
      </View>
      <Button
        disabled={unavailable || signedOut || busy}
        label={busy ? '설정 중…' : enabled ? '추출 알림 끄기' : '추출 알림 받기'}
        onPress={enabled ? controller.disable : controller.enable}
      />
    </Surface>
  );
}
