import { useState, type ReactNode } from 'react';
import { Image, Pressable, StyleSheet, View, type StyleProp, type ViewStyle } from 'react-native';
import type { ClientCourseStop } from '@pinpop/shared';
import { nativeLightTokens, nativePlaceCandidateTokens as c } from '@pinpop/design-system/native';
import acorn from '../../../assets/map-theme/pinpop-saved-place-acorn-round-badge.png';
import { Text } from '../../components/ui';
import { ImageScrim } from '../../components/ui/image-scrim';
import { CourseIcon, type CourseIconName } from './course-icon';
import { CourseStopThumbnail, useCoursePhotoUrl, useCoursePhotosPending } from './course-place-images';
import { SkeletonBlock, useSkeletonMotion } from '../../components/ui/loading-skeleton';
import { translateText } from '../../components/ui/localization';

/** Schedule v2 palette — every value is an existing design-system token. */
export const tone = {
  page: c.page, surface: c.surface, ink: c.textPrimary, muted: c.textSecondary, faint: c.textTertiary,
  brand: c.cta, onBrand: c.onCta, soft: nativeLightTokens.color.secondaryPressedSurface,
  line: c.borderSubtle, border: c.border, warnSoft: c.warningSoft, warnInk: c.warningInk,
  errorSoft: c.errorSoft, errorInk: c.errorInk,
} as const;

const shadowColor = nativeLightTokens.color.navigationShadow;
export const elevation = StyleSheet.create({
  raised: { shadowColor, shadowOffset: { width: 0, height: 6 }, shadowOpacity: 0.1, shadowRadius: 9, elevation: 3 },
  soft: { shadowColor, shadowOffset: { width: 0, height: 2 }, shadowOpacity: 0.08, shadowRadius: 3, elevation: 1 },
});

type ActivePlace = Extract<ClientCourseStop, { availability: 'ACTIVE' }>['place'];
const placeName = (place: ActivePlace) => 'name' in place ? place.name : place.displayName;
const placeAddress = (place: ActivePlace) =>
  ('roadAddress' in place ? place.roadAddress ?? place.lotAddress : place.address.displayLabel) ?? translateText('주소 정보 없음');
const placeCategory = (place: ActivePlace): string | null => {
  if ('origin' in place && place.origin === 'NAVER') return place.displayCategoryLabel;
  return 'category' in place && !('origin' in place) ? place.category.displayLabel : null;
};
const isTikTok = (place: ActivePlace) => 'primarySource' in place && typeof place.primarySource === 'object' &&
  place.primarySource !== null && 'platform' in place.primarySource && place.primarySource.platform === 'TIKTOK';

/**
 * 카테고리 원문이 없을 때 Shared가 넣는 다섯 가지 표시 값. provider가 준 그 밖의 카테고리 원문
 * (`호텔`, `한식` 등)은 콘텐츠라 그대로 둔다.
 */
const FIXED_CATEGORY_LABELS: ReadonlySet<string> = new Set(['카페', '맛집', '전시', '팝업', '기타']);
export const displayCategory = (label: string | null | undefined): string | null =>
  label == null ? null : FIXED_CATEGORY_LABELS.has(label) ? translateText(label) : label;

/**
 * 장소 이름과 그 아래 한 줄. 장소 이름·주소·provider 카테고리는 콘텐츠라 그대로 두고, 삭제된 장소 안내와
 * 주소 없음 안내만 표시 언어로 바꾼다. 결과를 공통 `Text`에 넣을 때는 `translate={false}`를 준다.
 */
export const stopName = (stop: ClientCourseStop) => stop.availability === 'REMOVED' ? translateText('삭제된 장소') : placeName(stop.place);
export function stopMeta(stop: ClientCourseStop): string {
  if (stop.availability === 'REMOVED') return translateText('코스 편집에서 교체하거나 제거할 수 있어요.');
  return [displayCategory(placeCategory(stop.place)), placeAddress(stop.place), isTikTok(stop.place) ? 'TikTok' : null]
    .filter(Boolean).join(' · ');
}
/** Same rule as the server's representativeThumbnail: the first ACTIVE stop that has a thumbnail. */
export const courseCoverUrl = (stops: readonly ClientCourseStop[]): string | null =>
  stops.find(stop => stop.availability === 'ACTIVE' && stop.place.thumbnail !== null)?.place?.thumbnail?.url ?? null;

