import { useState, type ReactNode } from 'react';
import { Pressable, StyleSheet, View } from 'react-native';
import { Image } from 'expo-image';
import { nativeLightTokens } from '@pinpop/design-system/native';
import { placeCandidateTokens } from '@pinpop/design-system/tokens';
import { Text } from '../../components/ui';
import type { ButtonProps } from '../../components/ui/button';
import { createNativeButtonStyle } from '../../components/ui/styles';
import { DpIcon } from '../../components/ui/dp-icon';
import { myRoomColors } from '../../components/ui/my-room-colors';
import { displayLocale, translateText } from '../../components/ui/localization';

// Figma MyRoom palette; economy and catalog values stay server-owned.
export const homeColors = {
  ...placeCandidateTokens,
  page: nativeLightTokens.color.canvas,
  brand: myRoomColors.primary,
  cta: myRoomColors.primary,
  onCta: myRoomColors.onPrimary,
  accentSoft: myRoomColors.primarySoft,
  surface: myRoomColors.paper,
  textPrimary: myRoomColors.ink,
  textSecondary: myRoomColors.muted,
  borderSubtle: myRoomColors.line,
};

/** Static painted child keeps NativeWind from dropping the Pressable background. */
export function HomeAction({
  label,
  variant = 'primary',
  disabled = false,
  buttonRef,
  accessibilityState,
  accessibilityLabel,
  coin = false,
  onPressIn,
  onPressOut,
  size = 'md',
  compact = false,
  ...props
}: ButtonProps & { compact?: boolean; coin?: boolean }) {
  const [pressed, setPressed] = useState(false);
  const base = createNativeButtonStyle(
    variant,
    size,
    disabled ? 'disabled' : pressed ? 'pressed' : 'default',
  );
  const secondary = variant !== 'primary';
  return (
    <Pressable
      {...props}
      ref={buttonRef}
      accessibilityRole="button"
      accessibilityLabel={accessibilityLabel ?? translateText(label)}
      accessibilityState={{ ...accessibilityState, disabled }}
      disabled={disabled}
      onPressIn={(event) => {
        setPressed(true);
        onPressIn?.(event);
      }}
      onPressOut={(event) => {
        setPressed(false);
        onPressOut?.(event);
      }}
    >
      <View
        style={[
          base.container,
          homeStyles.button,
          compact && { minHeight: 40, paddingVertical: 9 },
          secondary && homeStyles.secondaryButton,
          disabled && homeStyles.disabledButton,
          pressed &&
            !disabled &&
            (secondary ? homeStyles.secondaryButtonPressed : homeStyles.primaryButtonPressed),
        ]}
      >
        {coin && <HomeCoin />}
        <Text
          textRole="label"
          style={[
            homeStyles.buttonLabel,
            secondary && homeStyles.secondaryButtonLabel,
            disabled && homeStyles.disabledButtonLabel,
          ]}
        >
          {label}
        </Text>
      </View>
    </Pressable>
  );
}

export function HomeChevron({ back = false }: { readonly back?: boolean }) {
  return <DpIcon name={back ? 'back' : 'chevron'} size={back ? 24 : 20} />;
}

export function HomeCoin({ height = 24 }: { readonly height?: number }) {
  return (
    <Image
      source={require('./assets/acorn-coin.png')}
      style={{ width: (height * 54) / 48, height }}
      contentFit="contain"
      accessible={false}
    />
  );
}
export function HomeMoney({
  amount,
  price = false,
  hero = false,
  reward = false,
}: {
  readonly amount?: number;
  readonly price?: boolean;
  readonly hero?: boolean;
  readonly reward?: boolean;
}) {
  return (
    <View
      accessible
      accessibilityLabel={
        amount === undefined
          ? translateText('도토리 잔액 미확인')
          : `${translateText(reward ? '보상 도토리' : price ? '가격' : '보유 도토리')} ${amount.toLocaleString(displayLocale())}`
      }
      style={[
        homeStyles.money,
        hero && homeStyles.heroMoney,
        (price || reward) && homeStyles.price,
      ]}
    >
      <HomeCoin height={price ? 14.222 : reward ? 18 : hero ? 20 : 24} />
      <Text
        numberOfLines={hero ? 1 : undefined}
        adjustsFontSizeToFit={hero}
        minimumFontScale={0.5}
        style={[
          homeStyles.moneyText,
          (price || reward) && homeStyles.priceText,
          hero && homeStyles.heroMoneyText,
        ]}
      >
        {amount?.toLocaleString(displayLocale()) ?? '—'}
      </Text>
    </View>
  );
}
export function HomeCheck() {
  return (
    <Image
      source={require('../../../assets/my-page-ui/check.svg')}
      style={{ width: 13, height: 13 }}
      contentFit="contain"
      accessible={false}
    />
  );
}

