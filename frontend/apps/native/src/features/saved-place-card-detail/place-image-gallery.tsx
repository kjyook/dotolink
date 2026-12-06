import { useEffect, useRef, useState, type ReactNode } from 'react';
import { AccessibilityInfo, ScrollView, StyleSheet, View } from 'react-native';
import { nativeLightTokens } from '@pinpop/design-system/native';
import type { PlaceImage } from '@pinpop/shared/place-images';
import { ContentImage } from '../../components/ui/content-image';
import { translateText } from '../../components/ui/localization';

/** The selected asset survives a publication that changes order or removes another asset. */
export function PlaceImageGallery({
  images,
  fallbackUri = null,
  revision,
  onDecodeFailure,
  onSelectionChange,
  active = true,
  aspectRatio = 4 / 3,
  ScrollComponent = ScrollView,
  overlay,
}: {
  readonly images: readonly PlaceImage[];
  readonly fallbackUri?: string | null;
  readonly revision?: string;
  readonly active?: boolean;
  readonly aspectRatio?: number;
  readonly ScrollComponent?: typeof ScrollView;
  readonly overlay?: ReactNode;
  readonly onDecodeFailure?: (imageId: string) => void;
  readonly onSelectionChange?: (imageId: string) => void;
}) {
  const candidates = images.slice(0, 3);
  const [selected, select] = useState<string | null>(null);
  const [width, setWidth] = useState(0);
  const [lastFailure, setLastFailure] = useState<ReadonlyMap<string, string>>(() => new Map());
  const [decoded, setDecoded] = useState<ReadonlySet<string>>(() => new Set());
  const publication = revision ?? 'legacy';
  const shown = candidates.filter((image) => lastFailure.get(image.id) !== publication);
  const [reducedMotion, setReducedMotion] = useState(true);
  const scroll = useRef<ScrollView | null>(null);
  const slideWidth = {width: width || undefined, minWidth: width || ('100%' as const)};
  const found = shown.findIndex((image) => image.id === selected);
  const index = found < 0 ? 0 : found;
  const key = candidates.map((image) => image.id).join(':');
  const live = useRef({ active, revision, key, token: {}, mounted: true });
  if (
    live.current.active !== active ||
    live.current.revision !== revision ||
    live.current.key !== key
  )
    live.current = { active, revision, key, token: {}, mounted: live.current.mounted };
  const token = live.current.token;
  const current = () => live.current.active && live.current.mounted && live.current.token === token;
  useEffect(() => {
    live.current.mounted = true;
    return () => {
      live.current.mounted = false;
    };
  }, []);

  useEffect(() => {
    const memberIds = new Set(candidates.map((image) => image.id));
    setDecoded((current) => {
      const remaining = new Set(active ? [...current].filter((id) => memberIds.has(id)) : []);
      return remaining.size === current.size ? current : remaining;
    });
    setLastFailure((current) => {
      const remaining = new Map([...current].filter(([id]) => memberIds.has(id)));
      return remaining.size === current.size ? current : remaining;
    });
  }, [key, active]); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    let live = true;
    void AccessibilityInfo.isReduceMotionEnabled().then((value) => {
      if (live) setReducedMotion(value);
    });
    const listener = AccessibilityInfo.addEventListener('reduceMotionChanged', setReducedMotion);
    return () => {
      live = false;
      listener.remove();
    };
  }, []);
  useEffect(() => {
    if (!active) return;
    select(shown[index]?.id ?? null);
    if (shown[index]) onSelectionChange?.(shown[index]!.id);
    scroll.current?.scrollTo({ x: width * index, animated: false });
    // Asset identity and layout, rather than array reference, control repositioning.
  }, [key, revision, width, index, shown.length, active]); // eslint-disable-line react-hooks/exhaustive-deps
  const change = (next: number, move = true) => {
    if (!current()) return;
    const target = Math.max(0, Math.min(shown.length - 1, next));
    select(shown[target]?.id ?? null);
    if (shown[target]) onSelectionChange?.(shown[target]!.id);
    if (move) scroll.current?.scrollTo({ x: width * target, animated: !reducedMotion });
    if (target !== index)
      AccessibilityInfo.announceForAccessibility(translateText(`장소 사진 ${target + 1}, 총 ${shown.length}장`));
  };
  return (
    <View style={styles.root}>
      <View
        style={[styles.frame, { aspectRatio }]}
        onLayout={(event) => setWidth(event.nativeEvent.layout.width)}
      >
          {active ? <ScrollComponent
            ref={scroll}
            horizontal
            pagingEnabled
            directionalLockEnabled
            nestedScrollEnabled
            bounces={false}
            showsHorizontalScrollIndicator={false}
            scrollEnabled={active && shown.length > 1 && width > 0}
            accessibilityLabel={shown.length > 1 ? translateText('사진 갤러리') : undefined}
            accessibilityRole={shown.length > 1 ? 'adjustable' : undefined}
            accessibilityValue={shown.length ? { min: 1, max: shown.length, now: index + 1 } : undefined}
            accessibilityActions={shown.length > 1 ? [
              { name: 'increment', label: translateText('다음 장소 사진') },
              { name: 'decrement', label: translateText('이전 장소 사진') },
            ] : undefined}
            onAccessibilityAction={(event) =>
              change(index + (event.nativeEvent.actionName === 'increment' ? 1 : -1))
            }
            onMomentumScrollEnd={(event) => {
              if (width > 0) change(Math.round(event.nativeEvent.contentOffset.x / width), false);
            }}
            style={styles.scroller}
          >
            {shown.map((photo, position) => {
              // Start decoding only the current asset and one neighbor; retain decoded
              // slides so a reverse swipe never replaces a place photo with the post.
              const decodePhoto =
                (decoded.has(photo.id) || position === index ||
                  position === (index + 1 < shown.length ? index + 1 : index - 1)) &&
                photo.url;
              return (
                <View
                  key={photo.id}
                  style={[styles.slide, slideWidth]}
                  accessibilityElementsHidden={position !== index}
                  importantForAccessibility={position === index ? 'auto' : 'no-hide-descendants'}
                >
                  <ContentImage
                    uri={decodePhoto ? photo.url : null}
                    pending={!decodePhoto}
                    fallbackMode="on-error"
                    active={active}
                    accessible={position === index}
                    label={`${photo.label}, 총 ${shown.length}장 중 ${index + 1}번째`}
                    // Only a failed decode needs a new load key for an unchanged URI.
                    revision={lastFailure.get(photo.id)}
                    style={StyleSheet.absoluteFill}
                    onLoad={() => {
                      if (!current()) return;
                      setDecoded((current) => new Set([...current, photo.id]));
                    }}
                    onError={() => {
                      if (!current()) return;
                      setLastFailure((current) => new Map(current).set(photo.id, publication));
                      setDecoded((current) => {
                        if (!current.has(photo.id)) return current;
                        const remaining = new Set(current);
                        remaining.delete(photo.id);
                        return remaining;
                      });
                      onDecodeFailure?.(photo.id);
                    }}
                  />
                </View>
              );
            })}
            {/* Keep the previously loaded post thumbnail available if all photos fail. */}
            <View style={[styles.slide, slideWidth, shown.length > 0 && styles.hidden]}>
              <ContentImage uri={null} fallbackUri={fallbackUri} fallbackMode="on-error"
                active={shown.length === 0} accessible={shown.length === 0} style={StyleSheet.absoluteFill} />
            </View>
          </ScrollComponent> : <ContentImage uri={null} active={false} style={StyleSheet.absoluteFill} />}
          {overlay}
      </View>
      {shown.length > 1 ? (
        <View
          testID="place-image-indicators"
          accessible={false}
          accessibilityElementsHidden
          importantForAccessibility="no-hide-descendants"
          pointerEvents="none"
          style={styles.indicators}
        >
          {shown.map((photo, position) => (
            <View
              key={photo.id}
              testID={`place-image-indicator-${position}`}
              style={[styles.indicator, position === index && styles.selectedIndicator]}
            />
          ))}
        </View>
      ) : null}
    </View>
  );
}
const styles = StyleSheet.create({
  root: { width: '100%', backgroundColor: '#F1EEE7' },
  frame: {
    width: '100%',
    aspectRatio: 4 / 3,
    alignItems: 'center',
    justifyContent: 'center',
    overflow: 'hidden',
  },
  scroller: { width: '100%', height: '100%' },
  slide: { height: '100%', alignItems: 'center', justifyContent: 'center', overflow: 'hidden' },
  hidden: { display: 'none' },
  placeholder: { flex: 1, alignItems: 'center', justifyContent: 'center' },
  fallback: { width: 80, height: 80 },
  indicators: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: nativeLightTokens.spacing.sm,
    height: 36,
    backgroundColor: nativeLightTokens.color.canvas,
  },
  indicator: {
    width: 6,
    height: 6,
    borderRadius: 3,
    backgroundColor: nativeLightTokens.color.navigationContent,
  },
  selectedIndicator: { width: 24, backgroundColor: nativeLightTokens.color.primary },
});
