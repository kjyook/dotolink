import { useEffect, useSyncExternalStore } from 'react';
import { StyleSheet, Switch, View } from 'react-native';

import { Text } from '../../../components/ui';
import type { PetPreferencesStore } from '../model/pet-preferences';
import { installedPetPreferencesStore } from '../model/pet-preferences-installed';
import { PET_COLORS } from './pet-theme';

/** Permanent pet on/off for the app settings screen (R6). */
export function PetSettingsSwitch({ store = installedPetPreferencesStore() }: Readonly<{ store?: PetPreferencesStore }>) {
  const snapshot = useSyncExternalStore(store.subscribe, store.getSnapshot, store.getSnapshot);
  useEffect(() => { void store.load(); }, [store]);
  const enabled = snapshot.value.enabled;
  return (
    <View testID="pet-settings-switch" style={styles.section}>
      <Text textRole="label" style={styles.heading} accessibilityRole="header">다람쥐 펫</Text>
      <View style={styles.row}>
        <View style={styles.copy}>
          <Text textRole="label" style={styles.title}>화면에 다람쥐 펫 보이기</Text>
          <Text textRole="caption" style={styles.description}>
            {snapshot.persistFailed ? '설정을 기기에 저장하지 못했어요. 앱을 다시 열면 바뀔 수 있어요.' : '끄면 지도 홈의 장소 후보 안내도 알림 아이콘에서만 확인해요.'}
          </Text>
        </View>
        <Switch
          accessibilityLabel="화면에 다람쥐 펫 보이기"
          disabled={!snapshot.loaded}
          value={enabled}
          onValueChange={(next) => store.update({ enabled: next, hidden: false, restUntil: null })}
          trackColor={{ true: PET_COLORS.action, false: PET_COLORS.border }}
        />
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  section: { marginTop: 24, gap: 8 },
  heading: { color: PET_COLORS.secondary },
  row: { flexDirection: 'row', alignItems: 'center', gap: 12, minHeight: 56, paddingVertical: 8 },
  copy: { flex: 1, gap: 2 },
  title: { color: PET_COLORS.ink, fontWeight: '700' },
  description: { color: PET_COLORS.secondary },
});
