import { useRef, useState, type ReactNode, type Ref } from 'react';
import {
  Platform,
  Pressable,
  ScrollView,
  StyleSheet,
  View,
  useWindowDimensions,
} from 'react-native';
import { Image } from 'expo-image';
import { Text } from '../../components/ui';
import { FloatingIconButton } from '../../components/ui/floating-icon-button';
import {
  floatingActionShadow,
  floatingArtworkShadow,
} from '../../components/ui/floating-action-shadow';
import { homeColors } from './home-ui';
import { squirrelTouchFrame } from './home-scene-layout';
import { translateText } from '../../components/ui/localization';

function IllustratedAction({
  kind,
  label,
  onPress,
  entryRef,
  disabled,
  badge,
}: {
  kind: 'decorate' | 'visits' | 'quest' | 'shop';
  label: string;
  onPress: () => void;
  entryRef: Ref<View>;
  disabled: boolean;
  badge?: boolean;
}) {
  const { fontScale } = useWindowDimensions();
  const sources = {
    decorate: require('../../../assets/my-page-ui/decorate.webp'),
    visits: require('../../../assets/my-page-ui/visits.png'),
    quest: require('../../../assets/my-page-ui/quest.webp'),
    shop: require('../../../assets/my-page-ui/shop.webp'),
  };
  return (
    <Pressable
      ref={entryRef}
      onPress={onPress}
      disabled={disabled}
      accessibilityRole="button"
      accessibilityLabel={translateText(label)}
      accessibilityState={{ disabled }}
      style={[
        s.action,
        { width: Math.max(76, Math.ceil(50 * fontScale + 24)) },
        disabled && { opacity: 0.5 },
      ]}
    >
      <View
        collapsable={false}
        style={[s.actionArt, kind === 'visits' ? s.visitCrop : floatingArtworkShadow(Platform.OS)]}
      >
        <Image
          source={sources[kind]}
          style={kind === 'visits' ? s.visitArt : s.actionArt}
          contentFit="contain"
          accessible={false}
        />
      </View>
      <View style={s.pill}>
        <Text style={s.actionLabel}>{label}</Text>
      </View>
      {badge && <View style={s.badge} />}
    </Pressable>
  );
}

