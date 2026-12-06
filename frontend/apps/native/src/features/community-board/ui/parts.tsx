import { createContext, useContext, useEffect, type ReactNode } from 'react';
import { ActivityIndicator, Modal, Pressable, StyleSheet, View, type StyleProp, type ViewStyle } from 'react-native';
import { Image } from 'expo-image';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import type { CommunityAuthor, CommunityPlace, CommunityTopic } from '@pinpop/shared/community-board';
import { Text } from '../../../components/ui';
import { TitleText } from './title-text';
import { useNativeMyHomeRankingAvatar } from '../../my-home';
import { TOPIC_LABELS } from '../model/copy';
import { formatCount, relativeTime } from '../model/format';
import type { CommunitySession, CommunitySnapshot } from '../model/session';
import { Icon, type IconName } from './icons';
import { B, DEFAULT_AVATAR, TOPIC_TONE } from './theme';
import { translateText } from '../../../components/ui/localization';

/**
 * Status-bar space a board page still has to keep. Some tabs already start their content below the status bar, so the page
 * measures where it sits on screen instead of adding the full safe-area inset twice.
 */
export const PageTopInset = createContext<number | null>(null);

/** Figma app bar: 52 pt, Jua 18 title, a 24 pt leading glyph and a trailing slot. */
export function AppBar({ title, onBack, leading = 'left', right, testID }: {
  title: string; onBack: () => void; leading?: 'left' | 'x'; right?: ReactNode; testID?: string;
}) {
  const insets = useSafeAreaInsets();
  const top = useContext(PageTopInset) ?? insets.top;
  return (
    <View style={[styles.appBar, { paddingTop: top }]} testID={testID}>
      <Pressable onPress={onBack} hitSlop={10} style={styles.appBarLead} accessibilityRole="button"
        accessibilityLabel={translateText(leading === 'x' ? '닫기' : '뒤로')} testID="community-back">
        <Icon name={leading} size={leading === 'x' ? 22 : 24} color={B.ink} />
      </Pressable>
      <TitleText style={styles.appBarTitle} accessibilityRole="header" numberOfLines={1}>{title}</TitleText>
      <View style={styles.appBarRight}>{right}</View>
    </View>
  );
}

/** White 36 pt circle over the village hero. */
export function RoundButton({ icon, label, onPress, testID }: { icon: IconName; label: string; onPress: () => void; testID?: string }) {
  return (
    <Pressable onPress={onPress} hitSlop={4} style={styles.round} accessibilityRole="button" accessibilityLabel={translateText(label)} testID={testID}>
      <Icon name={icon} size={icon === 'more' ? 20 : 24} color={B.ink} />
    </Pressable>
  );
}

/** Feed topic filter chip: selected is filled chestnut. */
export function FilterChip({ label, selected, onPress }: { label: string; selected: boolean; onPress: () => void }) {
  return (
    <Pressable onPress={onPress} style={[styles.filter, selected ? styles.filterOn : null]} accessibilityRole="button"
      accessibilityState={{ selected }} hitSlop={{ top: 6, bottom: 6 }}>
      <Text style={[styles.filterText, selected ? styles.filterTextOn : null]}>{label}</Text>
    </Pressable>
  );
}

/** Composer topic chip: selected is peach with an orange outline. */
export function TopicPick({ label, selected, onPress }: { label: string; selected: boolean; onPress: () => void }) {
  return (
    <Pressable onPress={onPress} style={[styles.pick, selected ? styles.pickOn : null]} accessibilityRole="button"
      accessibilityState={{ selected }} hitSlop={{ top: 6, bottom: 6 }}>
      <Text style={[styles.pickText, selected ? styles.pickTextOn : null]}>{label}</Text>
    </Pressable>
  );
}

