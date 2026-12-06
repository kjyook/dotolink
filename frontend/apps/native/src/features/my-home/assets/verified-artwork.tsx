import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { AppState, Pressable, View, type StyleProp, type ViewStyle } from 'react-native';
import { Image } from 'expo-image';
import { Text } from '../../../components/ui';
import { nativeMyHomeArtworkCache } from './delivery-native';
import type { VerifiedArtwork } from './delivery-cache';
import { translateText } from '../../../components/ui/localization';

/** Only a visible tile/modal holds a public file lease. Labels and prices belong to its parent. */
export function VerifiedArtworkImage({
  id,
  active = true,
  style,
  contentFit = 'contain',
}: {
  readonly id: string;
  readonly active?: boolean;
  readonly style?: StyleProp<ViewStyle>;
  readonly contentFit?: 'cover' | 'contain';
}) {
  const [foreground, setForeground] = useState(AppState.currentState === 'active');
  useEffect(() => {
    const sub = AppState.addEventListener('change', (value) => setForeground(value === 'active'));
    return () => sub.remove();
  }, []);
  const visible = active && foreground;
  const [file, setFile] = useState<VerifiedArtwork | null>(null);
  const displayed = useRef<VerifiedArtwork | null>(null);
  const [failed, setFailed] = useState(false),
    [retry, setRetry] = useState(0);
  useLayoutEffect(() => {
    let stale = false,
      current: VerifiedArtwork | undefined;
    displayed.current = null;
    setFile(null);
    setFailed(false);
    if (visible) {
      void Promise.resolve()
        .then(() => nativeMyHomeArtworkCache().acquire(id, 1))
        .then(
          (value) => {
            if (stale) value.release();
            else {
              current = value;
              displayed.current = value;
              setFile(value);
            }
          },
          () => {
            if (!stale) setFailed(true);
          },
        );
    }
    return () => {
      stale = true;
      if (displayed.current === current) displayed.current = null;
      current?.release();
    };
  }, [id, visible, retry]);
  return (
    <View style={style}>
      {file && !failed ? (
        <Image
          source={{ uri: file.uri, cacheKey: file.key }}
          contentFit={contentFit}
          transition={0}
          cachePolicy="none"
          accessible={false}
          style={{ width: '100%', height: '100%' }}
          onError={() => {
            if (!visible || displayed.current !== file) return;
            displayed.current = null;
            file.release();
            setFile(null);
            setFailed(true);
          }}
        />
      ) : failed && visible ? (
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={translateText('상품 그림 다시 불러오기')}
          onPress={(event) => {
            event.stopPropagation();
            setRetry((value) => value + 1);
          }}
          style={{ flex: 1, minHeight: 44, alignItems: 'center', justifyContent: 'center' }}
        >
          <Text>그림 다시 불러오기</Text>
        </Pressable>
      ) : null}
    </View>
  );
}
