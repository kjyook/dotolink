import { Image } from 'expo-image';
import { useEffect, useState, type ReactNode } from 'react';
import { Animated, Easing, Pressable, ScrollView, StyleSheet, View } from 'react-native';

import { Text } from '../../../components/ui';
import type { PetCard } from '../model/pet-cards';
import { PET_PEEK_IMAGE } from './pet-assets';
import { PetIcon } from './pet-icons';
import { PET_COLORS, PET_FLOATING_SHADOW, PET_MIN_TOUCH, PET_PEEK_SIZE } from './pet-theme';

/** Count bubble on the pet's head (Figma 01 · 알림 수, 19pt). */
export function PetCountBadge({ count }: Readonly<{ count: number }>) {
  if (count <= 0) return null;
  return (
    <View testID="pet-count-badge" pointerEvents="none" style={styles.headBadge} accessible={false}>
      <Text textRole="caption" style={styles.headBadgeLabel}>{count > 9 ? '9+' : count}</Text>
    </View>
  );
}

/** Spring entrance; with Reduced Motion the element is simply there (R3). */
function useEntrance(reducedMotion: boolean, speed: number, bounciness: number) {
  const [enter] = useState(() => new Animated.Value(reducedMotion ? 1 : 0));
  useEffect(() => {
    if (reducedMotion) { enter.setValue(1); return; }
    Animated.spring(enter, { toValue: 1, useNativeDriver: true, speed, bounciness }).start();
  }, [bounciness, enter, reducedMotion, speed]);
  return enter;
}

/** Interaction bar under the pet (Figma 02 · 상호작용 바): 말 걸기 · 알림 · 더보기 as icons. */
export function PetBar({
  left,
  top,
  badge,
  cardsExpanded,
  reducedMotion = false,
  onTalk,
  onToggleCards,
  onMore,
}: Readonly<{
  left: number;
  top: number;
  badge: number;
  cardsExpanded: boolean;
  reducedMotion?: boolean;
  onTalk: () => void;
  onToggleCards: () => void;
  onMore: () => void;
}>) {
  const enter = useEntrance(reducedMotion, 22, 9);
  return (
    <Animated.View testID="pet-bar" style={[styles.bar, PET_FLOATING_SHADOW, {
      left,
      top,
      opacity: enter.interpolate({ inputRange: [0, 0.5, 1], outputRange: [0, 1, 1] }),
      transform: [
        { translateY: enter.interpolate({ inputRange: [0, 1], outputRange: [-6, 0] }) },
        { scale: enter.interpolate({ inputRange: [0, 1], outputRange: [0.82, 1] }) },
      ],
    }]}>
      <Pressable cssInterop={false} accessibilityRole="button" accessibilityLabel="다람쥐에게 말 걸기" onPress={onTalk} hitSlop={BAR_BUTTON_SLOP} style={({ pressed }) => [styles.barButton, pressed && styles.pressed]}>
        <PetIcon name="pencil-action" />
      </Pressable>
      <View style={styles.divider} />
      <Pressable cssInterop={false}
        accessibilityRole="button"
        accessibilityLabel={cardsExpanded ? '알림 접기' : badge > 0 ? `알림 ${badge}개 펼치기` : '알림 펼치기'}
        accessibilityState={{ expanded: cardsExpanded }}
        onPress={onToggleCards}
        hitSlop={BAR_BUTTON_SLOP} style={({ pressed }) => [styles.barButton, cardsExpanded && styles.barButtonActive, pressed && styles.pressed]}
      >
        <PetIcon name="bell-action" />
        {!cardsExpanded && badge > 0 ? (
          <View style={styles.barBadge}><Text textRole="caption" style={styles.barBadgeLabel}>{badge > 9 ? '9+' : badge}</Text></View>
        ) : null}
      </Pressable>
      <View style={styles.divider} />
      <Pressable cssInterop={false} accessibilityRole="button" accessibilityLabel="더보기" onPress={onMore} hitSlop={BAR_BUTTON_SLOP} style={({ pressed }) => [styles.barButton, pressed && styles.pressed]}>
        <PetIcon name="more-action" />
      </Pressable>
    </Animated.View>
  );
}
export const PET_BAR_SIZE = Object.freeze({ width: 152, height: 44 });

function CardIcon({ kind }: Readonly<{ kind: PetCard['kind'] }>) {
  if (kind === 'done') {
    return <View style={[styles.cardIcon, styles.cardIconDone]}><PetIcon name="check-white" size={15} /></View>;
  }
  return (
    <View style={[styles.cardIcon, styles.cardIconSoft]}>
      <PetIcon name={kind === 'progress' ? 'clock-action' : 'bell-action'} size={15} />
    </View>
  );
}

