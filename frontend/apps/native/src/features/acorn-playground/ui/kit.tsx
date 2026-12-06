import { useId, useState, type ReactNode } from 'react';
import { Pressable, StyleSheet, View, type StyleProp, type TextStyle, type ViewStyle } from 'react-native';
import { Image } from 'expo-image';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import Svg, { Defs, LinearGradient, Rect, Stop } from 'react-native-svg';
import { Text } from '../../../components/ui';
import { PLAYGROUND_ART, PLAYGROUND_UI, VILLAGE_BACKDROP } from '../assets';
import { translateText } from '../../../components/ui/localization';

/** Figma playground palette (G1–G8, R1–R4). */
export const C = {
  ink: '#3A2418',
  brown: '#6B4632',
  wood: '#7E5034',
  woodDark: '#5A3622',
  rowDark: '#5E3A26',
  rowEdge: '#4A2C1C',
  cream: '#FFF4DF',
  creamDeep: '#F3E2C8',
  paper: '#F7EBD8',
  line: '#E6D3B8',
  muted: '#9C7F68',
  tan: '#E8CDB0',
  yellow: '#FFD86B',
  orange: '#FFA51F',
  orangeDark: '#C76E0A',
  green: '#2FAE63',
  greenDark: '#1E7A44',
  blue: '#2E8EF0',
  blueDark: '#1A5FA8',
  danger: '#D9534F',
} as const;

/**
 * Vertical gradient fill behind a rounded box (react-native-svg; no extra dependency). The corner
 * radius is clamped to the measured box so a pill stays a pill (SVG clamps rx/ry independently).
 */
export function GradientFill({ colors, radius = 0 }: { colors: readonly [string, string]; radius?: number }) {
  const id = useId().replace(/:/g, '');
  const [size, setSize] = useState<{ width: number; height: number } | null>(null);
  const r = size ? Math.min(radius, size.width / 2, size.height / 2) : 0;
  return (
    <View
      pointerEvents="none"
      style={StyleSheet.absoluteFill}
      onLayout={(event) => {
        const { width, height } = event.nativeEvent.layout;
        if (!size || size.width !== width || size.height !== height) setSize({ width, height });
      }}
    >
      {size ? (
        <Svg width={size.width} height={size.height}>
          <Defs>
            <LinearGradient id={id} x1="0" y1="0" x2="0" y2="1">
              <Stop offset="0" stopColor={colors[0]} />
              <Stop offset="1" stopColor={colors[1]} />
            </LinearGradient>
          </Defs>
          <Rect x="0" y="0" width={size.width} height={size.height} rx={r} ry={r} fill={`url(#${id})`} />
        </Svg>
      ) : null}
    </View>
  );
}

/** Kakao text: bold by default, regular on request (the app's KakaoOTF resolver picks the face). */
export function KText({
  children,
  size,
  color = C.ink,
  regular = false,
  style,
  lines,
  center = false,
  header = false,
  translate = true,
}: {
  children: ReactNode;
  size: number;
  color?: string;
  regular?: boolean;
  style?: StyleProp<TextStyle>;
  lines?: number;
  center?: boolean;
  header?: boolean;
  /** 닉네임 같은 콘텐츠를 그릴 때 `false`를 준다. 기본은 UI 문구로 보고 표시 언어로 바꾼다. */
  translate?: boolean;
}) {
  return (
    <Text
      translate={translate}
      accessibilityRole={header ? 'header' : undefined}
      numberOfLines={lines}
      maxFontSizeMultiplier={1.6}
      style={[
        { fontSize: size, color, fontWeight: regular ? '400' : '700', lineHeight: Math.round(size * 1.3) },
        center ? { textAlign: 'center' } : null,
        style,
      ]}
    >
      {children}
    </Text>
  );
}

/** White display title with the hard brown drop of the Figma titles. */
export function TitleText({
  children,
  size = 26,
  color = '#FFFFFF',
  style,
  header = false,
  left = false,
}: {
  children: ReactNode;
  size?: number;
  color?: string;
  style?: StyleProp<TextStyle>;
  header?: boolean;
  left?: boolean;
}) {
  const shadow =
    color === '#FFFFFF' || color === C.orange
      ? { textShadowColor: C.brown, textShadowOffset: { width: 0, height: size >= 34 ? 4 : 3 }, textShadowRadius: 0.5 }
      : null;
  return (
    <KText size={size} color={color} header={header} center={!left} style={[shadow, style]}>
      {children}
    </KText>
  );
}

