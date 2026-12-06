import { describe, expect, it, vi } from 'vitest';
import type { ReactElement } from 'react';
const motion = vi.hoisted(() => ({}));
vi.mock('react-native', () => ({
  View: 'View', Image: 'Image', StyleSheet: { create: (value: unknown) => value },
  useWindowDimensions: () => ({ width: 390, height: 844 }),
}));
vi.mock('./loading-skeleton', () => ({ SkeletonBlock: 'SkeletonBlock', useSkeletonMotion: () => motion }));
import { ArchiveSkeleton } from '../../features/archive/archive-skeleton';
import { SavedPlaceCardDetailSkeleton } from '../../features/saved-place-card-detail/saved-place-card-detail-skeleton';
type Node = ReactElement<Record<string, any>>;
function elements(value: unknown): Node[] {
  if (Array.isArray(value)) return value.flatMap(elements);
  if (!value || typeof value !== 'object' || !('props' in value)) return [];
  const node = value as Node;
  return [node, ...elements(node.props.children)];
}
describe('page-loading image frames', () => {
  it('highlights every archive image frame using the same motion as its text', () => {
    const tree = elements(ArchiveSkeleton({}));
    expect(tree.filter(n => n.type === 'Image')).toHaveLength(0);
    const photos = tree.filter(n => n.type === 'SkeletonBlock' && n.props.width === 173);
    expect(photos).toHaveLength(8);
    for (const photo of photos) expect(photo.props).toMatchObject({ height: 184, radius: 0, progress: motion });
  });
  it('highlights the complete detail hero frame without an acorn asset', () => {
    const tree = elements(SavedPlaceCardDetailSkeleton({ reduceMotion: false }));
    expect(tree.filter(n => n.type === 'Image')).toHaveLength(0);
    expect(tree.find(n => n.type === 'SkeletonBlock' && n.props.width === '100%')?.props)
      .toMatchObject({ height: 266, radius: 0, offsetX: 0, progress: motion });
  });
});
