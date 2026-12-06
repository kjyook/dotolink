import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const native = vi.hoisted(() => {
  const state = {
    os: 'ios',
    stored: {} as Record<string, unknown>,
    throwOnAccess: false,
    platformReads: 0,
    settingsReads: 0,
    writes: [] as Record<string, unknown>[],
  };
  const settings = {
    get: (key: string) => state.stored[key],
    set: (values: Record<string, unknown>) => {
      state.writes.push(values);
      Object.assign(state.stored, values);
    },
  };
  return { state, settings };
});

vi.mock('react-native', () => ({
  get Platform() {
    native.state.platformReads += 1;
    if (native.state.throwOnAccess) throw new Error('Platform must not be read');
    return { OS: native.state.os };
  },
  get Settings() {
    native.state.settingsReads += 1;
    if (native.state.throwOnAccess) throw new Error('Settings must not be read');
    return native.settings;
  },
}));

import { displayLanguage, translateText, type EnglishCopy } from '../components/ui/localization';
import {
  DISPLAY_LANGUAGE_STORAGE_KEY,
  createDisplayLanguageSetting,
  englishModeAvailable,
  installAppDisplayLanguage,
  readDisplayLanguage,
  resetAppDisplayLanguageForTest,
  resolveDisplayLanguage,
} from './display-language';

const FLAG = 'EXPO_PUBLIC_PINPOP_ENGLISH_MODE_ENABLED';
const copy: EnglishCopy = { owner: 'test', status: 'complete', entries: { 저장: 'Save' } };

beforeEach(() => {
  native.state.os = 'ios';
  native.state.stored = {};
  native.state.throwOnAccess = false;
  native.state.platformReads = 0;
  native.state.settingsReads = 0;
  native.state.writes = [];
});
afterEach(() => {
  vi.unstubAllEnvs();
  resetAppDisplayLanguageForTest();
});

describe('resolveDisplayLanguage', () => {
  it.each([
    [['ja-JP'], 'ko'],
    [['ja-JP', 'en-US'], 'en'],
    [['ja-JP', 'ko-KR'], 'ko'],
    [['en-US', 'ko-KR'], 'en'],
    [['ko-KR', 'en-US'], 'ko'],
    [['en'], 'en'],
    [['EN_us'], 'en'],
    [[], 'ko'],
    [undefined, 'ko'],
    ['en-US', 'ko'],
    [[42, null, 'en-GB'], 'en'],
  ])('uses the first Korean or English preferred language: %j -> %s', (preferredLanguages, expected) => {
    expect(resolveDisplayLanguage({ selection: undefined, preferredLanguages })).toBe(expected);
  });

  it('lets the in-app selection win over the device languages', () => {
    expect(resolveDisplayLanguage({ selection: 'en', preferredLanguages: ['ko-KR'] })).toBe('en');
    expect(resolveDisplayLanguage({ selection: 'ko', preferredLanguages: ['en-US'] })).toBe('ko');
  });

  it('ignores an unknown stored selection', () => {
    expect(resolveDisplayLanguage({ selection: 'ja', preferredLanguages: ['en-US'] })).toBe('en');
    expect(resolveDisplayLanguage({ selection: null, preferredLanguages: ['ja-JP'] })).toBe('ko');
  });
});

describe('activation', () => {
  it.each([undefined, '', '0', 'true', '1 '])('stays Korean without reading the device when the flag is %j', (flag) => {
    if (flag !== undefined) vi.stubEnv(FLAG, flag);
    native.state.throwOnAccess = true;
    native.state.stored = { AppleLanguages: ['en-US'], [DISPLAY_LANGUAGE_STORAGE_KEY]: 'en' };
    const loadCopies = vi.fn(() => [copy]);
    expect(englishModeAvailable()).toBe(false);
    expect(readDisplayLanguage()).toBe('ko');
    expect(installAppDisplayLanguage(loadCopies)).toBe('ko');
    expect(createDisplayLanguageSetting()).toBeUndefined();
    expect(displayLanguage()).toBe('ko');
    expect(translateText('저장')).toBe('저장');
    expect(loadCopies).not.toHaveBeenCalled();
    expect(native.state.platformReads).toBe(0);
    expect(native.state.settingsReads).toBe(0);
  });

  it('stays Korean on Android without reading settings or loading dictionaries', () => {
    vi.stubEnv(FLAG, '1');
    native.state.os = 'android';
    native.state.stored = { AppleLanguages: ['en-US'], [DISPLAY_LANGUAGE_STORAGE_KEY]: 'en' };
    const loadCopies = vi.fn(() => [copy]);
    expect(installAppDisplayLanguage(loadCopies)).toBe('ko');
    expect(createDisplayLanguageSetting()).toBeUndefined();
    expect(loadCopies).not.toHaveBeenCalled();
    expect(native.state.settingsReads).toBe(0);
  });

  it('falls back to Korean when the device settings cannot be read', () => {
    vi.stubEnv(FLAG, '1');
    native.state.throwOnAccess = true;
    const loadCopies = vi.fn(() => [copy]);
    expect(readDisplayLanguage()).toBe('ko');
    expect(installAppDisplayLanguage(loadCopies)).toBe('ko');
    expect(createDisplayLanguageSetting()).toBeUndefined();
    expect(loadCopies).not.toHaveBeenCalled();
  });

  it('falls back to Korean when the dictionaries cannot be loaded', () => {
    vi.stubEnv(FLAG, '1');
    native.state.stored = { AppleLanguages: ['en-US'] };
    expect(
      installAppDisplayLanguage(() => {
        throw new Error('dictionary load failed');
      }),
    ).toBe('ko');
    expect(displayLanguage()).toBe('ko');
  });
});

