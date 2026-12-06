import { requireNativeModule } from 'expo';

import { ANDROID_SHARE_SETUP_PRACTICE_TEXT } from './practice-text';

export function presentAndroidShareSetup(): Promise<void> {
  return requireNativeModule<{ present(text: string): Promise<void> }>(
    'PinPopAndroidShareSetup',
  ).present(ANDROID_SHARE_SETUP_PRACTICE_TEXT);
}
