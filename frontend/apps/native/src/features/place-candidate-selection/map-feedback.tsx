import { Pressable, StyleSheet, View } from 'react-native';
import { Text } from '../../components/ui';
import { DirectFindIcon } from './direct-find-icon';
import { directFindColors as c } from './direct-find-theme';
import { translateText } from '../../components/ui/localization';

export function MapFeedback({
  loading = false,
  location = false,
  onRetry,
}: {
  loading?: boolean;
  location?: boolean;
  onRetry?: () => void;
}) {
  return (
    <View style={s.root} accessibilityLiveRegion="polite">
      <DirectFindIcon name={loading ? 'refresh' : 'map'} />
      <Text style={s.title}>
        {loading ? '지도를 불러오는 중이에요' : '지도를 표시하지 못했어요'}
      </Text>
      <Text style={s.description}>
        {location
          ? '주소 검색 결과를 선택하고 위치를 확인할 수 있어요'
          : '아래 검색 결과에서 계속 선택할 수 있어요'}
      </Text>
      {!loading && onRetry && (
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={translateText('지도 다시 불러오기')}
          onPress={onRetry}
          hitSlop={8}
          style={s.retry}
        >
          <Text style={s.retryLabel}>지도 다시 불러오기</Text>
        </Pressable>
      )}
    </View>
  );
}
const s = StyleSheet.create({
  root: {
    flex: 1,
    alignSelf: 'stretch',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 10,
    padding: 20,
    backgroundColor: c.page,
  },
  title: {
    fontSize: 16,
    lineHeight: 22,
    fontWeight: '700',
    color: c.textPrimary,
    textAlign: 'center',
  },
  description: { fontSize: 13, lineHeight: 20, color: c.textSecondary, textAlign: 'center' },
  retry: { minHeight: 28, justifyContent: 'center' },
  retryLabel: { fontSize: 14, lineHeight: 20, fontWeight: '700', color: c.primary },
});
