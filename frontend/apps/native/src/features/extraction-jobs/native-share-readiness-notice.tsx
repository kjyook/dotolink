import { StyleSheet, View } from 'react-native';
import { Button, Text } from '../../components/ui';
import { translateText } from '../../components/ui/localization';
import { myRoomColors } from '../../components/ui/my-room-colors';
import type { NativeShareGrantRegistrationController } from './use-native-share-grant-registration';

/** First preparation and failures are shown; re-checking an already ready grant stays quiet. */
export function shareReadinessNoticeVisible(registration: NativeShareGrantRegistrationController): boolean {
  return registration.status === 'unavailable' || (registration.status === 'preparing' && registration.revalidating !== true);
}

export function NativeShareReadinessNotice({ registration }: { readonly registration: NativeShareGrantRegistrationController }) {
  if (!shareReadinessNoticeVisible(registration)) return null;
  const preparing = registration.status === 'preparing';
  return (
    <View style={styles.notice} accessibilityLiveRegion="polite" testID="native-share-readiness">
      <Text style={styles.copy}>{preparing ? '공유 기능을 준비하고 있어요' : '공유 준비를 마치지 못했어요'}</Text>
      {!preparing && registration.diagnosticCode ? (
        <View accessible accessibilityLabel={translateText(`진단 코드 ${registration.diagnosticCode}. 문의 시 진단 코드를 알려 주세요.`)}
          testID="native-share-readiness-diagnostic">
          <Text style={styles.diagnostic} selectable>{`진단 코드 ${registration.diagnosticCode}`}</Text>
          <Text style={styles.diagnostic}>문의 시 진단 코드를 알려 주세요.</Text>
        </View>
      ) : null}
      {!preparing && registration.canRetry ? <Button label="다시 시도" variant="secondary" onPress={registration.retry} /> : null}
    </View>
  );
}

const styles = StyleSheet.create({
  notice: { marginHorizontal: 20, marginVertical: 8, padding: 12, borderRadius: 12, gap: 8, backgroundColor: myRoomColors.paper },
  copy: { color: myRoomColors.ink, fontSize: 13, lineHeight: 20 },
  diagnostic: { color: myRoomColors.ink, fontSize: 12, lineHeight: 18, opacity: 0.8 },
});
