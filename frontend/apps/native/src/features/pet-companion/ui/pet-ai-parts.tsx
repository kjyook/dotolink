import { Image } from 'expo-image';
import { Pressable, StyleSheet, View } from 'react-native';

// Figma `04-round-badge · 32px` (5198:35047) is byte-identical to this existing app asset.
import acornBadge from '../../../../assets/map-theme/pinpop-saved-place-acorn-round-badge.png';

import { Text } from '../../../components/ui';
import { PET_DAILY_LIMIT, PET_PRICE, petRemainingToday } from '../model/pet-ai';
import { PET_COLORS } from './pet-theme';


const DOT_EMPTY = '#DDD3C5';

/** Figma 03 `도토리 잔액` (6790:2978) and 04 (6790:3087): balance row, divider, today's remaining questions. */
export function PetAcornBalanceCard({ mode, balance, used, testID }: Readonly<{
  /** `balance`: the talk sheet card (03). `after`: the confirm sheet's after-charge card (04). */
  mode: 'balance' | 'after';
  balance: number;
  used: number;
  testID?: string;
}>) {
  const remaining = petRemainingToday({ used });
  const shown = mode === 'after' ? balance - PET_PRICE : balance;
  const title = mode === 'after' ? '쓰고 나면' : '내 도토리';
  const detail = mode === 'after' ? `지금 ${balance}개에서 ${PET_PRICE}개가 빠져요` : `혼자 못 풀면 한 번에 ${PET_PRICE}개 써요`;
  return (
    <View testID={testID} style={styles.card} accessible accessibilityLabel={`${title} ${shown}개. ${detail}. 오늘 남은 질문 ${remaining}개, 하루 ${PET_DAILY_LIMIT}개`}>
      <View style={styles.row}>
        <Image source={acornBadge} contentFit="contain" accessible={false} style={styles.badge} />
        <View style={styles.copy}>
          <Text textRole="label" style={styles.title}>{title}</Text>
          <Text textRole="caption" style={styles.detail}>{detail}</Text>
        </View>
        <View style={styles.amount}>
          <Text textRole="title" style={styles.amountValue}>{String(shown)}</Text>
          <Text textRole="label" style={styles.amountUnit}>개</Text>
        </View>
      </View>
      <View style={styles.divider} />
      <View style={styles.row}>
        <Text textRole="caption" style={[styles.detail, styles.flex]}>오늘 남은 질문</Text>
        <View style={styles.dots}>
          {Array.from({ length: PET_DAILY_LIMIT }, (_, index) => (
            <View key={index} style={[styles.dot, { backgroundColor: index < remaining ? PET_COLORS.action : DOT_EMPTY }]} />
          ))}
        </View>
        <Text textRole="label" style={styles.count}>{`${remaining} / ${PET_DAILY_LIMIT}`}</Text>
      </View>
    </View>
  );
}

/** Figma 04 `물어본 말` (6790:3084). */
export function PetAskedQuestion({ question }: Readonly<{ question: string }>) {
  return (
    <View style={styles.asked}>
      <Text textRole="caption" style={styles.askedLabel}>물어본 말</Text>
      <Text textRole="label" style={styles.askedText}>{question}</Text>
    </View>
  );
}

/** Figma 04 `고정 하단 액션` (6790:3076): an outlined secondary next to the filled primary. */
export function PetTwoButtons({ secondary, primary, onSecondary, onPrimary, primaryTestID }: Readonly<{
  secondary: string;
  primary: string;
  onSecondary: () => void;
  onPrimary: () => void;
  primaryTestID?: string;
}>) {
  return (
    <View style={styles.buttons}>
      <Pressable cssInterop={false} accessibilityRole="button" accessibilityLabel={secondary} onPress={onSecondary}
        style={({ pressed }) => [styles.button, styles.secondary, pressed && styles.pressed]}>
        <Text textRole="label" style={styles.secondaryLabel}>{secondary}</Text>
      </Pressable>
      <Pressable cssInterop={false} testID={primaryTestID} accessibilityRole="button" accessibilityLabel={primary} onPress={onPrimary}
        style={({ pressed }) => [styles.button, styles.primary, pressed && styles.pressed]}>
        <Text textRole="label" style={styles.primaryLabel}>{primary}</Text>
      </Pressable>
    </View>
  );
}

const styles = StyleSheet.create({
  card: { gap: 12, paddingHorizontal: 16, paddingVertical: 14, borderRadius: 16, backgroundColor: PET_COLORS.page },
  row: { flexDirection: 'row', alignItems: 'center', gap: 12 },
  flex: { flex: 1 },
  badge: { width: 40, height: 40 },
  copy: { flex: 1, gap: 2 },
  title: { color: PET_COLORS.ink, fontSize: 13, fontWeight: '700' },
  detail: { color: PET_COLORS.secondary, fontSize: 12, fontWeight: '400' },
  amount: { flexDirection: 'row', alignItems: 'baseline', gap: 2 },
  amountValue: { color: PET_COLORS.ink, fontSize: 24, fontWeight: '700' },
  amountUnit: { color: PET_COLORS.ink, fontSize: 14, fontWeight: '700' },
  divider: { height: 1, backgroundColor: PET_COLORS.border },
  dots: { flexDirection: 'row', gap: 4 },
  dot: { width: 8, height: 8, borderRadius: 4 },
  count: { color: PET_COLORS.ink, fontSize: 13, fontWeight: '700' },
  asked: { gap: 4, paddingHorizontal: 14, paddingVertical: 12, borderRadius: 14, borderWidth: 1, borderColor: PET_COLORS.border, backgroundColor: PET_COLORS.card },
  askedLabel: { color: PET_COLORS.secondary, fontSize: 11, fontWeight: '400' },
  askedText: { color: PET_COLORS.ink, fontSize: 14, fontWeight: '700' },
  buttons: { flexDirection: 'row', gap: 8 },
  button: { flex: 1, height: 52, borderRadius: 16, alignItems: 'center', justifyContent: 'center', paddingHorizontal: 24 },
  secondary: { backgroundColor: PET_COLORS.card, borderWidth: 1, borderColor: PET_COLORS.borderStrong },
  primary: { backgroundColor: PET_COLORS.action },
  secondaryLabel: { color: PET_COLORS.ink, fontSize: 15, lineHeight: 23, fontWeight: '700', letterSpacing: -0.35 },
  primaryLabel: { color: PET_COLORS.onAction, fontSize: 15, lineHeight: 23, fontWeight: '700', letterSpacing: -0.35 },
  pressed: { opacity: 0.72 },
});
