import { Image } from 'expo-image';
import { useEffect, useMemo, useRef, useState } from 'react';
import { Animated, PanResponder, StyleSheet, type AccessibilityActionEvent } from 'react-native';

import {
  PET_LONG_PRESS_MS,
  PET_TAP_SLOP,
  clampPetPoint,
  pointFromRatio,
  ratioFromPoint,
  type PetPoint,
  type PetSafeRect,
} from '../model/pet-geometry';
import type { PetPosition } from '../model/pet-preferences';
import { PET_SPRITES, type PetPose } from './pet-assets';
import { PetBubble, PetBurstLayer, PetWorkingRing, type PetBurst } from './pet-flourish';
import {
  PET_DANGLE_MAX_DEG,
  PET_DANGLE_PER_VELOCITY,
  PET_DROP_SETTLE_Y,
  PET_GLIDE_MAX,
  PET_GLIDE_PER_VELOCITY,
  reactionTransform,
  runPetReaction,
  type PetReaction,
  type PetReactionKind,
} from './pet-motion';
import { PetCountBadge } from './pet-overlay-parts';

export type PetAvatarProps = Readonly<{
  size: number;
  badge?: number;
  rect: PetSafeRect;
  position: PetPosition | null;
  pose: PetPose;
  reducedMotion: boolean;
  /** One-shot body reaction; a new nonce replays it. */
  reaction?: PetReaction | null;
  bubble?: string | null;
  burst?: PetBurst | null;
  working?: boolean;
  /** Slide off to the right edge before hiding (prototype `hidePet`). */
  leaving?: boolean;
  onLeft?: () => void;
  onTap: () => void;
  onLiftChange: (lifted: boolean) => void;
  onDrop: (position: PetPosition) => void;
  onPointChange?: (point: PetPoint) => void;
  onAccessibilityMove?: (direction: 'left' | 'right') => void;
}>;

const clampDeg = (value: number) => Math.max(-PET_DANGLE_MAX_DEG, Math.min(PET_DANGLE_MAX_DEG, value));

/**
 * The floating squirrel (R2/R3) with the prototype's feel: a tap makes it hop, a 320ms press lifts it
 * and it dangles from the head while dragged, and a drop glides on with the throw before it lands.
 * While lifted it refuses responder termination so the map below cannot pan.
 */