/** Cards pop in from below (prototype `notein`). */
function CardEnter({ cardKey, children, reducedMotion }: Readonly<{ cardKey: string; children: ReactNode; reducedMotion: boolean }>) {
  const enter = useEntrance(reducedMotion, 18, 8);
  return (
    <Animated.View testID={`pet-card-enter-${cardKey}`} style={{
      opacity: enter.interpolate({ inputRange: [0, 0.6, 1], outputRange: [0, 1, 1] }),
      transform: [
        { translateY: enter.interpolate({ inputRange: [0, 1], outputRange: [8, 0] }) },
        { scale: enter.interpolate({ inputRange: [0, 1], outputRange: [0.92, 1] }) },
      ],
    }}>
      {children}
    </Animated.View>
  );
}

/** Progress fill that keeps creeping forward while the pet is working. */
function ProgressTrack({ reducedMotion }: Readonly<{ reducedMotion: boolean }>) {
  const [fill] = useState(() => new Animated.Value(reducedMotion ? 0.6 : 0.1));
  useEffect(() => {
    if (reducedMotion) return;
    const run = Animated.timing(fill, { toValue: 0.92, duration: 1400, easing: Easing.out(Easing.quad), useNativeDriver: true });
    run.start();
    return () => run.stop();
  }, [fill, reducedMotion]);
  return (
    <View style={styles.track}>
      <Animated.View style={[styles.trackFill, { transformOrigin: 'left', transform: [{ scaleX: fill }] }]} />
    </View>
  );
}

/** Card stack above (or below) the pet (Figma 05/06/08/10/11). Long press or the a11y action dismisses. */
export function PetCardStack({
  cards,
  overflow,
  expanded,
  left,
  top,
  width,
  maxHeight,
  reducedMotion = false,
  onPress,
  onDismiss,
}: Readonly<{
  cards: readonly PetCard[];
  overflow: number;
  expanded: boolean;
  left: number;
  top: number;
  width: number;
  maxHeight: number;
  reducedMotion?: boolean;
  onPress: (card: PetCard) => void;
  onDismiss: (card: PetCard) => void;
}>) {
  if (cards.length === 0) return null;
  // Every real card can be cleared locally, progress included; that never cancels the job (R4).
  const dismissable = (card: PetCard) => card.kind === 'progress' || card.action.kind !== 'none';
  const content = cards.map((card) => (
    <CardEnter key={card.key} cardKey={card.key} reducedMotion={reducedMotion}>
    <Pressable cssInterop={false}
      testID={`pet-card-${card.key}`}
      accessibilityRole="button"
      accessibilityLabel={`${card.title}. ${card.subtitle}`}
      accessibilityActions={dismissable(card) ? [{ name: 'dismiss', label: '닫기' }] : undefined}
      onAccessibilityAction={(event) => { if (event.nativeEvent.actionName === 'dismiss') onDismiss(card); }}
      onPress={() => onPress(card)}
      onLongPress={dismissable(card) ? () => onDismiss(card) : undefined}
      style={({ pressed }) => [styles.card, PET_FLOATING_SHADOW, card.kind === 'progress' && styles.cardProgress, pressed && styles.pressed]}
    >
      <CardIcon kind={card.kind} />
      <View style={styles.cardCopy}>
        <Text textRole="label" style={styles.cardTitle} numberOfLines={1}>{card.title}</Text>
        <Text textRole="caption" style={styles.cardSubtitle} numberOfLines={1}>{card.subtitle}</Text>
        {card.kind === 'progress' ? <ProgressTrack reducedMotion={reducedMotion} /> : null}
      </View>
      {expanded && dismissable(card) ? (
        <Pressable cssInterop={false} accessibilityRole="button" accessibilityLabel={`${card.title} 닫기`} hitSlop={10} onPress={() => onDismiss(card)} style={styles.cardClose}>
          <PetIcon name="close-ink" size={13} />
        </Pressable>
      ) : card.kind === 'info' && card.action.kind !== 'none' ? <PetIcon name="chevron-right-tertiary" size={16} /> : null}
    </Pressable>
    </CardEnter>
  ));
  return (
    <View testID="pet-card-stack" pointerEvents="box-none" style={[styles.stack, { left, top, width, maxHeight }]}>
      {expanded ? <ScrollView style={{ maxHeight }} contentContainerStyle={styles.stackContent}>{content}</ScrollView> : content}
      {!expanded && overflow > 0 ? (
        <Text textRole="caption" style={styles.overflow} accessibilityLabel={`알림 ${overflow}개 더 있음`}>+{overflow}</Text>
      ) : null}
    </View>
  );
}
export const PET_CARD_HEIGHT = 61;