/** Village art over the whole page (bottom included) with the Figma scrim. */
export function PlaygroundBackdrop({ children, dim = 0 }: { children: ReactNode; dim?: number }) {
  return (
    <View style={styles.backdrop}>
      <Image source={VILLAGE_BACKDROP} contentFit="cover" accessible={false} style={StyleSheet.absoluteFill} />
      <Svg pointerEvents="none" style={StyleSheet.absoluteFill} width="100%" height="100%">
        <Defs>
          <LinearGradient id="playground-scrim" x1="0" y1="0" x2="0" y2="1">
            <Stop offset="0" stopColor="#3A2418" stopOpacity={0.4} />
            <Stop offset="0.3" stopColor="#3A2418" stopOpacity={0.2} />
            <Stop offset="1" stopColor="#3A2418" stopOpacity={0.25} />
          </LinearGradient>
        </Defs>
        <Rect x="0" y="0" width="100%" height="100%" fill="url(#playground-scrim)" />
      </Svg>
      {dim > 0 ? <View pointerEvents="none" style={[StyleSheet.absoluteFill, { backgroundColor: `rgba(46,28,16,${dim})` }]} /> : null}
      {children}
    </View>
  );
}

/** Acorn coin pill (balance only: acorns cannot be bought). */
export function AcornCount({ value, testID }: { value: number; testID?: string }) {
  return (
    <View style={styles.coin} accessible accessibilityLabel={translateText(`도토리 ${value}개`)} testID={testID}>
      <Image source={PLAYGROUND_ART.acornBrown} style={styles.coinIcon} accessible={false} />
      <KText size={18} color="#FFFFFF">
        {value}
      </KText>
    </View>
  );
}

/** Figma back button (44×44 brown disc, cream ring and chevron), centered title, right slot. */
export function PlaygroundHeader({ title, onBack, right }: { title: string; onBack: () => void; right?: ReactNode }) {
  const insets = useSafeAreaInsets();
  return (
    <View style={[styles.header, { paddingTop: insets.top + 8 }]}>
      <Pressable accessibilityRole="button" accessibilityLabel={translateText('뒤로')} onPress={onBack} hitSlop={6} style={styles.back} testID="playground-back">
        <Image source={PLAYGROUND_UI.back} style={styles.backImage} accessible={false} />
      </Pressable>
      <View style={styles.headerTitle} pointerEvents="none">
        {title ? (
          <TitleText size={26} header>
            {title}
          </TitleText>
        ) : null}
      </View>
      <View style={styles.headerRight}>{right}</View>
    </View>
  );
}

type Tone = 'orange' | 'green' | 'blue' | 'coral' | 'cream';
const TONES: Record<Tone, { face: readonly [string, string]; rim: string; text: string }> = {
  orange: { face: ['#FFD45E', '#FFA51F'], rim: '#C76E0A', text: '#FFFFFF' },
  green: { face: ['#7BE09F', '#2FAE63'], rim: '#1E7A44', text: '#FFFFFF' },
  blue: { face: ['#7CC8FF', '#2E8EF0'], rim: '#1A5FA8', text: '#FFFFFF' },
  coral: { face: ['#FFB86B', '#FF7A3D'], rim: '#C24E1A', text: '#FFFFFF' },
  cream: { face: ['#FFFFFF', '#FFF4DF'], rim: '#D9C3A3', text: C.brown },
};
/** Disabled or busy: a solid muted button (no translucency over the village art). */
const MUTED = { face: ['#D9CBB8', '#BFAE98'] as const, rim: '#9C8A74', text: '#FFFFFF' };

/**
 * Figma bubble button: gradient face over a darker rim offset below, a white gloss ellipse and a
 * Kakao Bold label. `size` picks the hub (52), wide (56) or odd-even pick (86) face height.
 */