/** Cover photo: the first ACTIVE stop that has a saved-place photo or a source preview (courseCoverUrl plus loaded photos). */
export function useCourseCoverUrl(stops: readonly ClientCourseStop[]): string | null {
  return useCoursePhotoUrl(stops.flatMap(stop => stop.availability === 'ACTIVE' ? [[stop.cardId, stop.place.thumbnail?.url ?? null] as const] : []));
}

/** CourseCover whose photo follows useCourseCoverUrl. */
export function StopsCover({ stops, ...props }: Readonly<{ stops: readonly ClientCourseStop[] } & Omit<Parameters<typeof CourseCover>[0], 'url' | 'pending'>>) {
  const url = useCourseCoverUrl(stops);
  const pending = useCoursePhotosPending(url === null ? stops.filter(stop => stop.availability === 'ACTIVE').map(stop => stop.cardId) : []);
  return <CourseCover url={url} pending={pending} {...props} />;
}

export function Pill({ label, icon, variant = 'soft' }: Readonly<{
  label: string; icon?: CourseIconName; variant?: 'soft' | 'glass' | 'error' | 'warning';
}>) {
  const ink = variant === 'glass' ? tone.onBrand : variant === 'error' ? tone.errorInk : variant === 'warning' ? tone.warnInk : tone.brand;
  return <View style={[styles.pill, styles[variant]]}>
    {icon && <CourseIcon name={icon} size={13} color={ink} />}
    <Text style={[styles.pillLabel, { color: ink }]}>{label}</Text>
  </View>;
}

/**
 * Photo cover with a bottom scrim; without a usable photo it falls back to the cream band + acorn mark at the same height,
 * so a card never changes size when its photo turns out to be missing.
 * While the photo is still being looked up (`pending`) or downloading, the cover keeps its photo height and shows the archive skeleton.
 */
/** `title`은 코스 이름이라 번역하지 않는다. `eyebrow`, `meta`, `chips`는 UI 문구로 보고 번역한다. */
export function CourseCover({ url, title, meta, eyebrow, height = 136, chips, pending = false }: Readonly<{
  url: string | null; title: string; meta?: string; eyebrow?: string; height?: number; chips?: readonly string[]; pending?: boolean;
}>) {
  const [failed, setFailed] = useState<string | null>(null), [loaded, setLoaded] = useState<string | null>(null);
  const photo = url !== null && url !== failed, shown = photo && loaded === url, loading = pending || photo && !shown;
  const motion = useSkeletonMotion(undefined, loading);
  const ink = shown ? tone.onBrand : tone.ink;
  const copy = <View style={[styles.coverCopy, !photo && !pending && styles.blankCopy]}>
    {eyebrow && <Text style={[styles.eyebrow, { color: shown ? ink : tone.brand }]}>{eyebrow}</Text>}
    <Text numberOfLines={2} style={[styles.coverTitle, { color: ink }]} translate={false}>{title}</Text>
    {meta && <Text style={[styles.coverMeta, { color: shown ? tone.onBrand : tone.muted }]}>{meta}</Text>}
    {chips && chips.length > 0 && <View style={styles.chipRow}>{chips.map(chip => <Pill key={chip} label={chip} variant={shown ? 'glass' : 'soft'} />)}</View>}
  </View>;
  if (!photo && !pending) return <View style={[styles.cover, styles.coverBlank, { height }]}>
    <View style={styles.blankRow}>
      <Image accessible={false} source={acorn} resizeMode="contain" style={styles.coverMark} />
      {copy}
    </View>
  </View>;
  return <View style={[styles.cover, { height }]}>
    {loading && <View testID="course-cover-loading" style={StyleSheet.absoluteFill} pointerEvents="none">
      <SkeletonBlock width="100%" height={height} radius={0} progress={motion} sweepWidth={360} />
    </View>}
    {photo && <Image accessible={false} source={{ uri: url }} resizeMode="cover" onLoad={() => setLoaded(url)} onError={() => setFailed(url)}
      style={[StyleSheet.absoluteFill, !shown && styles.hiddenPhoto]} />}
    {shown && <ImageScrim />}
    {copy}
  </View>;
}

