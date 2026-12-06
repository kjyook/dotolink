import { useEffect, useState, type ReactNode } from 'react';
import {
  AccessibilityInfo,
  AppState,
  Image,
  StyleSheet,
  View,
  type AppStateStatus,
} from 'react-native';
import { useVideoPlayer, VideoView, type VideoPlayer } from 'expo-video';

export type ShareTutorialSocialBackground =
  | Readonly<{ kind: 'synthetic' }>
  | Readonly<{ kind: 'bundled-image'; source: number }>
  | Readonly<{
      kind: 'bundled-video';
      source: number;
      posterSource: number;
    }>;

interface ShareTutorialSocialBackgroundLayerProps {
  readonly background?: ShareTutorialSocialBackground;
  readonly contrastOpacity?: number;
  readonly fallback: ReactNode;
}

const styles = StyleSheet.create({
  fill: {
    bottom: 0,
    left: 0,
    position: 'absolute',
    right: 0,
    top: 0,
  },
  media: {
    height: '100%',
    width: '100%',
  },
});

function isBundledModuleId(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value > 0;
}

function DecorativeLayer({ children }: { readonly children: ReactNode }) {
  return (
    <View
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
      pointerEvents="none"
      style={styles.fill}
    >
      {children}
    </View>
  );
}

function ContrastScrim({ opacity = 0.26 }: { readonly opacity?: number }) {
  return (
    <View
      importantForAccessibility="no"
      style={[styles.fill, { backgroundColor: `rgba(0, 0, 0, ${opacity})` }]}
    />
  );
}

function BundledImageBackground({
  contrastOpacity,
  fallback,
  source,
}: {
  readonly fallback: ReactNode;
  readonly contrastOpacity?: number;
  readonly source: number;
}) {
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    setFailed(false);
  }, [source]);

  if (failed) {
    return fallback;
  }

  return (
    <DecorativeLayer>
      <Image
        cssInterop={false}
        onError={() => setFailed(true)}
        resizeMode="cover"
        source={source}
        style={styles.media}
        testID="share-tutorial-social-background-image"
      />
      <ContrastScrim opacity={contrastOpacity} />
    </DecorativeLayer>
  );
}

function pauseWithoutThrowing(player: VideoPlayer) {
  try {
    player.pause();
  } catch {
    // The source may already have been released by useVideoPlayer during teardown.
  }
}

function SilentCoverVideo({
  onFirstFrameRender,
  player,
}: {
  readonly onFirstFrameRender: () => void;
  readonly player: VideoPlayer;
}) {
  return (
    <VideoView
      allowsPictureInPicture={false}
      allowsVideoFrameAnalysis={false}
      contentFit="cover"
      fullscreenOptions={{ enable: false }}
      nativeControls={false}
      onFirstFrameRender={onFirstFrameRender}
      player={player}
      requiresLinearPlayback
      showsTimecodes={false}
      startsPictureInPictureAutomatically={false}
      style={styles.media}
      surfaceType="textureView"
      testID="share-tutorial-social-background-video"
    />
  );
}

function BundledVideoBackground({
  contrastOpacity,
  fallback,
  posterSource,
  source,
}: {
  readonly fallback: ReactNode;
  readonly contrastOpacity?: number;
  readonly posterSource: number;
  readonly source: number;
}) {
  const [appState, setAppState] = useState<AppStateStatus>(AppState.currentState);
  const [firstFrameRendered, setFirstFrameRendered] = useState(false);
  const [posterFailed, setPosterFailed] = useState(false);
  const [reduceMotionEnabled, setReduceMotionEnabled] = useState<boolean | null>(null);
  const [videoFailed, setVideoFailed] = useState(false);

  useEffect(() => {
    let active = true;
    setReduceMotionEnabled(null);

    AccessibilityInfo.isReduceMotionEnabled()
      .then((enabled) => {
        if (active) {
          setReduceMotionEnabled(enabled);
        }
      })
      .catch(() => {
        if (active) {
          setReduceMotionEnabled(true);
        }
      });

    const subscription = AccessibilityInfo.addEventListener(
      'reduceMotionChanged',
      setReduceMotionEnabled,
    );
    return () => {
      active = false;
      subscription.remove();
    };
  }, []);

  useEffect(() => {
    const subscription = AppState.addEventListener('change', setAppState);
    return () => subscription.remove();
  }, []);

  useEffect(() => {
    setFirstFrameRendered(false);
    setPosterFailed(false);
    setVideoFailed(false);
  }, [posterSource, source]);

  const playbackAllowed = reduceMotionEnabled === false && appState === 'active' && !videoFailed;
  const player = useVideoPlayer(playbackAllowed ? source : null, (configuredPlayer) => {
    configuredPlayer.allowsExternalPlayback = false;
    configuredPlayer.keepScreenOnWhilePlaying = false;
    configuredPlayer.loop = true;
    configuredPlayer.muted = true;
    configuredPlayer.showNowPlayingNotification = false;
    configuredPlayer.staysActiveInBackground = false;
    configuredPlayer.volume = 0;
  });

  useEffect(() => {
    const subscription = player.addListener('statusChange', ({ status }) => {
      if (status === 'error') {
        setVideoFailed(true);
      }
    });
    return () => subscription.remove();
  }, [player]);

  useEffect(() => {
    if (!playbackAllowed) {
      setFirstFrameRendered(false);
      pauseWithoutThrowing(player);
      return;
    }

    try {
      player.play();
    } catch {
      setVideoFailed(true);
    }

    return () => pauseWithoutThrowing(player);
  }, [playbackAllowed, player]);

  const waitingForVideo = !playbackAllowed || !firstFrameRendered;
  const showSyntheticFallback = waitingForVideo && posterFailed;

  if (showSyntheticFallback) {
    return (
      <DecorativeLayer>
        {playbackAllowed ? (
          <SilentCoverVideo
            onFirstFrameRender={() => setFirstFrameRendered(true)}
            player={player}
          />
        ) : null}
        {fallback}
      </DecorativeLayer>
    );
  }

  return (
    <DecorativeLayer>
      {playbackAllowed ? (
        <SilentCoverVideo onFirstFrameRender={() => setFirstFrameRendered(true)} player={player} />
      ) : null}
      {waitingForVideo ? (
        <Image
          cssInterop={false}
          onError={() => setPosterFailed(true)}
          resizeMode="cover"
          source={posterSource}
          style={[styles.fill, styles.media]}
          testID="share-tutorial-social-background-poster"
        />
      ) : null}
      <ContrastScrim opacity={contrastOpacity} />
    </DecorativeLayer>
  );
}

/**
 * Decorative renderer for the active SOCIAL_CONTENT canvas. Runtime validation keeps accidental
 * URI-shaped or invalid values on the repository-owned synthetic fallback.
 */
export function ShareTutorialSocialBackgroundLayer({
  background = { kind: 'synthetic' },
  contrastOpacity,
  fallback,
}: ShareTutorialSocialBackgroundLayerProps) {
  if (typeof background !== 'object' || background === null) {
    return fallback;
  }

  if (background.kind === 'bundled-image' && isBundledModuleId(background.source)) {
    return (
      <BundledImageBackground
        contrastOpacity={contrastOpacity}
        fallback={fallback}
        source={background.source}
      />
    );
  }

  if (
    background.kind === 'bundled-video' &&
    isBundledModuleId(background.source) &&
    isBundledModuleId(background.posterSource)
  ) {
    return (
      <BundledVideoBackground
        contrastOpacity={contrastOpacity}
        fallback={fallback}
        posterSource={background.posterSource}
        source={background.source}
      />
    );
  }

  return fallback;
}