export function HomeLanding({
  topInset,
  onInteraction,
  onSquirrelPress,
  stage,
  trailing,
  onSettings,
  settingsRef,
  onDecorate,
  decorateRef,
  onVisits,
  visitsRef,
  onQuests,
  questRef,
  onShop,
  shopRef,
  disabled,
  rewardAvailable,
  toast,
  notice,
  onOpenAnnouncements,
}: {
  topInset: number;
  onInteraction?: () => void;
  onSquirrelPress?: () => void;
  stage: ReactNode;
  trailing?: ReactNode;
  onSettings: () => void;
  settingsRef: Ref<View>;
  onDecorate: () => void;
  decorateRef: Ref<View>;
  onVisits: () => void;
  visitsRef: Ref<View>;
  onQuests: () => void;
  questRef: Ref<View>;
  onShop: () => void;
  shopRef: Ref<View>;
  disabled: boolean;
  rewardAvailable: boolean;
  toast?: ReactNode;
  notice: ReactNode;
  onOpenAnnouncements?: (entry: View | null) => void;
}) {
  const { fontScale, width } = useWindowDimensions();
  const announcementsEntry = useRef<View>(null);
  const flowActions = fontScale > 1.3 || width < 360;
  const [stageSize, setStageSize] = useState({ width: 0, height: 0 });
  const [scrollY, setScrollY] = useState(0);
  const squirrelFrame = squirrelTouchFrame(stageSize.width, stageSize.height);
  return (
    <View
      testID="my-home-fixed-room"
      style={{ flex: 1, minHeight: 0, overflow: 'hidden' }}
      onTouchStart={onInteraction}
      onAccessibilityTap={onInteraction}
      onLayout={(event) => {
        const { width, height } = event.nativeEvent.layout;
        setStageSize((old) =>
          old.width === width && old.height === height ? old : { width, height },
        );
      }}
    >
      <View style={StyleSheet.absoluteFill} pointerEvents="none">
        {stage}
      </View>
      <ScrollView
        style={{ flex: 1 }}
        contentContainerStyle={{ flexGrow: 1 }}
        scrollEnabled={flowActions || Boolean(notice)}
        bounces={false}
        alwaysBounceVertical={false}
        contentInsetAdjustmentBehavior="never"
        onScrollBeginDrag={onInteraction}
        onScroll={(event) => setScrollY(event.nativeEvent.contentOffset.y)}
        scrollEventThrottle={16}
      >
        <View style={[s.room, !flowActions && !!notice && { minHeight: topInset + 400 }]}>
          <View style={{ flex: 1, minHeight: flowActions ? topInset + 260 : 0 }} />
          {onSquirrelPress && !disabled && squirrelFrame.width > 0 && (
            <Pressable
              testID="my-home-squirrel-touch"
              accessibilityRole="button"
              accessibilityLabel={translateText('다람쥐 간지럽히기')}
              onPress={onSquirrelPress}
              style={[squirrelFrame, { top: squirrelFrame.top + scrollY }]}
            />
          )}
          <View
            pointerEvents="box-none"
            style={flowActions ? s.actionFlow : StyleSheet.absoluteFill}
          >
            <View style={flowActions ? s.shopFlow : [s.decorate, { top: topInset + 16 }]}>
              <IllustratedAction
                kind="decorate"
                label="꾸미기"
                entryRef={decorateRef}
                onPress={onDecorate}
                disabled={disabled}
              />
              <IllustratedAction
                kind="visits"
                label="방문"
                entryRef={visitsRef}
                onPress={onVisits}
                disabled={disabled}
              />
            </View>
            <View style={flowActions ? s.shopFlow : [s.shop, { top: topInset + 88 }]}>
              <IllustratedAction
                kind="quest"
                label="퀘스트"
                entryRef={questRef}
                onPress={onQuests}
                disabled={disabled}
                badge={rewardAvailable}
              />
              <IllustratedAction
                kind="shop"
                label="상점"
                entryRef={shopRef}
                onPress={onShop}
                disabled={disabled}
              />
            </View>
          </View>
          <View style={flowActions ? s.bottomFlow : s.bottom}>
            {toast}
          </View>
        </View>
        {notice && (
          <View testID="my-home-recovery-notices" style={s.notices}>
            {notice}
          </View>
        )}
      </ScrollView>
      <View style={[s.header, { top: topInset + 16 }]}>
        {onOpenAnnouncements && (
          <FloatingIconButton
            icon="megaphone"
            ref={announcementsEntry}
            accessibilityLabel={translateText('공지사항')}
            onPress={() => onOpenAnnouncements(announcementsEntry.current)}
          />
        )}
        {trailing}
        <FloatingIconButton
          icon="settings"
          ref={settingsRef}
          accessibilityLabel={translateText('설정 열기')}
          onPress={onSettings}
        />
      </View>
    </View>
  );
}
const s = StyleSheet.create({
  room: { flex: 1 },
  header: {
    position: 'absolute',
    left: 24,
    right: 20,
    flexDirection: 'row',
    justifyContent: 'flex-end',
    alignItems: 'flex-start',
    gap: 8,
  },
  decorate: { position: 'absolute', left: 15, gap: 16 },
  shop: { position: 'absolute', right: 9, gap: 16 },
  actionFlow: { flexDirection: 'row', flexWrap: 'wrap', gap: 16, margin: 24 },
  shopFlow: { flexDirection: 'row', flexWrap: 'wrap', gap: 16 },
  action: { width: 76, alignItems: 'center', gap: 2 },
  actionArt: { width: 68, height: 68 },
  // Figma crops the paw source to a 68px slot with this transform.
  visitCrop: { overflow: 'hidden' },
  visitArt: { position: 'absolute', width: 79.7232, height: 79.7232, left: -7.0312, top: -5.8616 },
  pill: {
    ...floatingActionShadow,
    backgroundColor: homeColors.surface,
    borderRadius: 999,
    paddingHorizontal: 12,
    minHeight: 25,
    justifyContent: 'center',
  },
  actionLabel: {
    fontSize: 15,
    lineHeight: 23,
    fontWeight: '700',
    color: homeColors.textPrimary,
  },
  badge: {
    position: 'absolute',
    right: 5,
    top: 12,
    width: 8,
    height: 8,
    borderRadius: 4,
    backgroundColor: homeColors.warning,
  },
  bottom: { position: 'absolute', left: 24, right: 24, bottom: 40, gap: 12 },
  bottomFlow: { marginHorizontal: 24, marginBottom: 40, gap: 12 },
  notices: { marginHorizontal: 24, marginBottom: 24, gap: 8 },
});
