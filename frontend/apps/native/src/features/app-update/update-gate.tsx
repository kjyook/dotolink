import React, { useEffect, useRef, useState, useSyncExternalStore, type ReactNode } from 'react';
import {
  AccessibilityInfo,
  ActivityIndicator,
  AppState,
  BackHandler,
  findNodeHandle,
  Keyboard,
  Linking,
  Pressable,
  ScrollView,
  StyleSheet,
  Text,
  TextInput,
  View,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { IOS_APP_STORE_URL } from '@pinpop/shared';
import { UpdatePolicyController } from './policy-controller';
import { PolicyWindowOverlay } from './window-overlay';
import { translateText } from '../../components/ui/localization';

export function AppUpdateGate({
  controller,
  children,
}: {
  controller: UpdatePolicyController;
  children: ReactNode;
}) {
  const snapshot = useSyncExternalStore(
    controller.subscribe,
    controller.snapshot,
    controller.snapshot,
  );
  const blocked = snapshot.checking || snapshot.decision === 'required';
  const focusedInput = useRef<ReturnType<typeof TextInput.State.currentlyFocusedInput> | null>(
    null,
  );
  const showing = snapshot.prompt !== 'allowed' && !snapshot.checking;
  const previousShowing = useRef(false);
  useEffect(() => {
    if (showing && !previousShowing.current) {
      focusedInput.current = TextInput.State.currentlyFocusedInput();
      focusedInput.current?.blur();
      Keyboard.dismiss();
    }
    const restoring = !showing && previousShowing.current;
    previousShowing.current = showing;
    if (!restoring) return;
    const timer = setTimeout(() => {
      if (focusedInput.current && focusedInput.current.isConnected !== false) {
        focusedInput.current.focus();
      } else {
        // RN 0.86's iOS AccessibilityManager posts UIAccessibilityLayoutChanged with
        // nil for tag 0: UIKit reselects within the active presentation (including a
        // retained product modal), rather than focusing a covered root control.
        AccessibilityInfo.setAccessibilityFocus(0);
      }
    }, 100);
    return () => clearTimeout(timer);
  }, [showing, controller]);
  useEffect(() => {
    controller.start();
    controller.setForeground(AppState.currentState === 'active');
    const subscription = AppState.addEventListener('change', (state) =>
      controller.setForeground(state === 'active'),
    );
    return () => {
      subscription.remove();
    };
  }, [controller]);
  useEffect(() => {
    if (!blocked) return;
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => true);
    return () => subscription.remove();
  }, [blocked]);
  return (
    <>
      <View style={styles.root}>
        <View
          style={styles.root}
          pointerEvents={blocked ? 'none' : 'auto'}
          accessibilityElementsHidden={blocked || showing}
          importantForAccessibility={blocked || showing ? 'no-hide-descendants' : 'auto'}
        >
          {snapshot.productMounted ? children : null}
        </View>
        {snapshot.checking ? (
          <View
            style={styles.loading}
            accessibilityRole="progressbar"
            accessibilityLabel={translateText('업데이트 확인 중')}
          >
            <ActivityIndicator />
            <Text>{translateText('업데이트 확인 중')}</Text>
          </View>
        ) : null}
        {showing ? (
          <PolicyWindowOverlay>
            <UpdatePrompt controller={controller} required={snapshot.decision === 'required'} />
          </PolicyWindowOverlay>
        ) : null}
      </View>
    </>
  );
}
function UpdatePrompt({
  controller,
  required,
}: {
  controller: UpdatePolicyController;
  required: boolean;
}) {
  const insets = useSafeAreaInsets();
  const title = useRef<Text>(null);
  const [error, setError] = useState(false);
  const [opening, setOpening] = useState(false);
  useEffect(() => {
    const timer = setTimeout(() => {
      const tag = findNodeHandle(title.current);
      if (tag != null) AccessibilityInfo.setAccessibilityFocus(tag);
    }, 100);
    return () => clearTimeout(timer);
  }, [required]);
  const open = async () => {
    if (opening) return;
    setOpening(true);
    setError(false);
    controller.willOpenStore();
    try {
      await Linking.openURL(IOS_APP_STORE_URL);
    } catch {
      controller.storeOpenFailed();
      setError(true);
    } finally {
      setOpening(false);
    }
  };
  return (
    <View
      style={[
        styles.root,
        { paddingTop: insets.top, paddingBottom: insets.bottom, backgroundColor: '#FFFDF8' },
      ]}
      accessibilityViewIsModal
    >
      <ScrollView contentContainerStyle={styles.content}>
        <Text ref={title} accessibilityRole="header" style={styles.title}>
          {translateText(required ? '업데이트가 필요해요' : '새 버전이 있어요')}
        </Text>
        <Text style={styles.description}>
          {translateText(
            required
              ? '계속 이용하려면 App Store에서 최신 버전으로 업데이트해 주세요.'
              : 'App Store에서 최신 버전으로 업데이트해 주세요.',
          )}
        </Text>
        {error ? (
          <Text accessibilityRole="alert" style={styles.description}>
            {translateText('App Store를 열지 못했어요. 다시 시도해 주세요.')}
          </Text>
        ) : null}
        <Pressable
          accessibilityRole="button"
          accessibilityState={{ disabled: opening }}
          disabled={opening}
          onPress={() => {
            void open();
          }}
          style={styles.button}
        >
          <Text style={styles.label}>{translateText('App Store에서 업데이트')}</Text>
        </Pressable>
        <Pressable
          accessibilityRole="button"
          onPress={
            required
              ? () => {
                  void controller.retry();
                }
              : controller.dismiss
          }
          style={styles.button}
        >
          <Text style={styles.label}>{translateText(required ? '다시 확인' : '나중에')}</Text>
        </Pressable>
      </ScrollView>
    </View>
  );
}
const styles = StyleSheet.create({
  root: { flex: 1 },
  loading: {
    position: 'absolute',
    top: 0,
    right: 0,
    bottom: 0,
    left: 0,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: '#FFFDF8',
    gap: 12,
  },
  content: { flexGrow: 1, justifyContent: 'center', padding: 28, gap: 20 },
  title: { fontSize: 26, fontWeight: '700', color: '#30251D' },
  description: { fontSize: 17, lineHeight: 26, color: '#51473F' },
  button: {
    minHeight: 48,
    padding: 16,
    borderRadius: 14,
    backgroundColor: '#F1E6D5',
    alignItems: 'center',
  },
  label: { fontSize: 17, fontWeight: '600', color: '#30251D' },
});
