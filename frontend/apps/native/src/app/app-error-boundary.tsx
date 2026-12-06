import { Component, type ErrorInfo, type ReactNode } from 'react';
import { StyleSheet, View } from 'react-native';
import { nativeLightTokens } from '@pinpop/design-system/native';

import { Button, Surface, Text } from '../components/ui';

/**
 * PP-108 R24, R29, AC11. Native root의 app error boundary입니다. 하위 render가 실패하면
 * 안전한 한국어 문구와 retry action만 제공하고 raw Error message/stack, digest를 화면,
 * accessibility tree 또는 새 log sink에 넣지 않습니다.
 */
const FALLBACK_TITLE = '화면을 표시하지 못했습니다';
const FALLBACK_DESCRIPTION = '잠시 후 다시 시도해 주세요.';
const RETRY_LABEL = '다시 시도';

const styles = StyleSheet.create({
  content: {
    alignItems: 'center',
    gap: nativeLightTokens.spacing.md,
  },
  root: {
    flex: 1,
    justifyContent: 'center',
    padding: nativeLightTokens.spacing.lg,
  },
});

interface AppErrorBoundaryState {
  readonly hasError: boolean;
}

export class AppErrorBoundary extends Component<
  { readonly children: ReactNode },
  AppErrorBoundaryState
> {
  state: AppErrorBoundaryState = { hasError: false };

  static getDerivedStateFromError(): AppErrorBoundaryState {
    return { hasError: true };
  }

  // R29: raw Error와 stack을 새 sink로 내보내지 않습니다. 이 spec은 error monitoring을
  // 도입하지 않으므로 boundary는 상태 전환만 담당합니다.
  componentDidCatch(_error: Error, _info: ErrorInfo): void {
    return;
  }

  private readonly handleRetry = () => {
    this.setState({ hasError: false });
  };

  render(): ReactNode {
    if (!this.state.hasError) {
      return this.props.children;
    }

    return (
      <Surface style={styles.root} variant="canvas">
        <View accessibilityRole="alert" style={styles.content}>
          <Text accessibilityRole="header" textRole="title">
            {FALLBACK_TITLE}
          </Text>
          <Text color="contentSecondary">{FALLBACK_DESCRIPTION}</Text>
          <Button label={RETRY_LABEL} variant="primary" onPress={this.handleRetry} />
        </View>
      </Surface>
    );
  }
}