export function TopicBadge({ topic, large, onCard }: { topic: CommunityTopic; large?: boolean; onCard?: boolean }) {
  const tone = TOPIC_TONE[topic];
  return (
    <View style={[styles.badge, large ? styles.badgeLarge : null, { backgroundColor: onCard ? B.card : tone.background }]}>
      <Text style={[styles.badgeText, large ? styles.badgeTextLarge : null, { color: tone.color }]}>{TOPIC_LABELS[topic]}</Text>
    </View>
  );
}

export function Avatar({ author, epoch, size = 28 }: { author: Pick<CommunityAuthor, 'avatar'>; epoch: number; size?: number }) {
  const avatar = useNativeMyHomeRankingAvatar(author.avatar, epoch, true);
  return (
    <View style={[styles.avatar, { width: size, height: size, borderRadius: size / 2 }]} accessible={false}>
      <Image source={avatar?.source ?? DEFAULT_AVATAR} style={{ width: size * 0.86, height: size * 0.86 }} contentFit="contain" />
    </View>
  );
}

export function AuthorRow({ author, at, serverTime, epoch, size = 28, right }: {
  author: CommunityAuthor; at: string; serverTime: string; epoch: number; size?: number; right?: ReactNode;
}) {
  const when = relativeTime(at, serverTime);
  return (
    <View style={styles.between}>
      <View style={styles.author} accessible accessibilityLabel={`${author.displayName}${author.isMe ? ', ' + translateText('내 글') : ''}, ${translateText(when)}`}>
        <Avatar author={author} epoch={epoch} size={size} />
        <View style={styles.authorText}>
          <Text style={[styles.authorName, size > 28 ? styles.authorNameLarge : null]} numberOfLines={1} translate={false}>{author.displayName}</Text>
          <Text style={styles.time}>{when}</Text>
        </View>
      </View>
      {right}
    </View>
  );
}

/** A post place photo from the place image route; loads lazily into the session's bounded cache. */
export function PlaceThumb({ session, snapshot, postId, place, style }: {
  session: CommunitySession; snapshot: CommunitySnapshot; postId: string; place: CommunityPlace; style: StyleProp<ViewStyle>;
}) {
  const key = `${postId}/${place.position}`;
  const uri = snapshot.images[key];
  const wanted = place.available && place.thumbnailAvailable;
  useEffect(() => { if (wanted && uri === undefined) void session.loadImage(postId, place.position); }, [wanted, uri, session, postId, place.position]);
  return (
    <View style={[styles.thumb, style]} accessible={false}>
      {wanted && uri && uri !== 'missing' ? <Image source={{ uri }} style={StyleSheet.absoluteFill} contentFit="cover" /> : null}
    </View>
  );
}

/**
 * 카테고리 원문이 없을 때 넣는 다섯 가지 표시 값과 광역 지역 이름 17개만 종류가 정해진 값이다.
 * provider가 준 그 밖의 카테고리 원문과 구·동 이름은 콘텐츠라 그대로 둔다.
 */
const FIXED_CATEGORIES: ReadonlySet<string> = new Set(['카페', '맛집', '전시', '팝업', '기타']);
const METRO_REGIONS: ReadonlySet<string> = new Set([
  ...['서울', '부산', '대구', '인천', '광주', '대전', '울산', '세종', '경기'],
  ...['강원', '충북', '충남', '전북', '전남', '경북', '경남', '제주'],
]);
/** `카테고리 · 지역` 한 줄. 결과를 공통 `Text`에 넣을 때는 `translate={false}`를 준다. */
export const placeLabel = (place: Pick<CommunityPlace, 'categoryLabel' | 'regionLabel'>) => [
  place.categoryLabel && FIXED_CATEGORIES.has(place.categoryLabel) ? translateText(place.categoryLabel) : place.categoryLabel,
  place.regionLabel && METRO_REGIONS.has(place.regionLabel) ? translateText(place.regionLabel) : place.regionLabel,
].filter(Boolean).join(' · ');