export function HomeStatus({
  label,
  kind = 'owned',
}: {
  readonly label: string;
  readonly kind?: 'owned' | 'equipped' | 'preview';
}) {
  return (
    <View
      style={[
        homeStyles.statusBadge,
        kind === 'equipped' && homeStyles.equippedBadge,
        kind === 'preview' && homeStyles.previewBadge,
      ]}
    >
      {kind === 'equipped' && <HomeCheck />}
      <Text
        style={[
          homeStyles.statusBadgeText,
          kind === 'equipped' && homeStyles.equippedText,
          kind === 'preview' && homeStyles.previewText,
        ]}
      >
        {label}
      </Text>
    </View>
  );
}

export function HomeBadge({ children, wallet = false }: { children: ReactNode; wallet?: boolean }) {
  return (
    <View style={[homeStyles.badge, wallet && homeStyles.wallet]}>
      <Text style={[homeStyles.badgeText, wallet && homeStyles.ink]}>{children}</Text>
    </View>
  );
}

export function HomeNotice({
  title,
  children,
  warning = false,
}: {
  title: string;
  children?: ReactNode;
  warning?: boolean;
}) {
  return (
    <View style={[homeStyles.notice, warning && homeStyles.warningNotice]}>
      <Text
        accessibilityLiveRegion="polite"
        style={[homeStyles.noticeTitle, warning && homeStyles.ink]}
      >
        {title}
      </Text>
      {typeof children === 'string' ? <Text style={homeStyles.caption}>{children}</Text> : children}
    </View>
  );
}

export function HomeProgress({ progress, goal }: { progress: number; goal: number }) {
  const percentage = `${Math.min(1, Math.max(0, progress / goal)) * 100}%` as `${number}%`;
  return (
    <View
      accessibilityRole="progressbar"
      accessibilityValue={{ min: 0, max: goal, now: progress, text: `${progress} / ${goal}` }}
      style={homeStyles.progressTrack}
    >
      <View style={[homeStyles.progressFill, { width: percentage }]} />
    </View>
  );
}

