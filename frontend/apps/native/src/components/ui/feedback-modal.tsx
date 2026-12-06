import { createContext, useContext, useEffect, useRef, type ReactNode } from 'react';
import { Animated, Modal, Platform, StyleSheet, type ModalProps, type ScrollViewProps, type ViewProps } from 'react-native';
import type { SurfaceVariant } from '@pinpop/design-system/tokens';
import { createNativeSurfaceStyle } from './styles';
import { useFeedbackPresence } from './feedback-motion';
import { feedbackTokens } from './feedback-tokens';

type Motion = 'dialog' | 'sheet';
const PanelMotion = createContext<{ motion: Motion; progress: Animated.Value } | null>(null);

/** Presentation only. A closing snapshot cannot receive input or accessibility focus. */
export function FeedbackModal({ visible = true, active = true, motion = 'sheet', children,
  onDismiss, onRequestClose, ...props }: Omit<ModalProps, 'animationType'> & { active?: boolean; motion?: Motion }) {
  const duration = feedbackTokens.duration;
  const { present, progress } = useFeedbackPresence(visible, motion === 'sheet' ? duration.sheetEnter : duration.enter,
    motion === 'sheet' ? duration.sheetExit : duration.exit, active);
  const snapshot = useRef<ReactNode>(children);
  if (visible && active) snapshot.current = children;
  const showing = useRef(visible && active);
  showing.current = visible && active;
  const ownerActive = useRef(active);
  ownerActive.current = active;
  useEffect(() => {
    ownerActive.current = active;
    return () => { ownerActive.current = false; };
  }, [active]);
  const pendingDismiss = useRef(false);
  if (visible && active) pendingDismiss.current = true;
  const dismissed = useRef(onDismiss);
  dismissed.current = onDismiss;
  const finishDismiss = () => {
    if (showing.current || !ownerActive.current || !pendingDismiss.current) return;
    pendingDismiss.current = false;
    dismissed.current?.();
  };
  const wasPresent = useRef(present);
  useEffect(() => {
    const closed = wasPresent.current && !present;
    wasPresent.current = present;
    if (!closed) return;
    snapshot.current = null;
    // RN dispatches Modal.onDismiss only on iOS; Android focus restoration follows removal.
    if (Platform.OS === 'ios' || dismissed.current === undefined) return;
    const frame = requestAnimationFrame(finishDismiss);
    return () => cancelAnimationFrame(frame);
  }, [present]);
  return <Modal {...props} visible={present} animationType="none"
    onRequestClose={event => { if (showing.current) onRequestClose?.(event); }}
    onDismiss={() => { if (Platform.OS === 'ios') finishDismiss(); }}>
    <PanelMotion.Provider value={{ motion, progress }}>
      <Animated.View style={[styles.fill, { opacity: progress }]} pointerEvents={visible && active ? 'auto' : 'none'}
        accessibilityElementsHidden={!visible || !active} importantForAccessibility={visible && active ? 'auto' : 'no-hide-descendants'}>
        {visible && active ? children : snapshot.current}
      </Animated.View>
    </PanelMotion.Provider>
  </Modal>;
}

function usePanelTransform() {
  const context = useContext(PanelMotion);
  return context === null ? undefined : context.motion === 'dialog'
    ? [{ scale: context.progress.interpolate({ inputRange: [0, 1], outputRange: [0.98, 1] }) }]
    : [{ translateY: context.progress.interpolate({ inputRange: [0, 1], outputRange: [32, 0] }) }];
}

export function FeedbackPanel({ style, surface, ...props }: ViewProps & { surface?: SurfaceVariant }) {
  const transform = usePanelTransform();
  return <Animated.View {...props} style={[surface && createNativeSurfaceStyle(surface), style, transform && { transform }]} />;
}

export function FeedbackScrollView({ style, ...props }: ScrollViewProps) {
  const transform = usePanelTransform();
  return <Animated.ScrollView {...props} style={[style, transform && { transform }]} />;
}

const styles = StyleSheet.create({ fill: { flex: 1 } });
