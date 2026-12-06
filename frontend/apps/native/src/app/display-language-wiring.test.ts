import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * `App.tsx`와 마이룸 기능은 이 테스트 환경에서 통째로 그리기 어려워 배선을 소스 원문으로 확인한다.
 * 언어 결정과 설정 항목의 동작은 `display-language.test.ts`와
 * `home-settings-language.component.test.tsx`가 실행해서 확인한다.
 */
const read = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');

describe('display language wiring', () => {
  const app = read('../../App.tsx');

  it('installs the language once at module scope before any component renders', () => {
    expect(app.match(/^installAppDisplayLanguage\(loadEnglishCopies\);$/gm)).toHaveLength(1);
    expect(app.match(/^const displayLanguageSetting = createDisplayLanguageSetting\(\);$/gm)).toHaveLength(1);
    expect(app.match(/installAppDisplayLanguage\(/g)).toHaveLength(1);
    expect(app.indexOf('installAppDisplayLanguage(loadEnglishCopies);')).toBeLessThan(
      app.indexOf('export default function App'),
    );
  });

  it('passes the setting to both places that open the settings menu', () => {
    expect(app.match(/displayLanguage=\{displayLanguageSetting\}/g)).toHaveLength(2);
    const use = (component: string) => {
      const start = app.indexOf(`<${component}`);
      return app.slice(start, app.indexOf('/>', start));
    };
    expect(use('NativeMyHomeFeature')).toContain('displayLanguage={displayLanguageSetting}');
    expect(use('NativeMyHomeSettingsScreen')).toContain('displayLanguage={displayLanguageSetting}');
  });

  it('forwards the setting from the My Room feature to its settings menu', () => {
    const feature = read('../features/my-home/my-home-feature.tsx');
    expect(feature).toContain('readonly displayLanguage?: MyHomeDisplayLanguageSetting;');
    expect(feature).toMatch(/<MyHomeSettingsContent\s+\{\.\.\.props\}/);
  });
});