/** Hidden state: static peek at the right edge (Figma 14 · 30×55). */
export function PetPeek({ top, reducedMotion = false, onPress }: Readonly<{ top: number; reducedMotion?: boolean; onPress: () => void }>) {
  const enter = useEntrance(reducedMotion, 16, 10);
  return (
    <Animated.View testID="pet-peek-slot" style={[styles.peekSlot, { top, transform: [{ translateX: enter.interpolate({ inputRange: [0, 1], outputRange: [34, 0] }) }] }]}>
    <Pressable cssInterop={false}
      testID="pet-peek"
      accessibilityRole="button"
      accessibilityLabel="숨긴 다람쥐 다시 부르기"
      onPress={onPress}
      style={styles.peek}
    >
      <Image source={PET_PEEK_IMAGE} contentFit="contain" accessible={false} style={styles.peekImage} />
    </Pressable>
    </Animated.View>
  );
}

// The 42pt pill fits the 44pt bar; one point of slop above and below keeps the 44pt target (R13).
const BAR_BUTTON_SLOP = { top: 1, bottom: 1, left: 0, right: 0 } as const;

const styles = StyleSheet.create({
  pressed: { opacity: 0.72 },
  headBadge: {
    position: 'absolute',
    top: 2,
    right: 1,
    minWidth: 19,
    height: 19,
    paddingHorizontal: 4,
    borderRadius: 10,
    borderWidth: 2,
    borderColor: PET_COLORS.bar,
    backgroundColor: PET_COLORS.badge,
    alignItems: 'center',
    justifyContent: 'center',
  },
  headBadgeLabel: { color: PET_COLORS.card, fontSize: 10, lineHeight: 12, fontWeight: '700' },
  bar: {
    position: 'absolute',
    flexDirection: 'row',
    alignItems: 'center',
    width: 152,
    height: 44,
    paddingHorizontal: 6,
    borderRadius: 22,
    backgroundColor: PET_COLORS.bar,
    borderWidth: 1,
    borderColor: PET_COLORS.border,
  },
  barButton: { flex: 1, height: PET_MIN_TOUCH - 2, alignItems: 'center', justifyContent: 'center', borderRadius: 20 },
  barButtonActive: { backgroundColor: PET_COLORS.soft },
  divider: { width: 1, height: 18, backgroundColor: PET_COLORS.border },
  barBadge: {
    position: 'absolute',
    top: 4,
    left: 23,
    minWidth: 14,
    height: 14,
    paddingHorizontal: 2,
    borderRadius: 7,
    borderWidth: 2,
    borderColor: PET_COLORS.bar,
    backgroundColor: PET_COLORS.action,
    alignItems: 'center',
    justifyContent: 'center',
  },
  barBadgeLabel: { color: PET_COLORS.card, fontSize: 8, lineHeight: 9, fontWeight: '700' },
  stack: { position: 'absolute', gap: 7 },
  stackContent: { gap: 7 },
  card: {
    flexDirection: 'row',
    alignItems: 'center',
    minHeight: 54,
    paddingLeft: 10,
    paddingRight: 12,
    gap: 11,
    borderRadius: 16,
    backgroundColor: PET_COLORS.card,
    borderWidth: 1,
    borderColor: PET_COLORS.border,
  },
  cardProgress: { minHeight: 64 },
  cardIcon: { width: 28, height: 28, borderRadius: 14, alignItems: 'center', justifyContent: 'center' },
  cardIconDone: { backgroundColor: PET_COLORS.action },
  cardIconSoft: { backgroundColor: PET_COLORS.soft },
  cardCopy: { flex: 1, gap: 2 },
  cardTitle: { color: PET_COLORS.ink, fontSize: 13, lineHeight: 17, fontWeight: '700' },
  cardSubtitle: { color: PET_COLORS.tertiary, fontSize: 11, lineHeight: 15, fontWeight: '400' },
  track: { marginTop: 4, height: 3, borderRadius: 2, backgroundColor: PET_COLORS.border, overflow: 'hidden' },
  trackFill: { width: '100%', height: 3, borderRadius: 2, backgroundColor: PET_COLORS.action },
  cardClose: { width: 24, height: 24, borderRadius: 12, alignItems: 'center', justifyContent: 'center', backgroundColor: PET_COLORS.page },
  overflow: { alignSelf: 'flex-end', color: PET_COLORS.secondary, paddingHorizontal: 8 },
  // A hitSlop past the 30pt slot would be clipped by it, so the slot itself is the 44pt target (R13).
  peekSlot: { position: 'absolute', right: 0, width: PET_MIN_TOUCH, height: PET_PEEK_SIZE.height },
  peek: { width: PET_MIN_TOUCH, height: PET_PEEK_SIZE.height, alignItems: 'flex-end' },
  peekImage: { width: PET_PEEK_SIZE.width, height: PET_PEEK_SIZE.height },
});
