import { Platform, Settings } from 'react-native';

import {
  displayLanguage,
  installDisplayLanguage,
  type DisplayLanguage,
  type EnglishCopy,
} from '../components/ui/localization';

/** 앱 내 언어 선택을 담는 기기 로컬 `NSUserDefaults` key. 없으면 기기 설정을 따른다. */
export const DISPLAY_LANGUAGE_STORAGE_KEY = 'PinPopDisplayLanguage';
const PREFERRED_LANGUAGES_KEY = 'AppleLanguages';

export type DisplayLanguageSelection = 'auto' | DisplayLanguage;

/** 설정 메뉴의 언어 항목이 쓰는 port. 선택은 저장만 하고 현재 표시 언어는 바꾸지 않는다. */
export interface DisplayLanguageSetting {
  readonly selection: () => DisplayLanguageSelection;
  /** 선택이 가리키는 언어가 현재 표시 언어와 달라 앱을 다시 실행해야 적용되는지. */
  readonly restartRequired: () => boolean;
  /** 선택을 기기에만 저장한다. `auto`는 저장값을 지운다. */
  readonly select: (selection: DisplayLanguageSelection) => void;
}

let installedLanguage: DisplayLanguage | null = null;

/**
 * 영어 모드는 빌드 플래그가 켜진 iOS에서만 가능하다. 플래그가 꺼져 있으면 `Platform`과
 * `Settings`에 접근하지 않는다.
 */
export function englishModeAvailable(): boolean {
  return process.env.EXPO_PUBLIC_PINPOP_ENGLISH_MODE_ENABLED === '1' && Platform.OS === 'ios';
}

/** `앱 내 선택 ?? 기기 선호 언어 목록의 첫 ko|en ?? ko`. */
export function resolveDisplayLanguage(input: {
  readonly selection: unknown;
  readonly preferredLanguages: unknown;
}): DisplayLanguage {
  if (input.selection === 'ko' || input.selection === 'en') return input.selection;
  if (Array.isArray(input.preferredLanguages)) {
    for (const tag of input.preferredLanguages) {
      if (typeof tag !== 'string') continue;
      const primary = tag.split(/[-_]/)[0]?.toLowerCase();
      if (primary === 'ko' || primary === 'en') return primary;
    }
  }
  return 'ko';
}

/** 저장된 선택과 기기 설정으로 정한 언어. 조건이 맞지 않거나 읽기가 실패하면 `ko`다. */
export function readDisplayLanguage(): DisplayLanguage {
  try {
    if (!englishModeAvailable()) return 'ko';
    return resolveDisplayLanguage({
      selection: Settings.get(DISPLAY_LANGUAGE_STORAGE_KEY),
      preferredLanguages: Settings.get(PREFERRED_LANGUAGES_KEY),
    });
  } catch {
    return 'ko';
  }
}

/**
 * 프로세스의 표시 언어를 한 번 정해 설치한다. `App.tsx`가 module scope에서 첫 렌더 전에
 * 호출한다. 영어일 때만 `loadCopies`로 사전을 불러온다.
 */
export function installAppDisplayLanguage(
  loadCopies: () => readonly EnglishCopy[],
): DisplayLanguage {
  if (installedLanguage) return installedLanguage;
  let language = readDisplayLanguage();
  if (language === 'en') {
    try {
      installDisplayLanguage('en', loadCopies());
    } catch {
      language = 'ko';
      installDisplayLanguage('ko');
    }
  }
  installedLanguage = language;
  return language;
}

function readSelection(): DisplayLanguageSelection {
  try {
    const stored: unknown = Settings.get(DISPLAY_LANGUAGE_STORAGE_KEY);
    return stored === 'ko' || stored === 'en' ? stored : 'auto';
  } catch {
    return 'auto';
  }
}

function restartRequired(): boolean {
  try {
    const next = resolveDisplayLanguage({
      selection: Settings.get(DISPLAY_LANGUAGE_STORAGE_KEY),
      preferredLanguages: Settings.get(PREFERRED_LANGUAGES_KEY),
    });
    return next !== displayLanguage();
  } catch {
    return false;
  }
}

/** 선택을 기기에만 저장한다. 서버·분석으로는 보내지 않는다. */
function writeSelection(selection: DisplayLanguageSelection): void {
  try {
    Settings.set({ [DISPLAY_LANGUAGE_STORAGE_KEY]: selection === 'auto' ? null : selection });
  } catch {
    // 저장에 실패하면 선택이 바뀌지 않고 다음 실행의 언어도 그대로다.
  }
}

/**
 * 설정 메뉴의 언어 항목에 넘길 port. 영어 모드를 쓸 수 없으면 `undefined`라서 항목이 보이지
 * 않고 `Settings`에도 접근하지 않는다.
 */
export function createDisplayLanguageSetting(): DisplayLanguageSetting | undefined {
  let available = false;
  try {
    available = englishModeAvailable();
  } catch {
    available = false;
  }
  if (!available) return undefined;
  return { selection: readSelection, restartRequired, select: writeSelection };
}

/** 테스트가 설치 상태를 되돌릴 때만 쓴다. */
export function resetAppDisplayLanguageForTest(): void {
  installedLanguage = null;
  installDisplayLanguage('ko');
}