export function CandyButton({
  label,
  sub,
  tone = 'orange',
  onPress,
  disabled = false,
  compact = false,
  size,
  testID,
  accessibilityHint,
  style,
}: {
  label: string;
  sub?: string;
  tone?: Tone;
  onPress: () => void;
  disabled?: boolean;
  compact?: boolean;
  size?: 'hub' | 'wide' | 'pick';
  testID?: string;
  accessibilityHint?: string;
  style?: StyleProp<ViewStyle>;
}) {
  const [pressed, setPressed] = useState(false);
  const kind = size ?? (compact ? 'hub' : 'wide');
  const face = kind === 'pick' ? 86 : kind === 'hub' ? 52 : 56;
  const drop = kind === 'pick' ? 6 : 5;
  const radius = kind === 'pick' ? 26 : face / 2;
  const colors = disabled ? MUTED : TONES[tone];
  const shift = pressed && !disabled ? drop - 2 : 0;
  const labelShadow =
    colors.text === '#FFFFFF' ? { textShadowColor: 'rgba(58,36,24,0.35)', textShadowOffset: { width: 0, height: 1 }, textShadowRadius: 1 } : null;
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={sub ? `${translateText(label)}, ${translateText(sub)}` : translateText(label)}
      accessibilityHint={accessibilityHint}
      accessibilityState={{ disabled }}
      disabled={disabled}
      onPress={onPress}
      onPressIn={() => setPressed(true)}
      onPressOut={() => setPressed(false)}
      testID={testID}
      style={[{ height: face + drop }, kind === 'hub' ? styles.hubWidth : null, style]}
    >
      <View style={[styles.rim, { top: drop, height: face, borderRadius: radius, backgroundColor: colors.rim }]} />
      <View style={[styles.face, { height: face, borderRadius: radius, top: shift }]}>
        <GradientFill colors={colors.face} radius={radius} />
        <View style={[styles.faceHighlight, { borderRadius: radius }]} />
        <KText size={kind === 'pick' ? 34 : 16} color={colors.text} center lines={1} style={labelShadow}>
          {label}
        </KText>
        {sub ? (
          <KText size={13} color={tone === 'cream' ? C.muted : 'rgba(255,255,255,0.92)'} center lines={1}>
            {sub}
          </KText>
        ) : null}
        <Image
          source={kind === 'pick' ? PLAYGROUND_UI.glossLarge : PLAYGROUND_UI.gloss}
          accessible={false}
          style={kind === 'pick' ? styles.glossLarge : styles.gloss}
        />
      </View>
    </Pressable>
  );
}

/** Wood board: 4pt dark rim, warm vertical gradient, 28pt corners. */
export function WoodPanel({ children, style }: { children: ReactNode; style?: StyleProp<ViewStyle> }) {
  return (
    <View style={[styles.wood, style]}>
      <GradientFill colors={['#A87650', '#7E5034']} radius={24} />
      {children}
    </View>
  );
}

/** Cream tray inside a wood board (Ten board, odd-even table). */
export function Tray({ children, style }: { children: ReactNode; style?: StyleProp<ViewStyle> }) {
  return (
    <View style={[styles.tray, style]}>
      <GradientFill colors={['#FFF4DF', '#F3DDBA']} radius={20} />
      {children}
    </View>
  );
}

/** White Figma card (bet card, cap card, result cards). */
export function CreamCard({ children, style }: { children: ReactNode; style?: StyleProp<ViewStyle> }) {
  return <View style={[styles.card, style]}>{children}</View>;
}

/** Cream ribbon pill with the brown outline and hard drop. */
export function Ribbon({ children, style }: { children: ReactNode; style?: StyleProp<ViewStyle> }) {
  return <View style={[styles.ribbon, style]}>{children}</View>;
}

export function Chip({ label, tone = 'brown' }: { label: string; tone?: 'brown' | 'cream' | 'green' | 'gold' }) {
  const palette = {
    brown: { bg: 'rgba(58,36,24,0.6)', fg: C.yellow, border: 'transparent' },
    cream: { bg: C.cream, fg: C.brown, border: C.line },
    green: { bg: '#2E9E5E', fg: '#FFFFFF', border: 'transparent' },
    gold: { bg: '#FFE9B8', fg: C.brown, border: C.orangeDark },
  }[tone];
  return (
    <View style={[styles.chip, { backgroundColor: palette.bg, borderColor: palette.border }]}>
      <KText size={tone === 'brown' ? 11 : 12} color={palette.fg}>
        {label}
      </KText>
    </View>
  );
}

