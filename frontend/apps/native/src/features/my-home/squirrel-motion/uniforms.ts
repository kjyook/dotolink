import type { squirrelGeometry } from './geometry';
import type { SquirrelPose } from './pose';
import { STILL_SQUIRREL_TICKLE } from './tickle';

export function squirrelUniforms(
  geometry: ReturnType<typeof squirrelGeometry>,
  pose: SquirrelPose,
  width: number,
  height: number,
  tickle = STILL_SQUIRREL_TICKLE,
) {
  'worklet';
  const ambient = 1 - tickle.eyes;
  return {
    canvas: [width, height],
    leftEye: [...geometry.leftEye],
    rightEye: [...geometry.rightEye],
    creamSample: [...geometry.cream],
    pivot: [...geometry.pivot],
    headBottom: geometry.headBottom,
    tail: geometry.tail.map((point) => [...point]),
    tailLast: [...geometry.tail[geometry.tailCount - 1]!],
    tailCount: geometry.tailCount,
    pose: [
      pose.breath * ambient,
      pose.drowsy * ambient,
      Math.max(pose.closed * ambient, tickle.eyes),
      tickle.eyes,
    ],
    tailOffset: [pose.tailX * ambient + tickle.tail, pose.tailY * ambient],
    reaction: [tickle.head, tickle.tuck, tickle.shoulder],
  };
}
