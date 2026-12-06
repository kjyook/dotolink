import { useEffect, useState } from 'react';
import { Image, StyleSheet, View } from 'react-native';
import { nativeLightTokens as tokens } from '@pinpop/design-system/native';
import { useVideoPlayer, VideoView } from 'expo-video';

import { educationMedia as media } from './education-media';

/** Bundled, silent media; the poster also covers loading, failure and reduced motion. */
export function EducationVideo({
  kind,
  active,
  reducedMotion,
}: {
  readonly kind: keyof typeof media;
  readonly active: boolean;
  readonly reducedMotion: boolean;
}) {
  const [ready, setReady] = useState(false);
  const [failed, setFailed] = useState(false);
  const playback = active && !reducedMotion && !failed;
  const player = useVideoPlayer(playback ? media[kind].video : null, (video) => {
    video.muted = true;
    video.volume = 0;
    video.loop = true;
    video.allowsExternalPlayback = false;
    video.keepScreenOnWhilePlaying = false;
    video.showNowPlayingNotification = false;
    video.staysActiveInBackground = false;
  });
  useEffect(() => {
    const listener = player.addListener('statusChange', ({ status }) => {
      if (status === 'error') setFailed(true);
    });
    return () => listener.remove();
  }, [player]);
  useEffect(() => {
    setReady(false);
    if (playback) {
      try {
        player.play();
      } catch {
        setFailed(true);
      }
    } else {
      try {
        player.pause();
      } catch {
        /* Already released during teardown. */
      }
    }
    return () => {
      try {
        player.pause();
      } catch {
        /* Already released during teardown. */
      }
    };
  }, [player, playback]);
  return (
    <View
      pointerEvents="none"
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
      style={styles.fill}
    >
      {playback ? (
        <VideoView
          player={player}
          nativeControls={false}
          contentFit="contain"
          allowsPictureInPicture={false}
          startsPictureInPictureAutomatically={false}
          allowsVideoFrameAnalysis={false}
          fullscreenOptions={{ enable: false }}
          requiresLinearPlayback
          showsTimecodes={false}
          surfaceType="textureView"
          onFirstFrameRender={() => setReady(true)}
          style={[styles.fill, { backgroundColor: tokens.color.canvas }]}
        />
      ) : null}
      {!playback || !ready ? (
        <Image source={media[kind].poster} resizeMode="contain" style={styles.fill} />
      ) : null}
    </View>
  );
}
const styles = StyleSheet.create({
  fill: { ...StyleSheet.absoluteFill, width: '100%', height: '100%' },
});
