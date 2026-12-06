/**
 * Guarded `expo-haptics`: an older native binary without the module (new JS over an old build)
 * and any runtime failure are silent no-ops.
 */
type Haptics = typeof import('expo-haptics');

let module: Haptics | null | undefined;
function load(): Haptics | null {
  if (module !== undefined) return module;
  try {
    const { requireOptionalNativeModule } = require('expo') as typeof import('expo');
    module = requireOptionalNativeModule('ExpoHaptics') ? (require('expo-haptics') as Haptics) : null;
  } catch {
    module = null;
  }
  return module;
}

export type HapticCue = 'pop' | 'win' | 'lose';

export function playHaptic(cue: HapticCue): void {
  const haptics = load();
  if (!haptics) return;
  const done =
    cue === 'pop'
      ? haptics.impactAsync(haptics.ImpactFeedbackStyle.Light)
      : haptics.notificationAsync(
          cue === 'win' ? haptics.NotificationFeedbackType.Success : haptics.NotificationFeedbackType.Warning,
        );
  void done?.catch(() => undefined);
}

/** Test seam. */
export function resetHapticsForTest(value?: Haptics | null): void {
  module = value;
}