/** ♡ count (coral) and comment count (muted), 14 pt apart. */
export function Stats({ likes, comments, liked }: { likes: number; comments: number; liked?: boolean }) {
  return (
    <View style={styles.stats} accessible accessibilityLabel={translateText(`공감 ${likes}개, 댓글 ${comments}개`)}>
      <Icon name="heart" size={15} color={B.coral} fill={liked ? B.coral : 'none'} />
      <Text style={styles.likeCount}>{formatCount(likes)}</Text>
      <Icon name="message" size={15} color={B.sub} />
      <Text style={styles.commentCount}>{formatCount(comments)}</Text>
    </View>
  );
}

/** "+ 보관" pill on a place row; "보관됨" once saved. */
export function KeepPill({ saved, busy, name, onPress }: { saved: boolean; busy: boolean; name: string; onPress: () => void }) {
  return (
    <Pressable onPress={onPress} disabled={busy || saved} style={styles.keep} hitSlop={8} accessibilityRole="button"
      accessibilityLabel={`${name} ${translateText(saved ? '보관됨' : '내 보관함에 담기')}`} accessibilityState={{ disabled: busy || saved, selected: saved }}>
      <Icon name={saved ? 'check' : 'plus'} size={15} color={B.brown} />
      <Text style={styles.keepText}>{saved ? '보관됨' : '보관'}</Text>
    </Pressable>
  );
}

export function BrownButton({ label, onPress, disabled, busy, icon, variant = 'fill', style, testID }: {
  label: string; onPress: () => void; disabled?: boolean; busy?: boolean; icon?: IconName; variant?: 'fill' | 'outline' | 'soft';
  style?: StyleProp<ViewStyle>; testID?: string;
}) {
  const color = variant === 'fill' ? '#FFFFFF' : B.brown;
  return (
    <Pressable onPress={onPress} disabled={disabled || busy} accessibilityRole="button"
      accessibilityState={{ disabled: !!(disabled || busy), busy: !!busy }} testID={testID}
      style={[styles.button, variant === 'outline' ? styles.buttonOutline : variant === 'soft' ? styles.buttonSoft : null, disabled ? styles.disabled : null, style]}>
      {busy ? <ActivityIndicator color={color} /> : (
        <>
          {icon ? <Icon name={icon} size={18} color={color} /> : null}
          <Text style={[styles.buttonText, { color }]}>{label}</Text>
        </>
      )}
    </Pressable>
  );
}

/** Figma A5–A7: a white card with an icon, a title, a line and one action. */
export function StateCard({ icon, title, body, action, onAction, testID }: {
  icon?: IconName; title: string; body: string; action?: string; onAction?: () => void; testID?: string;
}) {
  return (
    <View style={styles.stateCard} testID={testID} accessible={!action} accessibilityLiveRegion="polite">
      {icon ? <Icon name={icon} size={22} color={B.sub} /> : null}
      <Text style={styles.stateTitle}>{title}</Text>
      <Text style={styles.stateBody}>{body}</Text>
      {action && onAction ? (
        <Pressable onPress={onAction} style={styles.statePill} accessibilityRole="button"><Text style={styles.statePillText}>{action}</Text></Pressable>
      ) : null}
    </View>
  );
}

/** Figma A4: three placeholder cards while the feed loads. */
export function FeedSkeleton() {
  return (
    <View testID="community-loading" accessibilityLabel={translateText('불러오는 중')} accessible>
      {[0, 1, 2].map(index => (
        <View key={index} style={styles.skeletonCard}>
          <View style={[styles.bar, { width: '45%' }]} />
          <View style={[styles.bar, { width: '85%' }]} />
          <View style={[styles.bar, { width: '70%' }]} />
          <View style={styles.block} />
        </View>
      ))}
    </View>
  );
}