/** One course stop as the schedules list can show it: order, photo, name, category · address. */
/** A saved day timetable adds each stop's arrival time; reusable courses keep only the visit order. */
export function StopRow({ index, stop, arrivalTime = null }: Readonly<{ index: number; stop: ClientCourseStop; arrivalTime?: string | null }>) {
  const removed = stop.availability === 'REMOVED';
  return <View style={styles.stopRow}>
    <Text style={styles.ordinal}>{String(index + 1).padStart(2, '0')}</Text>
    <CourseStopThumbnail cardId={stop.cardId} fallbackUri={removed ? null : stop.place.thumbnail?.url ?? null} size={46} removed={removed} />
    <View style={styles.grow}>
      <View style={styles.stopTitleRow}>
        <Text numberOfLines={1} style={[styles.stopName, styles.grow, removed && styles.removedName]} translate={false}>{stopName(stop)}</Text>
        {arrivalTime !== null && <Text testID={'stop-time-' + stop.cardId} style={styles.stopTime}>{arrivalTime}</Text>}
      </View>
      <Text numberOfLines={2} style={[styles.stopMeta, removed && styles.removedMeta]} translate={false}>{stopMeta(stop)}</Text>
    </View>
  </View>;
}

export function ActionList({ children }: Readonly<{ children: ReactNode }>) {
  return <View style={[styles.actionList, elevation.soft]}>{children}</View>;
}
export function ActionRow({ icon, label, onPress, disabled = false, danger = false, last = false, accessibilityLabel }: Readonly<{
  icon: CourseIconName; label: string; onPress: () => void; disabled?: boolean; danger?: boolean; last?: boolean; accessibilityLabel?: string;
}>) {
  const ink = danger ? tone.errorInk : tone.ink;
  return <Pressable accessibilityRole="button" accessibilityLabel={accessibilityLabel ?? translateText(label)} accessibilityState={{ disabled }}
    disabled={disabled} onPress={onPress}
    cssInterop={false} style={({ pressed }) => [styles.actionRow, !last && styles.actionDivider, disabled && styles.disabled, pressed && styles.pressed]}>
    <CourseIcon name={icon} size={18} color={ink} />
    <Text style={[styles.actionLabel, { color: ink }]}>{label}</Text>
    <CourseIcon name="chevron" size={16} color={tone.muted} />
  </Pressable>;
}

export function Notice({ text, icon = 'info', variant = 'info', children, style }: Readonly<{
  text: string; icon?: CourseIconName; variant?: 'info' | 'warning'; children?: ReactNode; style?: StyleProp<ViewStyle>;
}>) {
  const ink = variant === 'warning' ? tone.warnInk : tone.brand;
  return <View style={[styles.notice, variant === 'warning' && styles.noticeWarning, style]}>
    <CourseIcon name={icon} size={variant === 'warning' ? 18 : 14} color={ink} />
    <Text style={[styles.noticeText, { color: ink }]}>{text}</Text>
    {children}
  </View>;
}

/** Pill segmented control; keeps whatever accessibility role the caller's semantics need. */
export function Segmented<T extends string>({ options, selected, onSelect, disabled = false, role = 'tab', testIDPrefix, height = 34 }: Readonly<{
  options: readonly (readonly [T, string])[]; selected: T; onSelect: (value: T) => void; disabled?: boolean;
  role?: 'tab' | 'radio'; testIDPrefix?: string; height?: number;
}>) {
  return <View style={styles.segment}>{options.map(([value, label]) => {
    const on = value === selected;
    return <Pressable key={value} testID={testIDPrefix ? testIDPrefix + value : undefined} accessibilityRole={role} accessibilityLabel={translateText(label)}
      accessibilityState={role === 'tab' ? { selected: on, disabled } : { checked: on, disabled }} disabled={disabled}
      onPress={() => { if (!on) onSelect(value); }} style={[styles.segmentItem, { minHeight: height }, on && [styles.segmentOn, elevation.soft]]}>
      <Text style={[styles.segmentLabel, on && styles.segmentLabelOn]}>{label}</Text>
    </Pressable>;
  })}</View>;
}

