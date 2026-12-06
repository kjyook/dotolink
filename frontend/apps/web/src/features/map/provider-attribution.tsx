import { MAPTILER_BASEMAP_DEFINITION } from '@pinpop/shared';

import { Surface, Text } from '../../components/ui';

const { attribution } = MAPTILER_BASEMAP_DEFINITION;

export const MAPTILER_LOGO_SOURCE = '/map-provider/maptiler-logo.png';

/**
 * MapTiler and OpenStreetMap attribution. The strings, hrefs, PNG bytes and
 * aspect ratio are provider policy per R14/R15 and R27, so they are rendered
 * app-locally and are never delegated to design tokens. The whole block is
 * mounted only while the remote basemap is visible.
 *
 * It sits above the loading status scrim (`z-20` vs the overlay's `z-10`)
 * because the attribution is a provider obligation that must stay unobscured
 * for as long as the remote basemap is mounted, including the loading window.
 */
export function MapProviderAttribution({ visible }: { readonly visible: boolean }) {
  if (!visible) {
    return null;
  }

  return (
    <Surface
      className="pp-chrome-panel absolute bottom-5 left-5 z-20 flex items-center gap-3 rounded-[var(--pp-radius-md)] px-3 py-2"
      data-testid="map-provider-attribution"
    >
      <a
        href={attribution.logo.href}
        rel="noreferrer noopener"
        target="_blank"
        className="flex min-h-11 min-w-11 items-center"
      >
        {/* eslint-disable-next-line @next/next/no-img-element */}
        <img
          alt="MapTiler"
          src={MAPTILER_LOGO_SOURCE}
          width={attribution.logo.pixelWidth}
          height={attribution.logo.pixelHeight}
          className="h-5 w-auto"
        />
      </a>
      <Text as="span" className="flex items-center gap-2" textRole="caption">
        <a
          href={attribution.provider.href}
          rel="noreferrer noopener"
          target="_blank"
          className="inline-flex min-h-11 items-center underline"
        >
          {attribution.provider.text}
        </a>
        <a
          href={attribution.data.href}
          rel="noreferrer noopener"
          target="_blank"
          className="inline-flex min-h-11 items-center underline"
        >
          {attribution.data.text}
        </a>
      </Text>
    </Surface>
  );
}