/** Bottom action sheet (Figma B3/B4): grabber, rows with an icon, Android Back and outside tap close it. */
export function ActionSheet({ visible, onClose, items }: {
  visible: boolean; onClose: () => void; items: readonly Readonly<{ icon: IconName; label: string; danger?: boolean; onPress: () => void }>[];
}) {
  const insets = useSafeAreaInsets();
  return (
    <Modal visible={visible} transparent animationType="slide" onRequestClose={onClose}>
      <Pressable style={styles.dim} onPress={onClose} accessible={false} />
      <View style={[styles.sheet, { paddingBottom: insets.bottom + 16 }]} accessibilityViewIsModal>
        <View style={styles.grabber} />
        {items.map(item => (
          <Pressable key={item.label} onPress={() => { onClose(); item.onPress(); }} style={styles.sheetRow} accessibilityRole="button">
            <Icon name={item.icon} size={20} color={item.danger ? B.coral : B.ink} />
            <Text style={[styles.sheetText, item.danger ? { color: B.coral } : null]}>{item.label}</Text>
          </Pressable>
        ))}
      </View>
    </Modal>
  );
}

/** Centered confirm dialog (Figma B5). */
export function ConfirmDialog({ visible, title, body, confirm, onConfirm, onCancel }: {
  visible: boolean; title: string; body: string; confirm: string; onConfirm: () => void; onCancel: () => void;
}) {
  return (
    <Modal visible={visible} transparent animationType="fade" onRequestClose={onCancel}>
      <View style={styles.dialogDim}>
        <View style={styles.dialog} accessibilityViewIsModal>
          <TitleText style={styles.dialogTitle} accessibilityRole="header">{title}</TitleText>
          <Text style={styles.dialogBody}>{body}</Text>
          <View style={styles.dialogActions}>
            <Pressable onPress={onCancel} style={[styles.dialogButton, styles.dialogCancel]} accessibilityRole="button">
              <Text style={styles.dialogCancelText}>취소</Text>
            </Pressable>
            <Pressable onPress={onConfirm} style={[styles.dialogButton, styles.dialogDanger]} accessibilityRole="button">
              <Text style={styles.dialogDangerText}>{confirm}</Text>
            </Pressable>
          </View>
        </View>
      </View>
    </Modal>
  );
}

export const Spinner = () => <View style={styles.spinner}><ActivityIndicator color={B.brown} /></View>;

