import { useEffect, useRef, useState } from 'react';
import { Image, StyleSheet, Text, View, type StyleProp, type ViewStyle } from 'react-native';
import { SkeletonBlock, useSkeletonMotion } from './loading-skeleton';
import { translateText } from './localization';

/** DP fiImage outline with a diagonal slash, inside the named image surface. */
export function ImageUnavailableIcon({ size = 40 }: { readonly size?: number }) {
  const { default: Svg, Path, Circle } = require('react-native-svg') as typeof import('react-native-svg');
  return (
    <Svg width={size} height={size} viewBox="0 0 24 24" fill="none" accessible={false}>
      <Path d="M8 3h11a2 2 0 0 1 2 2v11M21 21H5a2 2 0 0 1-2-2V5M3 3l18 18M3 17l5-5 4 4m2-2 2-2 5 5"
        stroke="#958B80" strokeWidth={1.6} strokeLinecap="round" strokeLinejoin="round" />
      <Circle cx={14.5} cy={7.5} r={1.5} stroke="#958B80" strokeWidth={1.6} />
    </Svg>
  );
}
type LoadStatus = 'loaded' | 'failed';
interface Props {
  readonly uri: string | null;
  readonly fallbackUri?: string | null;
  readonly pending?: boolean;
  readonly retainDuringRefresh?: boolean;
  readonly fallbackMode?: 'while-loading' | 'on-error';
  readonly fallbackAllowed?: boolean;
  readonly label?: string;
  readonly fallbackLabel?: string;
  /** `false`면 호출부가 준 `label`과 `fallbackLabel`을 콘텐츠로 보고 번역하지 않는다. 기본값 `true`는 UI 문구로 보고 번역한다. */
  readonly translate?: boolean;
  readonly style?: StyleProp<ViewStyle>;
  readonly active?: boolean;
  readonly accessible?: boolean;
  readonly revision?: string;
  readonly onError?: () => void;
  readonly onLoad?: () => void;
}
/** URI-bound display state only. Query owners retain retry/authorization authority. */
export function ContentImage({
  uri, fallbackUri = null, pending = false, fallbackMode = 'while-loading', label: labelProp, fallbackLabel: fallbackLabelProp,
  style, active = true, accessible = true, revision, onError, onLoad, fallbackAllowed = true, retainDuringRefresh = false, translate = true,
}: Props) {
  // 호출부가 label을 주지 않았을 때의 기본 문구는 UI 문구라서 항상 번역한다.
  const shown = (value: string | undefined, fallback: string) =>
    value === undefined || translate ? translateText(value ?? fallback) : value;
  const label = shown(labelProp, '장소 사진');
  const fallbackLabel = shown(fallbackLabelProp, '게시글 썸네일');
  const primaryKey = JSON.stringify([revision ?? null, uri]);
  const [primary, setPrimary] = useState<{ key: string; status: LoadStatus } | null>(null);
  const [fallback, setFallback] = useState<{ uri: string; status: LoadStatus } | null>(null);
  const [size, setSize] = useState({ width: 96, height: 96 });
  const live = useRef({ primaryKey, fallbackUri, active, pending, fallbackMode, mounted: true, token: {} });
  if (live.current.primaryKey !== primaryKey || live.current.fallbackUri !== fallbackUri ||
      live.current.active !== active || live.current.pending !== pending || live.current.fallbackMode !== fallbackMode) {
    live.current = { primaryKey, fallbackUri, active, pending, fallbackMode, mounted: live.current.mounted, token: {} };
  }
  const token = live.current.token;
  const current = () => live.current.mounted && live.current.active && live.current.token === token;
  useEffect(() => {
    live.current.mounted = true;
    return () => { live.current.mounted = false; };
  }, []);
  const primaryStatus = primary?.key === primaryKey ? primary.status : null;
  const fallbackStatus = fallback?.uri === fallbackUri ? fallback.status : null;
  const sameSource = uri !== null && uri === fallbackUri;
  // Keep only a still-supplied URI; the query owner removes revoked/expired photos.
  const primaryLoaded = active && (!pending || retainDuringRefresh) && uri !== null && primaryStatus === 'loaded';
  const retainedFallback = retainDuringRefresh && pending && fallbackStatus === 'loaded';
  const allowFallback = retainedFallback || (fallbackAllowed && !pending && (fallbackMode === 'while-loading' || uri === null || primaryStatus === 'failed'));
  const fallbackLoaded = active && allowFallback && fallbackUri !== null && !sameSource && fallbackStatus === 'loaded';
  const showFallback = !primaryLoaded && fallbackLoaded;
  const primaryPending = active && !pending && uri !== null && primaryStatus === null;
  const fallbackPending = active && allowFallback && fallbackUri !== null && !sameSource && fallbackStatus === null;
  const loading = !primaryLoaded && !showFallback && ((active && pending) || primaryPending || fallbackPending);
  const motion = useSkeletonMotion(undefined, loading);
  return (
    <View
      style={[styles.frame, style]}
      accessible={accessible}
      accessibilityRole="image"
      accessibilityLabel={primaryLoaded ? label : showFallback ? fallbackLabel : translateText(loading ? '이미지 불러오는 중' : fallbackAllowed ? '대표 이미지 없음' : '이미지를 확인하지 못했어요. 새로고침해 주세요.')}
      accessibilityState={{ busy: loading }}
      onLayout={(event) => {
        const { width, height } = event.nativeEvent.layout;
        if (width > 0 && height > 0) setSize(previous =>
          previous.width === width && previous.height === height ? previous : { width, height });
      }}
    >
      {!primaryLoaded && !showFallback ? (
        loading ? (
          <View testID="content-image-loading" style={StyleSheet.absoluteFill} pointerEvents="none">
            <SkeletonBlock width="100%" height={size.height} radius={0} progress={motion} sweepWidth={size.width} />
          </View>
        ) : (
          <View testID={fallbackAllowed ? 'content-image-unavailable' : 'content-image-retry'} style={styles.empty}>
            <ImageUnavailableIcon size={Math.min(48, Math.max(24, size.width * 0.32))} />
            {!fallbackAllowed ? <Text style={styles.retry}>{translateText('새로고침해 주세요')}</Text> : null}
          </View>
        )
      ) : null}
      {active && allowFallback && fallbackUri !== null && !sameSource && fallbackStatus !== 'failed' && !primaryLoaded ? (
        <Image
          key={fallbackUri}
          source={{ uri: fallbackUri }}
          accessible={false}
          accessibilityLabel={fallbackLabel}
          resizeMode="cover"
          style={[StyleSheet.absoluteFill, { opacity: showFallback ? 1 : 0 }]}
          onLoad={() => { if (current()) setFallback({ uri: fallbackUri, status: 'loaded' }); }}
          onError={() => { if (current()) setFallback({ uri: fallbackUri, status: 'failed' }); }}
        />
      ) : null}
      {active && (!pending || primaryLoaded) && uri !== null && primaryStatus !== 'failed' ? (
        <Image
          key={primaryKey}
          source={{ uri }}
          accessible={false}
          accessibilityLabel={label}
          resizeMode="cover"
          style={[StyleSheet.absoluteFill, { opacity: primaryLoaded ? 1 : 0 }]}
          onLoad={() => {
            if (!current()) return;
            setPrimary({ key: primaryKey, status: 'loaded' });
            onLoad?.();
          }}
          onError={() => {
            if (!current()) return;
            setPrimary({ key: primaryKey, status: 'failed' });
            onError?.();
          }}
        />
      ) : null}
    </View>
  );
}
const styles = StyleSheet.create({
  frame: { overflow: 'hidden', backgroundColor: '#F1EEE7' },
  empty: { flex: 1, alignItems: 'center', justifyContent: 'center' },
  retry: {fontSize: 11, lineHeight: 16, color: '#958B80', textAlign: 'center', paddingHorizontal: 4},
});
