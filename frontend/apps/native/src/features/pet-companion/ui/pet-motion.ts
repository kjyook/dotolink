import { Animated, Easing } from 'react-native';

/**
 * Body reactions from the approved prototype (`pinpop-pet.html`): every one is a short keyframe run on
 * a single 0→1 driver, interpolated into scale/translate/rotate on the native thread.
 */
export type PetReactionKind = 'hop' | 'tickle' | 'land';
export type PetReaction = Readonly<{ kind: PetReactionKind; nonce: number }>;

type Track = Readonly<{ input: number[]; output: number[] }>;
type ReactionSpec = Readonly<{
  duration: number;
  /** Resolved lazily so importing this module never touches `Easing`. */
  easing: () => (value: number) => number;
  scaleX: Track;
  scaleY: Track;
  translateY: Track;
  rotate: Track;
}>;

const still = (input: number[], value: number): Track => ({ input, output: input.map(() => value) });

export const PET_REACTIONS: Readonly<Record<PetReactionKind, ReactionSpec>> = {
  // 쓰다듬기(탭): 눌렸다가 통 튀어 오르고 내려앉는다.
  hop: {
    duration: 620,
    easing: () => Easing.bezier(0.3, 1.4, 0.4, 1),
    scaleX: { input: [0, 0.22, 0.52, 0.76, 1], output: [1, 1.16, 0.92, 1.1, 1] },
    scaleY: { input: [0, 0.22, 0.52, 0.76, 1], output: [1, 0.86, 1.14, 0.92, 1] },
    translateY: { input: [0, 0.22, 0.52, 0.76, 1], output: [0, 3, -16, 1, 0] },
    rotate: still([0, 1], 0),
  },
  // 세 번 연달아 탭: 간지럼에 몸을 좌우로 비튼다.
  tickle: {
    duration: 500,
    easing: () => Easing.inOut(Easing.ease),
    scaleX: { input: [0, 0.15, 0.35, 0.55, 0.78, 1], output: [1, 1.05, 1.05, 1.04, 1.02, 1] },
    scaleY: { input: [0, 0.15, 0.35, 0.55, 0.78, 1], output: [1, 1.05, 1.05, 1.04, 1.02, 1] },
    translateY: still([0, 1], 0),
    rotate: { input: [0, 0.15, 0.35, 0.55, 0.78, 1], output: [0, -9, 8, -7, 5, 0] },
  },
  // 착지: 길쭉하게 떨어져 납작하게 눌렸다가 돌아온다.
  land: {
    duration: 440,
    easing: () => Easing.bezier(0.3, 1.5, 0.5, 1),
    scaleX: { input: [0, 0.45, 0.7, 1], output: [0.84, 1.22, 0.95, 1] },
    scaleY: { input: [0, 0.45, 0.7, 1], output: [1.2, 0.78, 1.05, 1] },
    translateY: { input: [0, 0.45, 0.7, 1], output: [-8, 2, 0, 0] },
    rotate: still([0, 1], 0),
  },
};

/** Drop glide (prototype `endDrag`): the pet keeps sliding a little in the throw direction. */
export const PET_GLIDE_MAX = 40;
export const PET_GLIDE_PER_VELOCITY = 48;
export const PET_DROP_SETTLE_Y = 14;
/** Dangle while held: horizontal speed (pt/ms) → tilt degrees, pivoting near the head. */
export const PET_DANGLE_PER_VELOCITY = 19;
export const PET_DANGLE_MAX_DEG = 16;

export function runPetReaction(driver: Animated.Value, kind: PetReactionKind): Animated.CompositeAnimation {
  driver.setValue(0);
  const spec = PET_REACTIONS[kind];
  return Animated.timing(driver, { toValue: 1, duration: spec.duration, easing: spec.easing(), useNativeDriver: true });
}

export function reactionTransform(driver: Animated.Value, kind: PetReactionKind | null) {
  if (kind === null) return [];
  const spec = PET_REACTIONS[kind];
  const track = (value: Track) => driver.interpolate({ inputRange: value.input, outputRange: value.output });
  return [
    { translateY: track(spec.translateY) },
    { rotate: driver.interpolate({ inputRange: spec.rotate.input, outputRange: spec.rotate.output.map((deg) => `${deg}deg`) }) },
    { scaleX: track(spec.scaleX) },
    { scaleY: track(spec.scaleY) },
  ];
}
