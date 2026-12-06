import { describe, expect, it } from 'vitest';

import appConfigSource from '../../../app.json?raw';
import packageSource from '../../../package.json?raw';
import textSource from '../ui/text.tsx?raw';
import authSurfaceSource from '../../features/auth/auth-surface.tsx?raw';
import mapCanvasSource from '../../features/map/local-map-canvas.tsx?raw';
import placeScreenSource from '../../features/place-candidate-selection/place-candidate-selection-screen.tsx?raw';
import urlPreviewSource from '../../features/url-preview/url-preview-screen.tsx?raw';

describe('Native KakaoOTF build-time foundation (PP-151 AC13)', () => {
  it('registers the exact local Regular/Bold assets with the expo-font config plugin', () => {
    const appConfig = JSON.parse(appConfigSource) as {
      expo: { plugins: readonly unknown[] };
    };
    const fontPlugin = appConfig.expo.plugins.find(
      (plugin) => Array.isArray(plugin) && plugin[0] === 'expo-font',
    );

    expect(fontPlugin).toEqual([
      'expo-font',
      {
        android: {
          fonts: [
            {
              fontFamily: 'KakaoOTF',
              fontDefinitions: [
                { path: './assets/fonts/KakaoOTFRegular.otf', weight: 400 },
                { path: './assets/fonts/KakaoOTFBold.otf', weight: 700 },
              ],
            },
          ],
        },
        ios: {
          fonts: ['./assets/fonts/KakaoOTFRegular.otf', './assets/fonts/KakaoOTFBold.otf'],
        },
      },
    ]);

    const packageJson = JSON.parse(packageSource) as {
      dependencies: Record<string, string>;
    };
    expect(packageJson.dependencies['expo-font']).toBe('~57.0.1');
    expect(packageJson.dependencies['react-native-svg']).toBe('15.15.4');
  });

  it('applies the resolved family after the caller style and covers every raw Text exception', () => {
    expect(textSource).toContain('StyleSheet.flatten([baseStyle, style])?.fontWeight');
    expect(textSource).toContain('style={[baseStyle, style, { fontFamily }]}');
    expect(authSurfaceSource).not.toMatch(/Text as NativeText|<NativeText/);
    expect(mapCanvasSource).toContain('resolveNativeKakaoOtfFamily');
    expect(placeScreenSource).toContain('resolveNativeKakaoOtfFamily');
    expect(urlPreviewSource).toContain('resolveNativeKakaoOtfFamily');
  });

  it('does not introduce runtime font loading or remote font requests', () => {
    for (const source of [
      appConfigSource,
      textSource,
      authSurfaceSource,
      mapCanvasSource,
      placeScreenSource,
      urlPreviewSource,
    ]) {
      expect(source).not.toMatch(/useFonts|loadAsync|getLoadedFonts|isLoaded|https?:\/\/.*font/i);
    }
  });
});
