import { useReducer, useRef } from 'react';
import { AccessibilityInfo, ScrollView, StyleSheet, View, findNodeHandle } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { nativeLightTokens } from '@pinpop/design-system/native';

import { Button, Surface, Text } from '../../components/ui';
import {
  INITIAL_SHARE_TUTORIAL_REVIEW_STATE,
  reduceShareTutorialReview,
} from './share-tutorial-review-model';
import {
  ShareTutorialScreen,
  type ShareTutorialResultPreviewRenderer,
} from './share-tutorial-screen';
import { SHARE_TUTORIAL_PRODUCTION_SOCIAL_BACKGROUND } from './share-tutorial-production-social-background';

const styles = StyleSheet.create({
  card: {
    borderColor: nativeLightTokens.color.borderSubtle,
    borderRadius: nativeLightTokens.radius.lg,
    borderWidth: 1,
    gap: nativeLightTokens.spacing.lg,
    padding: nativeLightTokens.spacing.xl,
  },
  copy: {
    gap: nativeLightTokens.spacing.sm,
  },
  root: {
    flex: 1,
  },
  scroll: {
    flex: 1,
  },
  scrollContent: {
    flexGrow: 1,
    justifyContent: 'center',
    paddingHorizontal: nativeLightTokens.spacing.lg,
  },
});

export interface ShareTutorialReviewHarnessProps {
  readonly renderResultPreview: ShareTutorialResultPreviewRenderer;
}

/** Development-only host. Product navigation and completion meaning intentionally stay outside. */
export function ShareTutorialReviewHarness({
  renderResultPreview,
}: ShareTutorialReviewHarnessProps) {
  const [state, dispatch] = useReducer(
    reduceShareTutorialReview,
    INITIAL_SHARE_TUTORIAL_REVIEW_STATE,
  );
  const returnHeadingRef = useRef<View>(null);
  const returnFocusSentRef = useRef(false);
  const insets = useSafeAreaInsets();

  const focusReturnHeading = () => {
    if (state.mode !== 'READY_TO_RESTART') {
      return;
    }
    if (returnFocusSentRef.current) {
      return;
    }
    const target = findNodeHandle(returnHeadingRef.current);
    if (target !== null) {
      returnFocusSentRef.current = true;
      AccessibilityInfo.setAccessibilityFocus(target);
    }
  };

  if (state.mode === 'PRESENTING') {
    return (
      <ShareTutorialScreen
        key={state.session}
        onExit={() => dispatch({ type: 'EXIT_PRESENTATION' })}
        renderResultPreview={renderResultPreview}
        socialBackground={SHARE_TUTORIAL_PRODUCTION_SOCIAL_BACKGROUND}
      />
    );
  }

  return (
    <Surface style={styles.root} variant="canvas">
      <ScrollView
        contentContainerStyle={[
          styles.scrollContent,
          {
            paddingBottom: Math.max(insets.bottom, nativeLightTokens.spacing.lg),
            paddingTop: Math.max(insets.top, nativeLightTokens.spacing.lg),
          },
        ]}
        showsVerticalScrollIndicator={false}
        style={styles.scroll}
      >
        <Surface style={styles.card}>
          <View
            ref={returnHeadingRef}
            accessible
            accessibilityLabel="공유 튜토리얼 검토 화면. 연습 화면을 닫았습니다. 새 상태로 다시 실행할 수 있어요."
            accessibilityRole="header"
            onLayout={focusReturnHeading}
            style={styles.copy}
            testID="share-tutorial-review-return-heading"
          >
            <Text color="successContent" textRole="caption">
              DEVELOPMENT REVIEW
            </Text>
            <Text textRole="title">연습 화면을 닫았습니다</Text>
            <Text color="contentSecondary" textRole="body">
              제품 화면으로 이동하지 않는 검토용 대기 화면입니다. 새 상태로 다시 실행할 수 있어요.
            </Text>
          </View>
          <Button
            accessibilityLabel="공유 튜토리얼 검토 다시 시작"
            label="다시 시작"
            onPress={() => {
              returnFocusSentRef.current = false;
              dispatch({ type: 'RESTART_PRESENTATION' });
            }}
            size="lg"
            testID="share-tutorial-review-restart"
          />
        </Surface>
      </ScrollView>
    </Surface>
  );
}
