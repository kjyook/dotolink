import { Image, Linking, Pressable, StyleSheet, View } from 'react-native';
import { nativeLightTokens } from '@pinpop/design-system/native';
import { MAPTILER_BASEMAP_DEFINITION } from '@pinpop/shared';

import { Surface, Text } from '../../components/ui';
import maptilerLogo from '../../../assets/map-provider/maptiler-logo.png';

const { attribution } = MAPTILER_BASEMAP_DEFINITION;

export const MAPTILER_LOGO_ASSET = maptilerLogo;

/** Minimum press target required by PP-40 R12 and preserved by PP-44 R20. */
const MIN_TARGET = 44;

const LOGO_HEIGHT = 20;
// Derived, not rounded: R15 requires the official logo to keep its exact aspect
// ratio, and a rounded width would skew it by a fraction of a pixel.
const LOGO_WIDTH = (LOGO_HEIGHT * attribution.logo.pixelWidth) / attribution.logo.pixelHeight;

export const MAP_PROVIDER_LOGO_TEST_ID = 'map-provider-logo';
export const MAP_PROVIDER_ATTRIBUTION_TEST_ID = 'map-provider-attribution';

/**
 * Exported so the press-target and aspect-ratio contracts stay assertable: the
 * web renderer folds static styles into generated class names, which would hide
 * the 44dp minimum from a markup-only assertion.
 */
export const ATTRIBUTION_LINK_STYLE = {
  alignItems: 'center',
  justifyContent: 'center',
  minHeight: MIN_TARGET,
  minWidth: MIN_TARGET,
} as const;

export const ATTRIBUTION_LOGO_STYLE = {
  height: LOGO_HEIGHT,
  width: LOGO_WIDTH,
} as const;

/**
 * Bounds the block between both horizontal Safe Area edges so the panel can
 * never run under a cutout or past the map frame, while `alignItems` keeps the
 * panel itself content-sized instead of stretching across the frame.
 */
export const ATTRIBUTION_BOUNDS_STYLE = {
  alignItems: 'flex-start',
  position: 'absolute',
} as const;

export const ATTRIBUTION_CONTAINER_STYLE = {
  alignItems: 'center',
  borderColor: nativeLightTokens.color.borderSubtle,
  borderRadius: nativeLightTokens.radius.md,
  borderWidth: 1,
  flexDirection: 'row',
  gap: nativeLightTokens.spacing.sm,
  paddingHorizontal: nativeLightTokens.spacing.md,
  paddingVertical: nativeLightTokens.spacing.xs,
} as const;

/** Offset from the map frame edge, before the Safe Area inset is added. */
export const ATTRIBUTION_EDGE_OFFSET = nativeLightTokens.spacing.md;

export type AttributionUrlOpener = (url: string) => void;

export interface MapProviderAttributionInsets {
  readonly left: number;
  readonly right: number;
  readonly bottom: number;
}

const styles = StyleSheet.create({
  bounds: ATTRIBUTION_BOUNDS_STYLE,
  container: ATTRIBUTION_CONTAINER_STYLE,
  link: ATTRIBUTION_LINK_STYLE,
  logo: ATTRIBUTION_LOGO_STYLE,
  textLinks: {
    alignItems: 'center',
    flexDirection: 'row',
    flexShrink: 1,
    flexWrap: 'wrap',
    gap: nativeLightTokens.spacing.sm,
  },
});

/**
 * Pure press contract (R31/AC14): activating an attribution link opens exactly
 * the fixed provider URL through the injected opener. The default opener is
 * `Linking.openURL`; tests substitute a spy so the contract is verified without
 * a runtime tap, which R10 keeps unreachable in a debug build anyway.
 */
export function openFixedAttributionUrl(url: string, openUrl: AttributionUrlOpener): void {
  openUrl(url);
}

function AttributionLink({
  accessibilityLabel,
  children,
  openUrl,
  style,
  url,
}: {
  readonly accessibilityLabel: string;
  readonly children: React.ReactNode;
  readonly openUrl: AttributionUrlOpener;
  readonly style?: object;
  readonly url: string;
}) {
  return (
    <Pressable
      accessibilityLabel={accessibilityLabel}
      accessibilityRole="link"
      style={[styles.link, style]}
      onPress={() => openFixedAttributionUrl(url, openUrl)}
    >
      {children}
    </Pressable>
  );
}

/**
 * MapTiler and OpenStreetMap attribution. The strings, hrefs, PNG bytes and
 * aspect ratio are provider policy per R14/R15 and R27, so they are rendered
 * app-locally from the tracked asset and are never delegated to design tokens or
 * fetched at runtime. The whole block is mounted only while the remote basemap
 * is visible and is removed with it.
 *
 * `insets` offsets the block away from both horizontal Safe Area edges, which
 * the screen's root padding does not cover. The right edge is a bound rather
 * than an anchor, so the panel stays content-sized and its links wrap instead
 * of being clipped under font scaling.
 */
export function MapProviderAttribution({
  insets,
  openUrl = (url: string) => {
    void Linking.openURL(url);
  },
  visible,
}: {
  readonly insets: MapProviderAttributionInsets;
  readonly openUrl?: AttributionUrlOpener;
  readonly visible: boolean;
}) {
  if (!visible) {
    return null;
  }

  return (
    <View
      // The bounds strip spans the frame width, so it must not be a hit-test
      // target itself: `auto` would swallow the pan and pinch gestures R21/AC5
      // require, in the dead space beside the panel. The panel and its links
      // keep normal hit testing.
      pointerEvents="box-none"
      style={[
        styles.bounds,
        {
          bottom: ATTRIBUTION_EDGE_OFFSET + insets.bottom,
          left: ATTRIBUTION_EDGE_OFFSET + insets.left,
          right: ATTRIBUTION_EDGE_OFFSET + insets.right,
        },
      ]}
    >
      <Surface style={styles.container} testID={MAP_PROVIDER_ATTRIBUTION_TEST_ID}>
        <AttributionLink
          accessibilityLabel="MapTiler"
          openUrl={openUrl}
          url={attribution.logo.href}
        >
          <Image
            accessibilityIgnoresInvertColors
            resizeMode="contain"
            source={MAPTILER_LOGO_ASSET}
            style={styles.logo}
            testID={MAP_PROVIDER_LOGO_TEST_ID}
          />
        </AttributionLink>
        <View style={styles.textLinks}>
          <AttributionLink
            accessibilityLabel={attribution.provider.text}
            openUrl={openUrl}
            url={attribution.provider.href}
          >
            <Text textRole="caption" translate={false}>{attribution.provider.text}</Text>
          </AttributionLink>
          <AttributionLink
            accessibilityLabel={attribution.data.text}
            openUrl={openUrl}
            url={attribution.data.href}
          >
            <Text textRole="caption" translate={false}>{attribution.data.text}</Text>
          </AttributionLink>
        </View>
      </Surface>
    </View>
  );
}
