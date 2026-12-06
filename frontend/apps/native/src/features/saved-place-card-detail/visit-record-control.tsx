import { Alert, View } from 'react-native';
import { Button, Text } from '../../components/ui';
import type { VisitRecordPresentation } from './visit-record-controller';
import { translateText } from '../../components/ui/localization';

export function VisitRecordControl({
  state,
  enabled,
  onRecord,
}: {
  readonly state?: VisitRecordPresentation;
  readonly enabled: boolean;
  readonly onRecord?: () => void;
}) {
  if (!state || !onRecord) return null;
  const retry = state.phase === 'retry';
  return (
    <View style={{ gap: 8, width: '100%' }}>
      {state.message && (
        <Text accessibilityLiveRegion="polite" color="contentSecondary">
          {state.message}
        </Text>
      )}
      <Button
        label={
          state.phase === 'pending'
            ? '방문 기록 확인 중'
            : retry
              ? '같은 요청으로 방문 기록 확인'
              : '방문 완료 기록하기'
        }
        variant="secondary"
        disabled={!enabled || state.phase === 'pending'}
        onPress={() => {
          if (retry) {
            onRecord();
            return;
          }
          Alert.alert(
            translateText('방문을 완료했나요?'),
            translateText(
              '직접 기록한 방문이며 GPS 인증은 아니에요. 직접 입력한 장소도 기록할 수 있고, 보상은 카카오 장소만 대상이에요.',
            ),
            [
              { text: translateText('취소'), style: 'cancel' },
              { text: translateText('방문 완료'), onPress: onRecord },
            ],
          );
        }}
      />
    </View>
  );
}
