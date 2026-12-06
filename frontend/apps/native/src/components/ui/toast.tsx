import { useEffect, useRef, useState, type Ref } from 'react';
import { Animated, StyleSheet, View } from 'react-native';
import { ToastIcon } from './toast-icon';
import { nativeLightTokens, nativePlaceCandidateTokens } from '@pinpop/design-system/native';
import { Text } from './text';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { AppOverlayPortal } from '../layout/app-overlay-layer';
import { useFeedbackPresence } from './feedback-motion';
import { feedbackTokens } from './feedback-tokens';
import { translateText } from './localization';

export interface ToastProps {
  readonly message: string;
  readonly tone?: 'success' | 'error';
  readonly top?: number;
  readonly toastRef?: Ref<View>;
  readonly accessibilityLabel?: string;
  readonly accessibilityHint?: string;
  readonly visible?: boolean;
  readonly active?: boolean;
  /** `false`면 `message`와 접근성 문구를 콘텐츠로 보고 번역하지 않는다. 기본값 `true`는 UI 문구로 보고 번역한다. */
  readonly translate?: boolean;
}

/** Figma 03 Components / success-toast and fail-toast. */
export function Toast({
  message,
  tone = 'success',
  top,
  toastRef,
  accessibilityLabel,
  accessibilityHint,
  visible = true,
  active = true,
  translate = true,
}: ToastProps) {
  const insets = useSafeAreaInsets();
  const { present, progress } = useFeedbackPresence(visible, feedbackTokens.duration.enter, feedbackTokens.duration.exit, active);
  // 마침표를 떼기 전의 원문으로 조회해야 사전의 문구와 맞는다.
  const shown = (value: string) => (translate ? translateText(value) : value);
  const displayMessage = shown(message).trimEnd().replace(/[.。]+$/, '');
  const displayLabel = (accessibilityLabel === undefined ? displayMessage : shown(accessibilityLabel)).trimEnd().replace(/[.。]+$/, '');
  if (!present) return null;
  return (
    <AppOverlayPortal>
      <Animated.View pointerEvents="none" accessibilityElementsHidden={!visible} importantForAccessibility={visible ? 'auto' : 'no-hide-descendants'}
        style={[styles.position, { top: top ?? insets.top + 64, opacity: progress,
          transform: [{ translateY: progress.interpolate({ inputRange: [0, 1], outputRange: [-8, 0] }) }] }]}>
        <View
          ref={toastRef}
          accessible
          accessibilityLabel={displayLabel}
          accessibilityHint={accessibilityHint === undefined ? undefined : shown(accessibilityHint)}
          accessibilityLiveRegion={tone === 'error' ? 'assertive' : 'polite'}
          accessibilityRole={tone === 'error' ? 'alert' : 'text'}
          style={styles.toast}
        >
          <View style={[styles.icon, tone === 'error' ? styles.error : styles.success]}>
            <ToastIcon tone={tone} />
          </View>
          {/* 위에서 이미 조회했으므로 다시 조회하지 않는다. */}
          <Text style={styles.message} translate={false}>{displayMessage}</Text>
        </View>
      </Animated.View>
    </AppOverlayPortal>
  );
}

export function TransientToast({
  active = true,
  durationMs = 2_000,
  revision = 0,
  show = true,
  ...props
}: ToastProps & {
  readonly active?: boolean;
  readonly durationMs?: number;
  readonly revision?: number;
  readonly show?: boolean;
}) {
  const [visible, setVisible] = useState(true);
  useEffect(() => {
    if (!show) { setVisible(false); return; }
    setVisible(true);
    const timer = globalThis.setTimeout(() => setVisible(false), durationMs);
    return () => globalThis.clearTimeout(timer);
  }, [durationMs, props.message, revision, show]);
  return <Toast {...props} active={active} visible={visible && show} />;
}

/** Repeated notices restart the timer even when their text is unchanged. */
export function NoticeToast({
  message,
  revision = 0,
  transient = true,
  ...props
}: Omit<ToastProps, 'message'> & {
  readonly message: string | null;
  readonly revision?: number;
  readonly transient?: boolean;
}) {
  const previousMessage = useRef(message);
  const previousTone = useRef(props.tone);
  if (message) previousTone.current = props.tone;
  if (message) previousMessage.current = message;
  const displayMessage = message || previousMessage.current;
  if (!displayMessage) return null;
  return transient ? (
    <TransientToast {...props} tone={previousTone.current} message={displayMessage} revision={revision} show={!!message} />
  ) : (
    <Toast {...props} tone={previousTone.current} message={displayMessage} visible={!!message} />
  );
}

const styles = StyleSheet.create({
  position: {
    position: 'absolute',
    left: 20,
    right: 20,
    alignItems: 'center',
    zIndex: 20,
  },
  toast: {
    alignItems: 'center',
    flexDirection: 'row',
    gap: 10,
    maxWidth: '100%',
    minHeight: 48,
    paddingLeft: 14,
    paddingRight: 16,
    paddingVertical: 11,
    backgroundColor: nativePlaceCandidateTokens.surface,
    borderColor: nativePlaceCandidateTokens.borderSubtle,
    borderWidth: 1,
    borderRadius: nativeLightTokens.radius.full,
    shadowColor: '#000000',
    shadowOffset: { width: 0, height: 8 },
    shadowOpacity: 0.08,
    shadowRadius: 12,
    elevation: 4,
  },
  icon: {
    width: 24,
    height: 24,
    borderRadius: 12,
    alignItems: 'center',
    justifyContent: 'center',
    flexShrink: 0,
  },
  success: { backgroundColor: nativePlaceCandidateTokens.successFill },
  error: { backgroundColor: nativePlaceCandidateTokens.errorSoft },
  message: {
    color: nativePlaceCandidateTokens.textPrimary,
    fontSize: 13,
    fontWeight: '700',
    lineHeight: 20,
    flexShrink: 1,
  },
});
