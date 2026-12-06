export interface SquirrelPose {
  readonly breath: number;
  readonly drowsy: number;
  readonly closed: number;
  readonly tailX: number;
  readonly tailY: number;
}

export const STILL_SQUIRREL_POSE: SquirrelPose = {
  breath: 0,
  drowsy: 0,
  closed: 0,
  tailX: 0,
  tailY: 0,
};

function smooth(value: number) {
  'worklet';
  const x = Math.max(0, Math.min(1, value));
  return x * x * (3 - 2 * x);
}

export function squirrelMotionPhase(seconds: number): 'idle' | 'breath' | 'drowsy' {
  'worklet';
  const t = Math.max(0, seconds) % 36;
  return t >= 30 ? 'drowsy' : t >= 12 && t < 15.8 ? 'breath' : 'idle';
}

/** A bounded local routine. Background time is never fed into this clock. */
export function squirrelPoseAt(seconds: number, tailSeconds = seconds, blinkSeconds = seconds): SquirrelPose {
  'worklet';
  const t = Math.max(0, seconds) % 36;
  const phase = squirrelMotionPhase(t);
  let breath = 0,
    drowsy = 0,
    closed = 0;
  const blink = (Math.max(0, blinkSeconds) % 5) - 3.8;
  if (blink >= 0 && blink < 0.24) {
    closed =
      blink < 0.075 ? smooth(blink / 0.075) : blink < 0.12 ? 1 : 1 - smooth((blink - 0.12) / 0.12);
  }
  if (phase === 'breath') breath = (1 - Math.cos(((t - 12) * 2 * Math.PI) / 3.8)) / 2;
  if (phase === 'drowsy') {
    const elapsed = t - 30;
    drowsy = smooth(elapsed / 1.4) * (1 - smooth((elapsed - 4.8) / 1.2));
    closed = Math.max(closed, smooth(elapsed / 1.7) * (1 - smooth((elapsed - 4.8) / 1.2)));
    breath = ((1 - Math.cos((elapsed * 2 * Math.PI) / 3.8)) / 2) * drowsy;
  }
  // Ease before sleep and after waking; sleep itself stays below 20%.
  const strength =
    phase === 'drowsy'
      ? 0.17
      : t < 0.4
        ? 0.17 + 0.83 * smooth(t / 0.4)
        : 1 - 0.83 * smooth((t - 29.6) / 0.4);
  const angle = (Math.max(0, tailSeconds) * 2 * Math.PI) / 4.8;
  return {
    breath,
    drowsy,
    closed,
    tailX: (11 * Math.sin(angle) + 2 * Math.sin(angle * 2)) * strength,
    tailY: 2.3 * Math.sin(angle) * strength,
  };
}

export function blendSquirrelPose(
  from: SquirrelPose,
  to: SquirrelPose,
  remaining: number,
): SquirrelPose {
  'worklet';
  const r = Math.max(0, Math.min(1, remaining));
  return {
    breath: from.breath * r + to.breath * (1 - r),
    drowsy: from.drowsy * r + to.drowsy * (1 - r),
    closed: from.closed * r + to.closed * (1 - r),
    tailX: from.tailX * r + to.tailX * (1 - r),
    tailY: from.tailY * r + to.tailY * (1 - r),
  };
}
