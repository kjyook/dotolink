import { useState } from 'react';
import { Pressable, StyleSheet, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { nativeLightTokens } from '@pinpop/design-system/native';
import { buttonFocusStyle } from '@pinpop/design-system/tokens';

import type { PrimaryRoute } from '../../app/primary-route';
import { Text } from '../ui';
import { translateText } from '../ui/localization';
import { NavigationIcon } from './navigation-icon';
import {
  BOUNDED_SHELL_MAX_WIDTH,
  MINIMUM_NAVIGATION_TARGET,
  PRIMARY_NAVIGATION_ITEMS,
  PRIMARY_NAVIGATION_LABEL,
  RAISED_NAVIGATION_ACTION_OFFSET,
} from './primary-navigation-items';

const styles = StyleSheet.create({
  action: {
    alignItems: 'center',
    backgroundColor: nativeLightTokens.color.navigationFab,
    borderRadius: nativeLightTokens.radius.full,
    borderWidth: 0,
    top: -RAISED_NAVIGATION_ACTION_OFFSET,
    elevation: 8,
    height: 72,
    justifyContent: 'center',
    left: '50%',
    marginLeft: -36,
    position: 'absolute',
    shadowColor: nativeLightTokens.color.navigationShadow,
    shadowOffset: { height: 2, width: 0 },
    shadowOpacity: 0.14,
    shadowRadius: 4,
    width: 72,
    zIndex: 1,
  },
  actionFocused: {
    borderColor: nativeLightTokens.color.contentPrimary,
    borderWidth: buttonFocusStyle.width,
  },
  bar: {
    borderTopColor: nativeLightTokens.color.navigationBorder,
    borderTopWidth: 1,
    flex: 1,
    flexDirection: 'row',
    minHeight: 73,
    paddingHorizontal: 12,
    paddingTop: 8,
  },
  item: {
    alignItems: 'center',
    // R12: keyboard focus 상태를 layout shift 없이 구분하려고 항상 같은 두께의
    // 투명 border를 두고 focus 시 색만 focusRing token으로 바꿉니다.
    borderColor: nativeLightTokens.color.transparent,
    borderRadius: nativeLightTokens.radius.sm,
    borderWidth: buttonFocusStyle.width,
    gap: 4,
    justifyContent: 'flex-start',
    height: 64,
    minHeight: MINIMUM_NAVIGATION_TARGET,
    minWidth: MINIMUM_NAVIGATION_TARGET,
    paddingVertical: nativeLightTokens.spacing.sm,
    width: '20%',
  },
  itemAfterAction: {
    marginLeft: '20%',
  },
  itemFocused: {
    borderColor: nativeLightTokens.color.focusRing,
  },
  indicator: {
    alignItems: 'center',
    borderRadius: nativeLightTokens.radius.full,
    height: 28,
    justifyContent: 'center',
    width: 48,
  },
  indicatorSelected: {
    backgroundColor: nativeLightTokens.color.navigationSelectedSurface,
  },
  label: {
    fontSize: 11,
    fontWeight: '400',
    letterSpacing: 0.055,
    lineHeight: 16,
  },
  // R9: surface 배경, safe-area padding과 accessibility container까지 480dp 안에 묶습니다.
  // 안쪽 row만 bound하면 넓은 화면에서 full-width strip이 남습니다.
  root: {
    alignSelf: 'center',
    backgroundColor: nativeLightTokens.color.navigationSurface,
    maxWidth: BOUNDED_SHELL_MAX_WIDTH,
    width: '100%',
  },
  row: {
    minHeight: 73,
    position: 'relative',
  },
});

/** Fixed four-tab navigation with a separate raised map-home button. */
export function BottomNavigation({
  selectedRoute,
  secondaryActive = false,
  onSelect,
  onHomeAction,
}: {
  readonly selectedRoute: PrimaryRoute;
  readonly secondaryActive?: boolean;
  readonly onSelect: (route: PrimaryRoute) => void;
  readonly onHomeAction?: () => void;
}) {
  const insets = useSafeAreaInsets();
  const [focusedRoute, setFocusedRoute] = useState<PrimaryRoute | null>(null);
  const [homeFocused, setHomeFocused] = useState(false);

  return (
    <View style={[styles.root, { paddingBottom: insets.bottom }]}>
      <View style={styles.row}>
        <View
          accessibilityLabel={translateText(PRIMARY_NAVIGATION_LABEL)}
          accessibilityRole="tablist"
          style={styles.bar}
        >
          {PRIMARY_NAVIGATION_ITEMS.map((item) => {
            const selected = !secondaryActive && item.route === selectedRoute;
            const focused = item.route === focusedRoute;
            const itemStyle = [
              styles.item,
              item.visualSlot === 4 ? styles.itemAfterAction : null,
              focused ? styles.itemFocused : null,
            ];
            return (
              <Pressable
                key={item.route}
                accessibilityLabel={translateText(item.label)}
                accessibilityRole="tab"
                accessibilityState={{ selected }}
                style={itemStyle}
                onBlur={() =>
                  setFocusedRoute((current) => (current === item.route ? null : current))
                }
                onFocus={() => setFocusedRoute(item.route)}
                onPress={() => onSelect(item.route)}
              >
                <View style={[styles.indicator, selected ? styles.indicatorSelected : null]}>
                  <NavigationIcon
                    color={
                      selected
                        ? nativeLightTokens.color.navigationSelected
                        : nativeLightTokens.color.navigationContent
                    }
                    name={item.icon}
                  />
                </View>
                <Text
                  color={selected ? 'navigationSelected' : 'navigationLabel'}
                  style={styles.label}
                >
                  {item.label}
                </Text>
              </Pressable>
            );
          })}
        </View>
        {onHomeAction == null ? null : (
          <Pressable
            accessibilityLabel={translateText('지도 홈')}
            accessibilityRole="button"
            accessibilityState={{ selected: !secondaryActive && selectedRoute === 'map' }}
            style={homeFocused ? [styles.action, styles.actionFocused] : styles.action}
            onBlur={() => setHomeFocused(false)}
            onFocus={() => setHomeFocused(true)}
            onPress={onHomeAction}
          >
            <NavigationIcon color={nativeLightTokens.color.navigationOnFab} name="home" size={28} />
          </Pressable>
        )}
      </View>
    </View>
  );
}