describe('installed display language', () => {
  it('follows the device language and loads dictionaries only in English', () => {
    vi.stubEnv(FLAG, '1');
    native.state.stored = { AppleLanguages: ['en-US', 'ko-KR'] };
    const loadCopies = vi.fn(() => [copy]);
    expect(installAppDisplayLanguage(loadCopies)).toBe('en');
    expect(loadCopies).toHaveBeenCalledOnce();
    expect(translateText('저장')).toBe('Save');
  });

  it('does not load dictionaries on a Korean device', () => {
    vi.stubEnv(FLAG, '1');
    native.state.stored = { AppleLanguages: ['ko-KR', 'en-US'] };
    const loadCopies = vi.fn(() => [copy]);
    expect(installAppDisplayLanguage(loadCopies)).toBe('ko');
    expect(loadCopies).not.toHaveBeenCalled();
  });

  it('shows Korean on a device with neither Korean nor English', () => {
    vi.stubEnv(FLAG, '1');
    native.state.stored = { AppleLanguages: ['ja-JP', 'fr-FR'] };
    expect(installAppDisplayLanguage(() => [copy])).toBe('ko');
  });

  it('keeps the language for the whole process after the stored selection changes', () => {
    vi.stubEnv(FLAG, '1');
    native.state.stored = { AppleLanguages: ['ko-KR'] };
    const loadCopies = vi.fn(() => [copy]);
    expect(installAppDisplayLanguage(loadCopies)).toBe('ko');
    const setting = createDisplayLanguageSetting()!;
    setting.select('en');
    native.state.stored.AppleLanguages = ['en-US'];
    expect(installAppDisplayLanguage(loadCopies)).toBe('ko');
    expect(displayLanguage()).toBe('ko');
    expect(translateText('저장')).toBe('저장');
    expect(loadCopies).not.toHaveBeenCalled();
  });
});

describe('language setting port', () => {
  it('stores the selection under the PinPopDisplayLanguage key', () => {
    expect(DISPLAY_LANGUAGE_STORAGE_KEY).toBe('PinPopDisplayLanguage');
  });

  it('stores only the selection key and reports that a restart is required', () => {
    vi.stubEnv(FLAG, '1');
    native.state.stored = { AppleLanguages: ['ko-KR'] };
    installAppDisplayLanguage(() => [copy]);
    const setting = createDisplayLanguageSetting()!;
    expect(setting.selection()).toBe('auto');
    expect(setting.restartRequired()).toBe(false);

    setting.select('en');
    expect(native.state.writes).toEqual([{ [DISPLAY_LANGUAGE_STORAGE_KEY]: 'en' }]);
    expect(setting.selection()).toBe('en');
    expect(setting.restartRequired()).toBe(true);
    expect(displayLanguage()).toBe('ko');

    setting.select('ko');
    expect(setting.selection()).toBe('ko');
    expect(setting.restartRequired()).toBe(false);
  });

  it('removes the stored value when following the device setting', () => {
    vi.stubEnv(FLAG, '1');
    native.state.stored = { AppleLanguages: ['en-US'], [DISPLAY_LANGUAGE_STORAGE_KEY]: 'ko' };
    installAppDisplayLanguage(() => [copy]);
    const setting = createDisplayLanguageSetting()!;
    expect(setting.selection()).toBe('ko');

    setting.select('auto');
    expect(native.state.writes).toEqual([{ [DISPLAY_LANGUAGE_STORAGE_KEY]: null }]);
    expect(setting.selection()).toBe('auto');
    expect(setting.restartRequired()).toBe(true);
  });
});
