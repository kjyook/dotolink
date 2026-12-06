import type { MentorDemoMapPinPresentation } from '@pinpop/shared';
import { useEffect, useRef, useState } from 'react';
import { AccessibilityInfo, Image, InteractionManager, StyleSheet, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { nativeLightTokens } from '@pinpop/design-system/native';

import { Button, Surface, Text } from '../../components/ui';
import favoriteAcorn from '../../../assets/map-theme/pinpop-favorite-acorn-painted-v3.png';
import defaultPlaceholder from '../../../assets/map-theme/default-placeholder.png';
import { translateText } from '../../components/ui/localization';

const styles = StyleSheet.create({
  card: {
    gap: nativeLightTokens.spacing.md,
    marginTop: nativeLightTokens.spacing.xl,
    padding: nativeLightTokens.spacing.lg,
  },
  copy: {
    marginTop: nativeLightTokens.spacing.sm,
  },
  image: {
    height: 144,
    width: 144,
  },
  media: {
    alignItems: 'center',
    backgroundColor: nativeLightTokens.color.surface,
    borderRadius: nativeLightTokens.radius.md,
    justifyContent: 'center',
    minHeight: 176,
  },
  primitive: {
    alignItems: 'center',
    backgroundColor: nativeLightTokens.color.primary,
    borderColor: nativeLightTokens.color.borderSubtle,
    borderRadius: 48,
    borderWidth: 4,
    height: 96,
    justifyContent: 'center',
    width: 96,
  },
  root: {
    backgroundColor: nativeLightTokens.color.canvas,
    flex: 1,
    paddingHorizontal: nativeLightTokens.spacing.lg,
    paddingTop: nativeLightTokens.spacing.xl,
  },
  returnAction: {
    marginTop: nativeLightTokens.spacing.lg,
  },
});

export function mentorDemoCandidateBottomPadding(bottomInset: number): number {
  return Math.max(bottomInset, nativeLightTokens.spacing.xl);
}

export function MentorDemoPlaceCandidateScreen({
  pin,
  onReturnToMap,
}: {
  readonly pin: MentorDemoMapPinPresentation;
  readonly onReturnToMap: () => void;
}) {
  const insets = useSafeAreaInsets();
  const headingRef = useRef<View>(null);
  const [media, setMedia] = useState<'selected' | 'placeholder' | 'primitive'>('selected');

  useEffect(() => {
    const task = InteractionManager.runAfterInteractions(() => {
      if (headingRef.current !== null) {
        AccessibilityInfo.sendAccessibilityEvent(headingRef.current, 'focus');
      }
    });
    return () => task.cancel();
  }, []);

  const imageSource = media === 'selected' ? favoriteAcorn : defaultPlaceholder;

  return (
    <View
      style={[styles.root, { paddingBottom: mentorDemoCandidateBottomPadding(insets.bottom) }]}
      testID="mentor-demo-place-candidate"
    >
      <View ref={headingRef} accessible accessibilityRole="header">
        <Text textRole="title">찜한 장소</Text>
      </View>
      <Text color="contentSecondary" style={styles.copy} textRole="body">
        지도에서 선택한 장소를 확인해 보세요.
      </Text>

      <Surface accessibilityLabel={`${pin.displayName} ${translateText('선택 정보')}`} style={styles.card}>
        <View style={styles.media}>
          {media === 'primitive' ? (
            <View aria-hidden style={styles.primitive} testID="mentor-demo-thumbnail-primitive">
              <Text color="onPrimary" textRole="title">
                P
              </Text>
            </View>
          ) : (
            <Image
              accessible={false}
              source={imageSource}
              resizeMode="contain"
              style={styles.image}
              testID={`mentor-demo-thumbnail-${media}`}
              onError={() =>
                setMedia((current) => (current === 'selected' ? 'placeholder' : 'primitive'))
              }
            />
          )}
        </View>
        <Text accessibilityRole="header" textRole="title" translate={false}>
          {pin.displayName}
        </Text>
        <Text color="contentSecondary" textRole="body">
          이 시연 선택은 현재 앱 메모리에만 남으며 저장되지 않습니다.
        </Text>
      </Surface>

      <View style={styles.returnAction}>
        <Button label="지도로 돌아가기" onPress={onReturnToMap} size="lg" />
      </View>
    </View>
  );
}
