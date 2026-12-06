import { useEffect, useRef, useState } from 'react';
import { StyleSheet, View, useWindowDimensions } from 'react-native';
import { Image } from 'expo-image';
import { Text } from '../../components/ui';
import { myRoomColors } from '../../components/ui/my-room-colors';
import { translateText } from '../../components/ui/localization';

/** Only confirmed completion copy belongs in a transient toast. Recovery stays in HomeNotice. */
export function myRoomToastMessage(message: string | null): string | null {
  if (message === '오늘의 접속 보상 5도토리를 받았어요.') return '오늘의 접속 보상 (5도토리)';
  const reward = message?.match(/^(\d+)도토리를 받았어요\.$/);
  if (reward) return `퀘스트 보상 (${reward[1]}도토리)`;
  if (message === '새로운 모습으로 저장했어요.') return '새로운 모습으로 저장했어요';
  if (message === '이미 받은 보상이에요. 추가 지급은 없어요.') return '이미 받은 보상이에요';
  return null;
}

/** Figma 5641:4558. The timer belongs to the notification event, never to a rerender. */
export function MyRoomToast({
  message,
  revision,
  active,
}: {
  message: string | null;
  revision: number;
  active: boolean;
}) {
  const [visible, setVisible] = useState(false);
  const activeRef = useRef(active);
  activeRef.current = active;
  const { fontScale, width } = useWindowDimensions();
  // Expand the original artwork uniformly for larger system text; never stretch its SVG paths.
  const scale = Math.min(Math.max(1, fontScale), Math.max(1, (width - 48) / 224));
  useEffect(() => {
    setVisible(Boolean(message) && activeRef.current);
    if (!message || !activeRef.current) return;
    const timer = globalThis.setTimeout(() => setVisible(false), 3_000);
    return () => globalThis.clearTimeout(timer);
  }, [message, revision]);
  useEffect(() => {
    // Returning to a retained screen must not replay an old completion.
    if (!active) setVisible(false);
  }, [active]);
  if (!active || !visible || !message) return null;
  return (
    <View pointerEvents="none" style={s.slot}>
      <View
        testID="my-room-sign-toast"
        accessible
        accessibilityLabel={translateText(message)}
        accessibilityLiveRegion="polite"
        accessibilityRole="text"
        style={[s.sign, { width: 224 * scale, minHeight: 64 * scale, paddingTop: 12 * scale }]}
      >
        <Image
          source={require('../../../assets/my-page-ui/toast-sign.svg')}
          // The exported SVG includes the original 3.5px side overflow and 8.526px shadow.
          style={{
            position: 'absolute',
            left: -3.5 * scale,
            top: 0,
            width: 231.01 * scale,
            height: 72.526 * scale,
          }}
          contentFit="contain"
          accessible={false}
        />
        <Text maxFontSizeMultiplier={scale} style={[s.message, { width: 192 * scale }]}>
          {message}
        </Text>
      </View>
    </View>
  );
}

const s = StyleSheet.create({
  slot: { alignItems: 'center' },
  sign: { alignItems: 'center', justifyContent: 'center' },
  message: {
    color: myRoomColors.ink,
    fontSize: 15,
    lineHeight: 23,
    fontWeight: '700',
    letterSpacing: -0.35,
    textAlign: 'center',
  },
});
