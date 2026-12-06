import { useEffect, useMemo } from 'react';
import { StyleSheet } from 'react-native';
import { Canvas, createPicture, Picture, useFont, useImage } from '@shopify/react-native-skia';
import { useDerivedValue, type SharedValue } from 'react-native-reanimated';
import { SIGN_FONT_SIZE, SIGNS } from '../model/art';
import type { Projection } from '../model/projection';
import type { VillageReaction } from '../model/reactions';
import { VILLAGE_BACKGROUND, VILLAGE_SIGN_FONT } from './assets';
import { drawVillageFrame } from './draw-scene';
import { displayLanguage, translateText } from '../../../components/ui/localization';

export interface VillageCanvasProps {
  readonly projection: Projection;
  readonly sceneMs: SharedValue<number>;
  readonly reactions: SharedValue<readonly VillageReaction[]>;
  readonly reduced: boolean;
  readonly onReady: () => void;
  readonly onError: () => void;
}

/** One Skia canvas; every frame is recorded as a single picture on the UI thread. */
export function VillageCanvas({ projection, sceneMs, reactions, reduced, onReady, onError }: VillageCanvasProps) {
  const image = useImage(VILLAGE_BACKGROUND, onError);
  // A missing sign font only drops the signboard text; the village itself still draws.
  const signFont = useFont(VILLAGE_SIGN_FONT, SIGN_FONT_SIZE);
  // 간판 문구는 worklet 밖인 여기서 표시 언어로 옮겨 그리는 함수에 넘긴다. 렌더마다 같은 배열을
  // 넘겨야 그림을 만드는 worklet이 다시 만들어지지 않는다.
  const language = displayLanguage();
  const signTexts = useMemo(() => SIGNS.map((sign) => translateText(sign.text)), [language]);
  useEffect(() => {
    if (image) onReady();
  }, [image, onReady]);
  const picture = useDerivedValue(() =>
    createPicture(
      (canvas) => {
        if (image)
          drawVillageFrame(canvas, { image, projection, wallMs: sceneMs.value, reactions: reactions.value, reduced, signFont, signTexts });
      },
      { width: projection.width, height: projection.height },
    ),
  );
  return (
    <Canvas style={StyleSheet.absoluteFill} pointerEvents="none">
      <Picture picture={picture} />
    </Canvas>
  );
}
