import { StyleSheet, View } from 'react-native';
import { Button } from '../../components/ui';
import { createNotificationEducationStore } from './education-store';

let replayGeneration = 0;

/** A fresh key also remounts a consumed replay interrupted by another map task. */
export function createNotificationEducationReplaySession(owner: number) {
  return {
    key: `onboarding-replay-${++replayGeneration}`,
    owner,
    store: createNotificationEducationReplayStore(),
  };
}

/** Replays the real flow without resetting the installation's first-login marker. */
export function createNotificationEducationReplayStore() {
  const store = createNotificationEducationStore({
    getItem: async () => 'pending',
    setItem: async () => {},
  });
  void store.initialize();
  return store;
}
export function NotificationEducationReplayButton({
  top,
  onPress,
  buttonRef,
}: {
  readonly top: number;
  readonly onPress: () => void;
  readonly buttonRef: { current: View | null };
}) {
  return (
    <View style={[styles.button, { top }]}>
      <Button buttonRef={buttonRef} label="안내 다시 보기" onPress={onPress} />
    </View>
  );
}
const styles = StyleSheet.create({ button: { position: 'absolute', left: 20, zIndex: 30 } });