export const homeStyles = StyleSheet.create({
  money: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 4,
    borderRadius: 999,
    paddingLeft: 8,
    paddingRight: 10,
    minHeight: 36,
    backgroundColor: homeColors.warningSoft,
    alignSelf: 'flex-start',
  },
  moneyText: { color: homeColors.textPrimary, fontSize: 14, lineHeight: 20, fontWeight: '700' },
  price: {
    minHeight: 22,
    minWidth: 76,
    backgroundColor: homeColors.page,
    justifyContent: 'center',
    paddingLeft: 6,
    paddingRight: 8,
    gap: 3,
  },
  priceText: { color: homeColors.textPrimary, fontSize: 11, lineHeight: 16 },
  heroMoney: {
    minHeight: 28,
    paddingLeft: 8,
    paddingRight: 12,
    paddingVertical: 2,
    maxWidth: '100%',
    flexShrink: 1,
    gap: 8,
    backgroundColor: homeColors.surface,
  },
  heroMoneyText: { fontSize: 18, lineHeight: 26, flexShrink: 1 },
  statValue: { color: homeColors.brand, fontSize: 26, lineHeight: 37, fontWeight: '700' },
  stat: { flex: 1, minWidth: 90, gap: 0 },
  alignedRow: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    gap: 8,
  },
  statusBadge: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 4,
    minHeight: 22,
    minWidth: 76,
    borderRadius: 999,
    paddingHorizontal: 8,
    paddingVertical: 3,
    alignSelf: 'center',
    backgroundColor: homeColors.accentSoft,
  },
  statusBadgeText: { color: homeColors.brand, fontSize: 11, lineHeight: 16, fontWeight: '700' },
  equippedBadge: { backgroundColor: homeColors.brand },
  equippedText: { color: homeColors.onCta },
  previewBadge: { backgroundColor: homeColors.surface },
  previewText: { color: homeColors.textPrimary },
  hero: {
    padding: 0,
    borderRadius: 24,
    overflow: 'hidden',
  },
  heroArt: { paddingHorizontal: 8 },
  portraitCard: { alignItems: 'center', backgroundColor: homeColors.accentSoft },
  portraitArt: { width: 208, maxWidth: '100%' },
  smallPortraitArt: { width: 132, maxWidth: '100%', alignSelf: 'center' },
  previewBadgeRow: { position: 'absolute', top: 12, left: 12 },
  catalogControls: {
    marginHorizontal: -16,
    paddingHorizontal: 16,
    marginTop: -12,
    gap: 8,
    paddingBottom: 12,
    backgroundColor: homeColors.surface,
  },
  primaryTabs: {
    flexDirection: 'row',
    marginHorizontal: -16,
    paddingHorizontal: 24,
    paddingTop: 12,
    backgroundColor: homeColors.surface,
  },
  primaryTab: { flex: 1, minWidth: 0, borderRadius: 0, borderWidth: 0, minHeight: 44 },
  filter: {
    minHeight: 44,
    paddingHorizontal: 10,
    justifyContent: 'center',
    borderRadius: 999,
    backgroundColor: homeColors.surface,
  },
  activeFilter: { backgroundColor: homeColors.accentSoft },
  filterText: {
    color: homeColors.textSecondary,
    fontSize: 12,
    lineHeight: 18,
    fontWeight: '700',
  },
  filterActiveText: { color: homeColors.brand },
  collectionTitle: {
    flex: 1,
    color: homeColors.textPrimary,
    fontSize: 16,
    lineHeight: 22,
    fontWeight: '700',
  },
  garmentHint: {
    paddingTop: 12,
    paddingBottom: 12,
    color: homeColors.textSecondary,
    fontSize: 12,
    lineHeight: 18,
  },
  equippedTile: { borderWidth: 2, borderColor: homeColors.brand },
  footerCopy: { flex: 1, color: homeColors.textSecondary, fontSize: 12, lineHeight: 18 },
  balanceCard: {
    padding: 12,
    borderRadius: 24,
    borderWidth: 1,
    borderColor: homeColors.borderSubtle,
    backgroundColor: homeColors.warningSoft,
    gap: 8,
  },
  balanceValue: {
    color: homeColors.textPrimary,
    fontSize: 28,
    lineHeight: 39,
    fontWeight: '700',
  },
  coinRow: { flexDirection: 'row', alignItems: 'center', gap: 12 },
  receiptScroll: { paddingHorizontal: 16, paddingTop: 24, paddingBottom: 32, gap: 20, flexGrow: 1 },
  receiptHeading: { minHeight: 66, alignItems: 'center', gap: 4 },
  receiptTitle: {
    color: homeColors.textPrimary,
    fontSize: 22,
    lineHeight: 32,
    fontWeight: '700',
    textAlign: 'center',
  },
  receiptHint: {
    color: homeColors.textSecondary,
    fontSize: 14,
    lineHeight: 20,
    textAlign: 'center',
  },
  receiptBalance: {
    marginHorizontal: 8,
    minHeight: 52,
    paddingHorizontal: 16,
    paddingVertical: 10,
    borderRadius: 16,
    borderWidth: 1,
    borderColor: homeColors.borderSubtle,
    backgroundColor: homeColors.surface,
    gap: 8,
  },
  receiptFooter: { paddingTop: 24 },

  root: { flex: 1, minHeight: 0, backgroundColor: homeColors.page },
  body: { color: homeColors.textPrimary, fontSize: 14, lineHeight: 20 },
  ink: { color: homeColors.textPrimary },
  heading: { color: homeColors.textPrimary, fontSize: 19, lineHeight: 27, fontWeight: '700' },
  sectionTitle: {
    color: homeColors.textPrimary,
    fontSize: 16,
    lineHeight: 22,
    fontWeight: '700',
  },
  caption: { color: homeColors.textSecondary, fontSize: 12, lineHeight: 17, fontWeight: '400' },
  hint: { color: homeColors.textSecondary, fontSize: 14, lineHeight: 20 },
  scroll: { paddingHorizontal: 24, paddingTop: 12, gap: 12, paddingBottom: 32 },
  settings: { gap: 0 },
  titleRow: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    alignItems: 'flex-start',
    justifyContent: 'space-between',
    gap: 8,
  },
  identity: { flex: 1, minWidth: 140, gap: 4 },
  badge: {
    backgroundColor: homeColors.accentSoft,
    borderRadius: nativeLightTokens.radius.full,
    paddingHorizontal: 12,
    paddingVertical: 6,
    alignSelf: 'flex-start',
  },
  wallet: { backgroundColor: homeColors.warningSoft },
  badgeText: { color: homeColors.brand, fontSize: 12, lineHeight: 17, fontWeight: '700' },
  sceneStatus: { flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', gap: 8 },
  actions: { flexDirection: 'row', flexWrap: 'wrap', gap: 8 },
  grow: { flex: 1, minWidth: 120 },
  cancel: { minWidth: 92 },
  button: {
    flexDirection: 'row',
    gap: 8,
    backgroundColor: homeColors.cta,
    borderColor: homeColors.cta,
    borderRadius: 16,
    borderWidth: 0,
    minHeight: 52,
    paddingHorizontal: 12,
    paddingVertical: 12,
  },
  buttonLabel: {
    color: homeColors.onCta,
    textAlign: 'center',
    fontSize: 15,
    lineHeight: 21,
    fontWeight: '700',
  },
  secondaryButton: {
    backgroundColor: homeColors.surface,
    minHeight: 48,
    borderWidth: 1,
    borderColor: homeColors.borderSubtle,
  },
  secondaryButtonLabel: { color: homeColors.textPrimary },
  disabledButton: {
    backgroundColor: homeColors.disabledSurface,
    borderColor: homeColors.disabledSurface,
  },
  disabledButtonLabel: { color: homeColors.disabledContent },
  primaryButtonPressed: {
    backgroundColor: myRoomColors.primaryPressed,
    borderColor: myRoomColors.primaryPressed,
  },
  secondaryButtonPressed: { backgroundColor: homeColors.accentSoft },
  pressed: { opacity: 0.78 },
  row: {
    backgroundColor: homeColors.surface,
    borderBottomWidth: 1,
    borderColor: homeColors.borderSubtle,
    paddingVertical: 16,
    minHeight: 76,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    gap: 12,
  },
  rowCopy: { flex: 1, minWidth: 0, gap: 6 },
  chevron: { width: 20, height: 20, flexShrink: 0 },
  backChevron: { transform: [{ rotate: '180deg' }] },
  back: { width: 48, height: 48, alignItems: 'center', justifyContent: 'center' },
  editor: { flex: 1, minHeight: 0 },
  previewHeader: { paddingHorizontal: 16, paddingTop: 8, gap: 12 },
  list: {
    paddingHorizontal: 24,
    gap: 12,
    paddingBottom: 12,
    backgroundColor: homeColors.surface,
  },
  listRow: { gap: 12, alignItems: 'flex-start' },
  tile: {
    minWidth: 0,
    backgroundColor: homeColors.surface,
    borderWidth: 1,
    borderColor: homeColors.borderSubtle,
    borderRadius: 16,
    overflow: 'hidden',
    padding: 8,
    gap: 4,
    minHeight: 132,
    alignItems: 'center',
    justifyContent: 'center',
    paddingBottom: 10,
  },
  selectedTile: {
    backgroundColor: homeColors.surface,
    borderColor: homeColors.brand,
    borderWidth: 2,
  },
  future: { gap: 4 },
  thumbnail: { width: '100%', height: 70 },
  tileName: {
    color: homeColors.textPrimary,
    fontSize: 12,
    lineHeight: 18,
    fontWeight: '700',
    textAlign: 'center',
  },
  tileStatus: {
    color: homeColors.brand,
    fontSize: 11,
    lineHeight: 16,
    fontWeight: '400',
    textAlign: 'center',
  },
  tabs: { gap: 8, paddingVertical: 2 },
  tab: {
    borderWidth: 1,
    borderColor: homeColors.borderSubtle,
    backgroundColor: homeColors.surface,
    borderRadius: nativeLightTokens.radius.full,
    minHeight: 44,
    minWidth: 54,
    paddingHorizontal: 16,
    paddingVertical: 10,
    alignItems: 'center',
    justifyContent: 'center',
  },
  selectedTab: {
    backgroundColor: homeColors.surface,
    borderWidth: 0,
    paddingHorizontal: 16,
    paddingVertical: 10,
  },
  tabText: { color: homeColors.textSecondary, fontSize: 14, lineHeight: 20, fontWeight: '700' },
  tabUnderline: {
    position: 'absolute',
    bottom: 0,
    width: 40,
    height: 3,
    borderRadius: 2,
    backgroundColor: homeColors.brand,
  },
  selectedTabText: { color: homeColors.brand },
  removeAction: {
    alignSelf: 'flex-start',
    paddingVertical: 4,
    minHeight: 44,
    justifyContent: 'center',
  },
  removeLabel: { color: homeColors.textSecondary, fontSize: 12, lineHeight: 17 },
  notice: {
    padding: 16,
    borderRadius: 16,
    borderWidth: 1,
    borderColor: homeColors.borderSubtle,
    backgroundColor: homeColors.surface,
    gap: 8,
  },
  warningNotice: { backgroundColor: homeColors.surface },
  noticeTitle: { color: homeColors.brand, fontSize: 13, lineHeight: 19, fontWeight: '700' },
  noticeActions: { gap: 8 },
  footer: {
    paddingHorizontal: 24,
    paddingTop: 12,
    gap: 8,
    backgroundColor: homeColors.surface,
  },
  card: {
    padding: 12,
    borderRadius: 24,
    borderWidth: 1,
    borderColor: homeColors.borderSubtle,
    gap: 8,
    backgroundColor: homeColors.surface,
  },
  claimedCard: { backgroundColor: homeColors.surface },
  expiredCard: { opacity: 0.66 },
  countRow: { flexDirection: 'row', flexWrap: 'wrap', gap: 12 },
  countCard: {
    flex: 1,
    minWidth: 110,
    padding: 16,
    gap: 8,
    borderRadius: 20,
    backgroundColor: homeColors.surface,
  },
  count: { color: homeColors.textPrimary, fontSize: 30, lineHeight: 44, fontWeight: '700' },
  questCountCard: { gap: 4, borderRadius: 16 },
  questCount: { fontSize: 24, lineHeight: 35 },
  questHeading: { fontSize: 22, lineHeight: 32 },
  hubTitle: { color: homeColors.textPrimary, fontSize: 24, lineHeight: 35, fontWeight: '700' },
  hubCard: { padding: 20, gap: 12, borderRadius: 20, backgroundColor: homeColors.surface },
  progressTrack: {
    width: '100%',
    height: 6,
    borderRadius: 3,
    backgroundColor: homeColors.borderSubtle,
    overflow: 'hidden',
  },
  progressFill: { height: '100%', borderRadius: 3, backgroundColor: homeColors.brand },
  modalRoot: {
    flex: 1,
    justifyContent: 'flex-end',
    paddingHorizontal: 20,
    paddingBottom: 24,
    backgroundColor: '#1E1B1866',
  },
  modalCard: { padding: 24, backgroundColor: homeColors.surface, borderRadius: 24, gap: 16 },
  modalScroll: { flexGrow: 0, maxHeight: '100%' },
  confirmationImage: { width: 96, height: 96, alignSelf: 'center' },
  priceSummary: {
    padding: 12,
    borderRadius: 16,
    backgroundColor: homeColors.page,
    gap: 8,
  },
  receiptRow: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    justifyContent: 'space-between',
    gap: 8,
  },
});
