import { afterEach, describe, expect, it, vi } from 'vitest';

const drawn = vi.hoisted(() => ({ frames: [] as { signTexts?: readonly string[] }[] }));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useEffect: () => undefined,
  useMemo: (compute: () => unknown) => compute(),
}));
vi.mock('react-native', () => ({ StyleSheet: { absoluteFill: {} } }));
vi.mock('@shopify/react-native-skia', () => ({
  Canvas: 'canvas', Picture: 'picture',
  createPicture: (draw: (canvas: unknown) => void) => { draw({}); return {}; },
  useFont: () => ({}), useImage: () => ({}),
}));
vi.mock('react-native-reanimated', () => ({ useDerivedValue: (compute: () => unknown) => ({ value: compute() }) }));
vi.mock('./assets', () => ({ VILLAGE_BACKGROUND: 1, VILLAGE_SIGN_FONT: 2 }));
vi.mock('./draw-scene', () => ({ drawVillageFrame: (_canvas: unknown, frame: { signTexts?: readonly string[] }) => void drawn.frames.push(frame) }));

import { installEnglishMode, restoreKoreanMode } from '../../../app/english-mode.test-support';
import { englishCopy } from '../copy.en';
import { coverProjection } from '../model/projection';
import { VillageCanvas } from './village-canvas';

const render = () => {
  drawn.frames.length = 0;
  VillageCanvas({ projection: coverProjection(390, 753), sceneMs: { value: 0 } as never, reactions: { value: [] } as never, reduced: false, onReady: () => undefined, onError: () => undefined });
  return drawn.frames.at(-1)?.signTexts;
};

afterEach(() => restoreKoreanMode());

describe('village signboards', () => {
  it('hands the sign text to the Skia drawing function in the display language', () => {
    expect(render()).toEqual(['커뮤니티', '미니게임', '공지사항', '랭킹', '꾸미기상점']);
    installEnglishMode([englishCopy]);
    expect(render()).toEqual(['Community', 'Mini games', 'Announcements', 'Rankings', 'Decor shop']);
  });
});
