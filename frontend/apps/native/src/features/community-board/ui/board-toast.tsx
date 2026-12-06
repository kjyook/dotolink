import { useEffect, useRef, useState } from 'react';
import { AccessibilityInfo, Animated, Pressable, StyleSheet, View } from 'react-native';
import { AppOverlayPortal } from '../../../components/layout/app-overlay-layer';
import { Text } from '../../../components/ui';
import { translateText } from '../../../components/ui/localization';
import { Icon, type IconName } from './icons';
import { B } from './theme';

/** What a dark board toast shows; `revision` re-shows the same message. The board's own notices fit this shape. */
export type ToastNotice = Readonly<{ message: string; detail?: string; icon: IconName; action?: Readonly<{ label: string }>; revision: number }>;

const TOAST_MS = 3200;
const ACTION_TOAST_MS = 5000;

/** Figma toast: dark chestnut card, an icon, one or two lines and an optional action, above the bottom edge. */
export function BoardToast({ notice, bottom, onAction, onHide, testID = 'community-toast' }: {
  notice: ToastNotice | null; bottom: number; onAction?: () => void; onHide: () => void; testID?: string;
}) {
  const [shown, setShown] = useState<ToastNotice | null>(notice);
  const opacity = useRef(new Animated.Value(0)).current;
  useEffect(() => {
    // Cleared early (its action ran): fade out instead of staying on screen until the next notice.
    if (!notice) { Animated.timing(opacity, { toValue: 0, duration: 160, useNativeDriver: true }).start(); return; }
    setShown(notice);
    AccessibilityInfo.announceForAccessibility(notice.detail ? `${translateText(notice.message)}. ${translateText(notice.detail)}` : translateText(notice.message));
    Animated.timing(opacity, { toValue: 1, duration: 180, useNativeDriver: true }).start();
    // A toast with an action stays longer so the action can still be reached.
    const timer = setTimeout(() => Animated.timing(opacity, { toValue: 0, duration: 220, useNativeDriver: true }).start(() => onHide()),
      notice.action ? ACTION_TOAST_MS : TOAST_MS);
    return () => clearTimeout(timer);
  }, [notice?.revision]); // eslint-disable-line react-hooks/exhaustive-deps
  if (!shown) return null;
  return (
    <AppOverlayPortal>
      <Animated.View pointerEvents={notice ? 'box-none' : 'none'} style={[styles.toastWrap, { bottom, opacity }]}>
        <View style={styles.toast} accessibilityLiveRegion="polite" testID={testID}>
          <View style={styles.toastMain}>
            <Icon name={shown.icon} size={18} color={B.onBrown} />
            <View style={styles.toastText}>
              <Text style={styles.toastMessage}>{shown.message}</Text>
              {shown.detail ? <Text style={styles.toastDetail}>{shown.detail}</Text> : null}
            </View>
          </View>
          {shown.action ? (
            <Pressable onPress={onAction} hitSlop={{ left: 10, right: 10 }} style={styles.toastActionTarget} accessibilityRole="button"><Text style={styles.toastAction}>{shown.action.label}</Text></Pressable>
          ) : null}
        </View>
      </Animated.View>
    </AppOverlayPortal>
  );
}

const styles = StyleSheet.create({
  toastWrap: { position: 'absolute', left: 16, right: 16 },
  toast: { backgroundColor: B.toast, borderRadius: 16, paddingLeft: 16, paddingRight: 18, paddingVertical: 14, flexDirection: 'row',
    alignItems: 'center', justifyContent: 'space-between', gap: 12 },
  toastMain: { flexDirection: 'row', alignItems: 'flex-start', gap: 8, flex: 1 },
  toastText: { flex: 1, gap: 2 },
  toastMessage: { fontSize: 14, fontWeight: '700', color: B.onBrown },
  toastDetail: { fontSize: 12, color: B.onBrown, opacity: 0.8 },
  // 44pt tall touch target; the negative margin cancels the toast's vertical padding so the toast keeps its height.
  toastActionTarget: { minHeight: 44, justifyContent: 'center', marginVertical: -14 },
  toastAction: { fontSize: 13, fontWeight: '700', color: B.toastAction },
});