export function PetAvatar({
  size,
  badge = 0,
  rect,
  position,
  pose,
  reducedMotion,
  reaction = null,
  bubble = null,
  burst = null,
  working = false,
  leaving = false,
  onLeft,
  onTap,
  onLiftChange,
  onDrop,
  onPointChange,
  onAccessibilityMove,
}: PetAvatarProps) {
  const resting = useMemo(() => clampPetPoint(pointFromRatio(position, rect), rect), [position, rect]);
  const [point] = useState(() => new Animated.ValueXY(resting));
  const [lift] = useState(() => new Animated.Value(0));
  const [swing] = useState(() => new Animated.Value(0));
  const [body] = useState(() => new Animated.Value(1));
  const [exit] = useState(() => new Animated.Value(0));
  const [bodyKind, setBodyKind] = useState<PetReactionKind | null>(null);
  const gesture = useRef({ lifted: false, moved: false, origin: resting, timer: null as ReturnType<typeof setTimeout> | null, last: resting, vx: 0 });
  const callbacks = useRef({ onTap, onLiftChange, onDrop, onPointChange, onLeft });
  callbacks.current = { onTap, onLiftChange, onDrop, onPointChange, onLeft };
  const rectRef = useRef(rect);
  rectRef.current = rect;

  useEffect(() => {
    // A drop already glides to the stored spot; only jump when the resting spot really changed.
    if (gesture.current.lifted) return;
    const last = gesture.current.last;
    const same = Math.abs(last.x - resting.x) < 1 && Math.abs(last.y - resting.y) < 1;
    if (!same) {
      gesture.current.last = resting;
      point.setValue(resting);
    }
    // Always report where the pet stands so the bar and cards anchor to it (also right after launch).
    callbacks.current.onPointChange?.(same ? last : resting);
  }, [point, resting]);

  const play = useRef((kind: PetReactionKind) => {
    if (reducedMotion) return;
    setBodyKind(kind);
    runPetReaction(body, kind).start();
  });
  play.current = (kind: PetReactionKind) => {
    if (reducedMotion) return;
    setBodyKind(kind);
    runPetReaction(body, kind).start();
  };

  const handled = useRef<number | null>(null);
  useEffect(() => {
    if (reaction === null || handled.current === reaction.nonce) return;
    handled.current = reaction.nonce;
    play.current(reaction.kind);
  }, [reaction]);

  useEffect(() => {
    if (!leaving) return;
    if (reducedMotion) { callbacks.current.onLeft?.(); return; }
    const animation = Animated.timing(exit, { toValue: 1, duration: 260, useNativeDriver: true });
    animation.start(({ finished }) => { if (finished) callbacks.current.onLeft?.(); });
    return () => animation.stop();
  }, [exit, leaving, reducedMotion]);

  const responder = useMemo(() => {
    const clearTimer = () => {
      if (gesture.current.timer !== null) clearTimeout(gesture.current.timer);
      gesture.current.timer = null;
    };
    const setLifted = (lifted: boolean) => {
      gesture.current.lifted = lifted;
      callbacks.current.onLiftChange(lifted);
      if (reducedMotion) lift.setValue(lifted ? 1 : 0);
      else Animated.spring(lift, { toValue: lifted ? 1 : 0, useNativeDriver: true, speed: 24, bounciness: 6 }).start();
      if (!lifted) {
        if (reducedMotion) swing.setValue(0);
        else Animated.spring(swing, { toValue: 0, useNativeDriver: true, friction: 4, tension: 120 }).start();
      }
    };
    const finish = (allowTap: boolean) => {
      clearTimer();
      const state = gesture.current;
      if (state.lifted) {
        setLifted(false);
        if (state.moved) {
          const glide = Math.max(-PET_GLIDE_MAX, Math.min(PET_GLIDE_MAX, state.vx * PET_GLIDE_PER_VELOCITY));
          const target = clampPetPoint({ x: state.last.x + glide, y: state.last.y + PET_DROP_SETTLE_Y }, rectRef.current);
          state.last = target;
          if (reducedMotion) point.setValue(target);
          else {
            Animated.spring(point, { toValue: target, useNativeDriver: true, speed: 14, bounciness: 9 }).start(({ finished }) => {
              // Native-driven: write the end point back so JS and native agree for the next gesture.
              if (finished && !gesture.current.lifted) point.setValue(target);
            });
          }
          callbacks.current.onPointChange?.(target);
          callbacks.current.onDrop(ratioFromPoint(target, rectRef.current));
        } else if (allowTap) {
          // A long press that never moved is still a tap (R2), with a little landing hop.
          callbacks.current.onTap();
        }
        play.current('land');
      } else if (!state.moved && allowTap) callbacks.current.onTap();
      state.moved = false;
      state.vx = 0;
    };
    return PanResponder.create({
      onStartShouldSetPanResponder: () => true,
      onMoveShouldSetPanResponder: () => true,
      onPanResponderTerminationRequest: () => !gesture.current.lifted,
      onPanResponderGrant: () => {
        const state = gesture.current;
        state.moved = false;
        state.vx = 0;
        state.origin = state.last;
        point.stopAnimation();
        clearTimer();
        state.timer = setTimeout(() => {
          state.timer = null;
          if (!state.moved) setLifted(true);
        }, PET_LONG_PRESS_MS);
      },
      onPanResponderMove: (_event, move) => {
        const state = gesture.current;
        const distance = Math.hypot(move.dx, move.dy);
        if (!state.lifted) {
          if (distance <= PET_TAP_SLOP) return;
          // Prototype: pulling the pet picks it up right away; a still press lifts after 320ms.
          clearTimer();
          setLifted(true);
        }
        if (distance > PET_TAP_SLOP) state.moved = true;
        const next = clampPetPoint({ x: state.origin.x + move.dx, y: state.origin.y + move.dy }, rectRef.current);
        state.last = next;
        state.vx = move.vx;
        point.setValue(next);
        callbacks.current.onPointChange?.(next);
        // Dangle: the body swings opposite to the pull and keeps swaying when the hand stops.
        if (!reducedMotion) {
          Animated.spring(swing, { toValue: clampDeg(-move.vx * PET_DANGLE_PER_VELOCITY), useNativeDriver: true, friction: 3.5, tension: 140 }).start();
        }
      },
      onPanResponderRelease: () => finish(true),
      onPanResponderTerminate: () => finish(false),
    });
  }, [lift, point, reducedMotion, swing]);

  useEffect(() => () => {
    if (gesture.current.timer !== null) clearTimeout(gesture.current.timer);
  }, []);

  const onAccessibilityAction = (event: AccessibilityActionEvent) => {
    if (event.nativeEvent.actionName === 'activate') onTap();
    else if (event.nativeEvent.actionName === 'moveLeft') onAccessibilityMove?.('left');
    else if (event.nativeEvent.actionName === 'moveRight') onAccessibilityMove?.('right');
  };

  const raised = lift.interpolate({ inputRange: [0, 1], outputRange: [0, -12] });
  const dangle = swing.interpolate({ inputRange: [-PET_DANGLE_MAX_DEG, PET_DANGLE_MAX_DEG], outputRange: [`${-PET_DANGLE_MAX_DEG}deg`, `${PET_DANGLE_MAX_DEG}deg`] });
  const shadowScale = lift.interpolate({ inputRange: [0, 1], outputRange: [1, 0.6] });
  const shadowDrop = lift.interpolate({ inputRange: [0, 1], outputRange: [0, 10] });
  const shadowOpacity = lift.interpolate({ inputRange: [0, 1], outputRange: [0.18, 0.1] });

  return (
    <Animated.View
      testID="pet-avatar"
      accessible
      accessibilityRole="button"
      accessibilityLabel="다람쥐 펫"
      accessibilityHint="두 번 탭하면 말 걸기, 알림, 더보기 버튼이 열려요."
      accessibilityActions={[
        { name: 'activate', label: '메뉴 열기' },
        { name: 'moveLeft', label: '왼쪽으로 이동' },
        { name: 'moveRight', label: '오른쪽으로 이동' },
      ]}
      onAccessibilityAction={onAccessibilityAction}
      style={[styles.root, {
        width: size,
        height: size,
        opacity: exit.interpolate({ inputRange: [0, 1], outputRange: [1, 0] }),
        transform: [...point.getTranslateTransform(), { translateX: exit.interpolate({ inputRange: [0, 1], outputRange: [0, size * 1.4] }) }],
      }]}
      {...responder.panHandlers}
    >
      <Animated.View
        pointerEvents="none"
        style={[styles.shadow, { width: size * 0.59, left: size * 0.2, opacity: shadowOpacity, transform: [{ translateY: shadowDrop }, { scaleX: shadowScale }] }]}
      />
      <PetWorkingRing active={working && !reducedMotion} />
      {/* Held: pivot near the head so the body hangs and sways (prototype `.lifted` origin 50% 14%). */}
      <Animated.View pointerEvents="none" style={{ width: size, height: size, transformOrigin: '50% 14%', transform: [{ translateY: raised }, { rotate: dangle }] }}>
        {/* Reactions squash from the feet (prototype `.body` origin 50% 92%). */}
        <Animated.View style={{ width: size, height: size, transformOrigin: '50% 92%', transform: reactionTransform(body, bodyKind) }}>
          <Image
            testID={`pet-sprite-${pose}`}
            source={PET_SPRITES[pose]}
            autoplay={!reducedMotion}
            contentFit="contain"
            accessible={false}
            style={{ width: size, height: size }}
          />
        </Animated.View>
      </Animated.View>
      <PetBurstLayer burst={reducedMotion ? null : burst} size={size} />
      <PetCountBadge count={badge} />
      <PetBubble text={bubble} size={size} reducedMotion={reducedMotion} />
    </Animated.View>
  );
}

const styles = StyleSheet.create({
  root: { position: 'absolute', left: 0, top: 0 },
  shadow: { position: 'absolute', bottom: -2, height: 10, borderRadius: 999, backgroundColor: '#4A3D30' },
});