/** Dark translucent caption pill that stays legible over the village art. */
export function CaptionPill({ children, style, testID }: { children: ReactNode; style?: StyleProp<ViewStyle>; testID?: string }) {
  return (
    <View style={[styles.caption, style]} testID={testID}>
      {children}
    </View>
  );
}

/** Centered notice with optional actions (loading, unavailable, error). */
export function PlaygroundNotice({ title, body, actions, testID }: { title: string; body?: string; actions?: ReactNode; testID?: string }) {
  return (
    <View style={styles.notice} testID={testID}>
      <CreamCard style={styles.noticeCard}>
        <KText size={22} color={C.ink} center header>
          {title}
        </KText>
        {body ? (
          <KText size={14} regular color={C.brown} center>
            {body}
          </KText>
        ) : null}
        {actions ? <View style={styles.noticeActions}>{actions}</View> : null}
      </CreamCard>
    </View>
  );
}

const styles = StyleSheet.create({
  backdrop: { flex: 1, backgroundColor: C.paper, overflow: 'hidden' },
  header: { flexDirection: 'row', alignItems: 'center', paddingHorizontal: 18, paddingBottom: 8, minHeight: 56 },
  back: { width: 44, height: 47 },
  backImage: { width: 44, height: 47 },
  headerTitle: { position: 'absolute', left: 72, right: 72, bottom: 14, alignItems: 'center' },
  headerRight: { marginLeft: 'auto', minHeight: 44, justifyContent: 'center' },
  coin: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
    backgroundColor: 'rgba(58,36,24,0.85)',
    borderWidth: 2,
    borderColor: 'rgba(255,244,223,0.9)',
    borderRadius: 999,
    paddingLeft: 6,
    paddingRight: 12,
    paddingVertical: 4,
  },
  coinIcon: { width: 28, height: 28 },
  hubWidth: { width: 84 },
  rim: { position: 'absolute', left: 0, right: 0 },
  face: { position: 'absolute', left: 0, right: 0, alignItems: 'center', justifyContent: 'center', overflow: 'hidden', gap: 2 },
  faceHighlight: { position: 'absolute', left: 0, right: 0, top: 0, bottom: 0, borderTopWidth: 3, borderColor: 'rgba(255,255,255,0.45)' },
  gloss: { position: 'absolute', left: 12, top: 4, width: 12, height: 7, transform: [{ rotate: '-20deg' }] },
  glossLarge: { position: 'absolute', left: 18, top: 6, width: 18, height: 10, transform: [{ rotate: '-20deg' }] },
  wood: {
    borderRadius: 28,
    borderWidth: 4,
    borderColor: C.woodDark,
    padding: 14,
    overflow: 'hidden',
    shadowColor: '#3A2418',
    shadowOpacity: 0.45,
    shadowRadius: 8,
    shadowOffset: { width: 0, height: 8 },
  },
  tray: { borderRadius: 20, overflow: 'hidden' },
  card: {
    backgroundColor: '#FFFFFF',
    borderRadius: 22,
    borderWidth: 1.5,
    borderColor: C.line,
    paddingHorizontal: 16,
    paddingVertical: 14,
    shadowColor: '#3A2418',
    shadowOpacity: 0.12,
    shadowRadius: 5,
    shadowOffset: { width: 0, height: 4 },
  },
  ribbon: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
    backgroundColor: C.cream,
    borderWidth: 2.5,
    borderColor: C.brown,
    borderRadius: 999,
    paddingHorizontal: 16,
    paddingVertical: 7,
    shadowColor: '#3A2418',
    shadowOpacity: 0.35,
    shadowRadius: 0,
    shadowOffset: { width: 0, height: 3 },
  },
  chip: { borderRadius: 8, paddingHorizontal: 8, paddingVertical: 3, alignSelf: 'flex-start', borderWidth: 1 },
  caption: {
    alignSelf: 'center',
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
    backgroundColor: 'rgba(58,36,24,0.85)',
    borderRadius: 999,
    paddingHorizontal: 14,
    paddingVertical: 8,
  },
  notice: { flex: 1, justifyContent: 'center', paddingHorizontal: 24 },
  noticeCard: { alignItems: 'center', gap: 10, paddingVertical: 28 },
  noticeActions: { alignSelf: 'stretch', gap: 12, marginTop: 8 },
});