const styles = StyleSheet.create({
  appBar: { backgroundColor: B.card, flexDirection: 'row', alignItems: 'center', paddingLeft: 12, paddingRight: 16 },
  appBarLead: { width: 44, height: 52, justifyContent: 'center' },
  appBarTitle: { flex: 1, textAlign: 'center', fontSize: 18, color: B.ink },
  appBarRight: { minWidth: 44, height: 52, flexDirection: 'row', alignItems: 'center', justifyContent: 'flex-end' },
  round: { width: 36, height: 36, borderRadius: 18, backgroundColor: B.card, alignItems: 'center', justifyContent: 'center' },
  filter: { borderRadius: 999, borderWidth: 1, borderColor: B.line, backgroundColor: B.card, paddingHorizontal: 12, paddingVertical: 8 },
  filterOn: { backgroundColor: B.brown, borderColor: B.brown, paddingHorizontal: 14 },
  filterText: { fontSize: 13, color: B.ink, fontWeight: '400' },
  filterTextOn: { color: '#FFFFFF', fontWeight: '700' },
  pick: { borderRadius: 999, borderWidth: 1, borderColor: B.line, backgroundColor: B.card, paddingHorizontal: 12, paddingVertical: 8 },
  pickOn: { backgroundColor: B.orangeSoft, borderColor: B.orange, borderWidth: 1.5 },
  pickText: { fontSize: 13, color: B.ink, fontWeight: '400' },
  pickTextOn: { color: B.orange, fontWeight: '700' },
  badge: { borderRadius: 999, paddingHorizontal: 9, paddingVertical: 4, alignSelf: 'flex-start' },
  badgeLarge: { paddingHorizontal: 10 },
  badgeText: { fontSize: 11, fontWeight: '700' },
  badgeTextLarge: { fontSize: 12 },
  avatar: { backgroundColor: B.orangeSoft, alignItems: 'center', justifyContent: 'center', overflow: 'hidden' },
  between: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between' },
  author: { flexDirection: 'row', alignItems: 'center', gap: 8, flexShrink: 1 },
  authorText: { gap: 1, flexShrink: 1 },
  authorName: { fontSize: 12, fontWeight: '700', color: B.ink },
  authorNameLarge: { fontSize: 13 },
  time: { fontSize: 11, color: B.sub },
  thumb: { backgroundColor: B.empty, overflow: 'hidden' },
  stats: { flexDirection: 'row', alignItems: 'center', gap: 14 },
  likeCount: { fontSize: 13, fontWeight: '700', color: B.coral },
  commentCount: { fontSize: 13, color: B.sub },
  keep: { flexDirection: 'row', alignItems: 'center', gap: 5, backgroundColor: B.card, borderWidth: 1, borderColor: B.line, borderRadius: 999,
    paddingHorizontal: 10, paddingVertical: 6 },
  keepText: { fontSize: 12, fontWeight: '700', color: B.brown },
  button: { flexDirection: 'row', gap: 6, alignItems: 'center', justifyContent: 'center', borderRadius: 14, backgroundColor: B.brown,
    paddingHorizontal: 16, minHeight: 48 },
  buttonOutline: { backgroundColor: B.card, borderWidth: 1.5, borderColor: B.brown },
  buttonSoft: { backgroundColor: B.guide },
  buttonText: { fontSize: 15, fontWeight: '700' },
  disabled: { opacity: 0.45 },
  stateCard: { marginHorizontal: 12, backgroundColor: B.card, borderRadius: 22, paddingVertical: 28, paddingHorizontal: 24, alignItems: 'center', gap: 8 },
  stateTitle: { fontSize: 16, fontWeight: '700', color: B.ink, textAlign: 'center', marginTop: 4 },
  stateBody: { fontSize: 13, color: B.sub, textAlign: 'center', lineHeight: 19 },
  statePill: { marginTop: 8, backgroundColor: B.brown, borderRadius: 999, paddingHorizontal: 18, minHeight: 44, justifyContent: 'center' },
  statePillText: { fontSize: 13, fontWeight: '700', color: '#FFFFFF' },
  skeletonCard: { marginHorizontal: 12, marginBottom: 12, backgroundColor: B.card, borderRadius: 22, padding: 16, gap: 10 },
  bar: { height: 12, borderRadius: 6, backgroundColor: B.empty },
  block: { height: 52, borderRadius: 16, backgroundColor: B.empty, marginTop: 4 },
  dim: { flex: 1, backgroundColor: B.dim },
  sheet: { backgroundColor: B.card, borderTopLeftRadius: 28, borderTopRightRadius: 28, paddingTop: 10, paddingHorizontal: 20 },
  grabber: { alignSelf: 'center', width: 40, height: 5, borderRadius: 3, backgroundColor: B.line, marginBottom: 12 },
  sheetRow: { flexDirection: 'row', alignItems: 'center', gap: 12, minHeight: 52 },
  sheetText: { fontSize: 15, fontWeight: '700', color: B.ink },
  dialogDim: { flex: 1, backgroundColor: B.dim, alignItems: 'center', justifyContent: 'center', padding: 24 },
  dialog: { width: '100%', maxWidth: 342, backgroundColor: B.card, borderRadius: 24, padding: 20, gap: 10 },
  dialogTitle: { fontSize: 20, color: B.ink, textAlign: 'center' },
  dialogBody: { fontSize: 13, color: B.sub, textAlign: 'center', lineHeight: 19 },
  dialogActions: { flexDirection: 'row', gap: 10, marginTop: 8 },
  dialogButton: { flex: 1, minHeight: 48, borderRadius: 14, alignItems: 'center', justifyContent: 'center' },
  dialogCancel: { backgroundColor: B.guide },
  dialogCancelText: { fontSize: 15, fontWeight: '700', color: B.ink },
  dialogDanger: { backgroundColor: B.coral },
  dialogDangerText: { fontSize: 15, fontWeight: '700', color: '#FFFFFF' },
  spinner: { paddingVertical: 32, alignItems: 'center' },
});
