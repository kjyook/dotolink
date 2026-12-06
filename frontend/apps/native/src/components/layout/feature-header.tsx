import type { ReactNode } from 'react';
import { Image, StyleSheet, View, useWindowDimensions } from 'react-native';
import { nativeLightTokens } from '@pinpop/design-system/native';

import { Text } from '../ui';
import { myRoomColors } from '../ui/my-room-colors';

const styles = StyleSheet.create({
  header: {
    alignItems: 'center',
    flexDirection: 'row',
    height: 56,
    justifyContent: 'space-between',
    overflow: 'hidden',
    paddingHorizontal: 20,
    position: 'relative',
    width: '100%',
  },
  leading: {
    alignItems: 'center',
    justifyContent: 'center',
    minHeight: 44,
    minWidth: 24,
    zIndex: 1,
  },
  chromeRow: {
    alignItems: 'center',
    flexDirection: 'row',
    height: 56,
    justifyContent: 'space-between',
    width: '100%',
  },
  stackedHeader: {
    flexDirection: 'column',
    height: 'auto',
    minHeight: 56,
  },
  stackedTitleFrame: {
    bottom: 'auto',
    left: 'auto',
    paddingBottom: 12,
    position: 'relative',
    right: 'auto',
    top: 'auto',
    width: '100%',
  },
  logo: {
    height: 21,
    resizeMode: 'contain',
    width: 50,
  },
  brandLogo: {
    height: 42,
    width: 126,
  },
  title: {
    color: nativeLightTokens.color.headerContent,
    fontSize: 22,
    fontWeight: '700',
    letterSpacing: 0,
    lineHeight: 24,
    textAlign: 'center',
  },
  titleFrame: {
    alignItems: 'center',
    bottom: 0,
    justifyContent: 'center',
    left: 112,
    position: 'absolute',
    right: 112,
    top: 0,
  },
  trailing: {
    alignItems: 'center',
    justifyContent: 'center',
    minHeight: 44,
    minWidth: 24,
    zIndex: 1,
  },
});

export function DotoLinkLogo({ size = 'header' }: { readonly size?: 'header' | 'brand' }) {
  return (
    <Image
      accessible={size === 'brand'}
      accessibilityLabel="DotoLink"
      accessibilityRole="image"
      source={size === 'brand'
        ? require('../../../assets/branding/dotolink-logo.png')
        : require('../../../assets/app-launch/wordmark.png')}
      style={[styles.logo, size === 'brand' && styles.brandLogo]}
    />
  );
}

export function FeatureHeader({
  leading = null,
  title,
  trailing = null,
  appearance = 'default',
  compact = false,
  translate = true,
}: {
  readonly leading?: ReactNode;
  readonly title: string;
  readonly trailing?: ReactNode;
  readonly appearance?: 'default' | 'my-room';
  readonly compact?: boolean;
  /** `false`면 `title`을 콘텐츠로 보고 번역하지 않는다. 기본값 `true`는 UI 문구로 보고 번역한다. */
  readonly translate?: boolean;
}) {
  const { fontScale, width } = useWindowDimensions();
  const room = appearance === 'my-room';
  const stacked = fontScale > 1.3 || width < (room ? 340 : 390);
  return (
    <View
      style={[
        styles.header,
        room && { height: compact ? 52 : 64, paddingHorizontal: 12 },
        stacked && styles.stackedHeader,
      ]}
    >
      <View style={[styles.chromeRow, room && { height: compact ? 52 : 64 }]}>
        <View style={styles.leading}>{leading}</View>
        <View
          accessibilityElementsHidden={trailing == null}
          importantForAccessibility={trailing == null ? 'no-hide-descendants' : 'auto'}
          style={styles.trailing}
        >
          {trailing}
        </View>
      </View>
      <View
        pointerEvents="none"
        style={[
          styles.titleFrame,
          room && { left: trailing ? 96 : 64, right: trailing ? 96 : 64 },
          stacked && styles.stackedTitleFrame,
        ]}
      >
        <Text
          accessibilityRole="header"
          numberOfLines={stacked ? undefined : 1}
          translate={translate}
          style={[
            styles.title,
            room && {
              fontSize: compact ? 18 : 17,
              lineHeight: 25,
              letterSpacing: -0.35,
              color: myRoomColors.ink,
            },
          ]}
        >
          {title}
        </Text>
      </View>
    </View>
  );
}
