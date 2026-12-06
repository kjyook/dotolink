import { createElement, useLayoutEffect, useState, type ReactNode } from 'react';
import type { NativeMyHomeFeatureProps } from './my-home-feature';

// The default-off path does not initialize the native image renderer.
export function NativeMyHomeFeature(props: NativeMyHomeFeatureProps) {
  const { NativeMyHomeFeature: Feature } =
    require('./my-home-feature') as typeof import('./my-home-feature');
  return createElement(Feature, props);
}
export { myHomeEnabled } from './home-controller';
export type { MyHomePort, HomeWireRequest, HomeWireResponse } from './home-controller';

export { NativeMyHomeController } from './home-controller';
export function useNativeMyHomeMapAvatar(
  selection: import('@pinpop/shared/my-home-customization').MyHomeSelection | null,
  ownerEpoch: number,
  active: boolean,
) {
  type Prepared = Awaited<ReturnType<typeof import('./map-avatar').selectNativeMyHomeMapAvatar>>;
  const identity = `${ownerEpoch}:${JSON.stringify(selection)}`;
  const [ready, setReady] = useState<{ identity: string; avatar: Prepared } | null>(null);
  useLayoutEffect(() => {
    let stale = false,
      current: Prepared | undefined;
    setReady(null);
    if (active && selection) {
      void Promise.resolve()
        .then(() => {
          return import('./map-avatar').then((module) =>
            module.selectNativeMyHomeMapAvatar(selection),
          );
        })
        .then(
          (avatar) => {
            if (stale) avatar.release();
            else {
              current = avatar;
              setReady({ identity, avatar });
            }
          },
          () => {
            /* Generic marker; user navigation can retry without affecting private state. */
          },
        );
    }
    return () => {
      stale = true;
      current?.release();
    };
  }, [identity, active]);
  return active && ready?.identity === identity ? ready.avatar : null;
}

/** Visible ranking rows only: resolves a public avatar projection or stays null (placeholder). */
export function useNativeMyHomeRankingAvatar(
  avatar: import('./map-avatar').RankingAvatar | null,
  ownerEpoch: number,
  active: boolean,
) {
  type Prepared = Awaited<ReturnType<typeof import('./map-avatar').selectNativeMyHomeRankingAvatar>>;
  const identity = `${ownerEpoch}:${avatar?.bodyId ?? ''}:${avatar?.outfitId ?? ''}`;
  const [ready, setReady] = useState<{ identity: string; avatar: Prepared } | null>(null);
  useLayoutEffect(() => {
    let stale = false,
      current: Prepared | undefined;
    setReady(null);
    if (active && avatar) {
      void import('./map-avatar')
        .then((module) => (stale ? null : module.selectNativeMyHomeRankingAvatar(avatar, () => !stale)))
        .then(
          (prepared) => {
            if (!prepared) return;
            if (stale) prepared.release();
            else {
              current = prepared;
              setReady({ identity, avatar: prepared });
            }
          },
          () => {
            /* Unknown or unavailable artwork keeps the placeholder. */
          },
        );
    }
    return () => {
      stale = true;
      current?.release();
    };
  }, [identity, active]);
  return active && ready?.identity === identity ? ready.avatar : null;
}

export function getSquirrelPawSource() {
  return require('./assets/squirrel-paw-filled.svg');
}

export function NativeMyHomeSettingsScreen(
  props: import('react').ComponentProps<
    typeof import('./home-settings').NativeMyHomeSettingsScreen
  >,
) {
  const { NativeMyHomeSettingsScreen: Screen } =
    require('./home-settings') as typeof import('./home-settings');
  return createElement(Screen, props);
}

export { NativeShareSetupGuideEntry } from './share-setup-guide-entry';

/** Test-only public composition for the disposable Native motion host. */
export function NativeMyHomeMotionPreviewFixture(
  props: import('./squirrel-motion/motion-preview.fixture').MotionPreviewProps,
) {
  const { NativeMyHomeMotionPreviewFixture: Preview } =
    require('./squirrel-motion/motion-preview.fixture') as typeof import('./squirrel-motion/motion-preview.fixture');
  return createElement(Preview, props);
}
export type { MotionInspectionMode } from './squirrel-motion/motion-preview.fixture';

/** Reuse the optional complete-artwork renderer for the app's branded entry. */
export function NativeBrandSquirrel({
  source,
  enabled,
  fallback,
}: {
  readonly source: import('./squirrel-motion/texture-loader').TextureSource;
  readonly enabled: boolean;
  readonly fallback: ReactNode;
}) {
  const { HomeSquirrelMotion } =
    require('./squirrel-motion/home-squirrel-motion') as typeof import('./squirrel-motion/home-squirrel-motion');
  return createElement(HomeSquirrelMotion, {
    source,
    enabled,
    fallback,
    outfitId: null,
    interactionEpoch: 0,
  });
}

/** 영어 표시 사전. 표시 언어가 영어일 때만 app root가 불러온다. */
export function loadEnglishCopy() {
  return (require('./copy.en') as typeof import('./copy.en')).englishCopy;
}
