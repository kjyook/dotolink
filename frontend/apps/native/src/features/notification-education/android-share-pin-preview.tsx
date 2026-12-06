import { StyleSheet, View } from 'react-native';
import { nativeLightTokens as tokens } from '@pinpop/design-system/native';
import { Text } from '../../components/ui';
import { EducationVideo } from './education-video';

export function AndroidSharePinPreview({
  active,
  measuring,
  reducedMotion,
}: {
  readonly active: boolean;
  readonly measuring: boolean;
  readonly reducedMotion: boolean;
}) {
  return (
    <View style={styles.preview} testID="android-share-pin-preview">
      <View style={styles.video}>
        {!measuring ? (
          <EducationVideo kind="galaxyShare" active={active} reducedMotion={reducedMotion} />
        ) : null}
      </View>
      <Text style={styles.caption} accessibilityRole="header">갤럭시 공유 메뉴에서 즐겨찾기</Text>
      <Text style={styles.step}>1. 링크를 공유할 수 있는 앱에서 ‘공유’를 눌러요.</Text>
      <Text style={styles.step}>2. 아래 앱 줄을 왼쪽으로 끝까지 밀고 ‘더보기’를 눌러요.</Text>
      <Text style={styles.step}>3. 오른쪽 위 연필 아이콘을 눌러요.</Text>
      <Text style={styles.step}>4. 도토링크를 선택하고 ‘완료’를 눌러요. 이제 공유 메뉴에서 도토링크를 바로 찾을 수 있어요.</Text>
      <Text style={styles.hint}>
        다른 Android 기기에서는 도토링크를 길게 눌러 ‘고정’ 메뉴가 보이면 선택해요. 고정 메뉴가 없으면 공유 목록에서 도토링크를 선택해 주세요.
      </Text>
    </View>
  );
}

const styles = StyleSheet.create({
  preview: { width: '100%', gap: 8 },
  video: {
    width: '100%',
    height: 350,
    borderRadius: 16,
    overflow: 'hidden',
    backgroundColor: tokens.color.canvas,
  },
  caption: { fontSize: 14, fontWeight: '700', color: tokens.color.primary },
  step: { fontSize: 14, lineHeight: 21 },
  hint: { fontSize: 12, lineHeight: 18, color: tokens.color.contentSecondary },
});