export function RoundIcon({ name, size = 36, iconSize = 18, background = tone.soft, color = tone.brand }: Readonly<{
  name: CourseIconName; size?: number; iconSize?: number; background?: string; color?: string;
}>) {
  return <View style={[styles.round, { width: size, height: size, borderRadius: size / 2, backgroundColor: background }]}>
    <CourseIcon name={name} size={iconSize} color={color} />
  </View>;
}

const styles = StyleSheet.create({
  hiddenPhoto: { opacity: 0 },
  grow: { flex: 1, minWidth: 0 },
  pill: { flexDirection: 'row', alignItems: 'center', gap: 5, alignSelf: 'flex-start', borderRadius: 999, paddingHorizontal: 9, paddingVertical: 4 },
  soft: { backgroundColor: tone.soft }, glass: { backgroundColor: 'rgba(255,255,255,0.22)' },
  error: { backgroundColor: tone.errorSoft }, warning: { backgroundColor: tone.warnSoft },
  pillLabel: { fontSize: 11, lineHeight: 16, fontWeight: '700' },
  cover: { width: '100%', overflow: 'hidden', justifyContent: 'flex-end' },
  coverBlank: { backgroundColor: tone.soft },
  coverMark: { width: 44, height: 44 },
  blankRow: { flexDirection: 'row', alignItems: 'center', gap: 12, paddingLeft: 16, paddingRight: 52, paddingVertical: 14 },
  blankCopy: { flex: 1, minWidth: 0, padding: 0 },
  coverCopy: { paddingHorizontal: 16, paddingBottom: 14, paddingTop: 14, gap: 4 },
  eyebrow: { fontSize: 11, lineHeight: 16, fontWeight: '700', opacity: 0.88 },
  coverTitle: { fontSize: 19, lineHeight: 27, fontWeight: '700' },
  coverMeta: { fontSize: 12, lineHeight: 18, opacity: 0.9 },
  chipRow: { flexDirection: 'row', flexWrap: 'wrap', gap: 6, marginTop: 4 },
  stopRow: { flexDirection: 'row', alignItems: 'center', gap: 10, minHeight: 46 },
  ordinal: { width: 20, fontSize: 11, lineHeight: 16, fontWeight: '700', color: tone.brand },
  stopName: { fontSize: 15, lineHeight: 22, fontWeight: '700', color: tone.ink },
  stopTitleRow: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  stopTime: { fontSize: 12, lineHeight: 18, fontWeight: '700', color: tone.brand },
  stopMeta: { fontSize: 11, lineHeight: 16, color: tone.muted },
  removedName: { color: tone.muted }, removedMeta: { color: tone.errorInk },
  actionList: { backgroundColor: tone.surface, borderRadius: 20, overflow: 'hidden' },
  actionRow: { flexDirection: 'row', alignItems: 'center', gap: 12, paddingHorizontal: 14, minHeight: 48 },
  actionDivider: { borderBottomWidth: StyleSheet.hairlineWidth, borderBottomColor: tone.line },
  actionLabel: { flex: 1, fontSize: 14, lineHeight: 21, fontWeight: '700' },
  notice: { flexDirection: 'row', alignItems: 'center', gap: 8, padding: 12, borderRadius: 16, backgroundColor: tone.soft },
  noticeWarning: { backgroundColor: tone.warnSoft, padding: 14, borderRadius: 20, gap: 12 },
  noticeText: { flex: 1, fontSize: 11, lineHeight: 17, fontWeight: '700' },
  segment: { flexDirection: 'row', padding: 4, borderRadius: 999, backgroundColor: tone.soft },
  segmentItem: { flex: 1, alignItems: 'center', justifyContent: 'center', borderRadius: 999, paddingHorizontal: 8 },
  segmentOn: { backgroundColor: tone.surface },
  segmentLabel: { fontSize: 15, lineHeight: 22, color: tone.muted },
  segmentLabelOn: { fontWeight: '700', color: tone.ink },
  round: { alignItems: 'center', justifyContent: 'center' },
  disabled: { opacity: 0.5 }, pressed: { opacity: 0.85 },
});
