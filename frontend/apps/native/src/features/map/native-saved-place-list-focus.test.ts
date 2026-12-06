import { describe, expect, it, vi } from 'vitest';
import { buildSavedPlaceMapPreviewCollection } from '@pinpop/shared/saved-place-map-preview';
import {
  createNativeSavedPlaceListFocusAdapter,
  getNativeSavedPlaceListFocusContentInset,
  type NativeSavedPlaceListFocusIntent,
} from './native-saved-place-list-focus';

const id = '10000000-0000-4000-8000-000000000149';
const second = '10000000-0000-4000-8000-000000000150';
const listOnly = '10000000-0000-4000-8000-000000000151';
const item = (cardId: string, latitude = '37.566500000000000') => ({
  cardId,
  displayName: '테스트 장소',
  longitude: '126.978000000000000',
  latitude,
  libraryCategory: 'CAFE' as const,
  displayCategoryLabel: '카페',
  displayKeywords: [] as const,
});
const collection = buildSavedPlaceMapPreviewCollection([
  item(id),
  item(second),
  item(listOnly, '89.000000000000000'),
]);
const intent = (number = 1, cardId = id): NativeSavedPlaceListFocusIntent => ({
  id: number,
  cardId,
  principalEpoch: 7,
  traversalGeneration: 2,
});
function setup(initialIntentId = 0) {
  const camera = { flyTo: vi.fn(), setStop: vi.fn(async () => undefined) };
  const isCurrent = vi.fn(() => true);
  const adapter = createNativeSavedPlaceListFocusAdapter(initialIntentId);
  const input = {
    presentation: { intent: intent(), summaryHeight: 347 as number | null, isCurrent },
    collection,
    camera,
    viewport: { width: 390, height: 652 },
    active: true,
    ready: true,
    routePadding: null as { top: number; right: number; bottom: number; left: number } | null,
    routeCameraOwnsInset: false,
    currentZoom: 12,
    minimumZoom: 15,
    reduceMotion: false,
  };
  return { adapter, input, camera, isCurrent };
}
describe('Native list-origin saved-place camera adapter', () => {
  it('uses the validated point once, visible pin zoom and actual measured summary', () => {
    const { adapter, input, camera } = setup();
    expect(getNativeSavedPlaceListFocusContentInset(input)).toEqual({
      top: 16,
      right: 16,
      bottom: 363,
      left: 16,
    });
    adapter.update(input);
    adapter.update({ ...input, viewport: { width: 320, height: 652 }, reduceMotion: true });
    expect(camera.flyTo).toHaveBeenCalledExactlyOnceWith({
      center: [126.978, 37.5665],
      zoom: 15,
      padding: { top: 0, right: 0, bottom: 0, left: 0 },
      duration: 850,
    });
  });
  it('preserves an already closer zoom and uses duration zero with reduced motion', () => {
    const { adapter, input, camera } = setup();
    adapter.update({ ...input, currentZoom: 18.4, reduceMotion: true });
    expect(camera.flyTo.mock.calls[0]![0]).toMatchObject({ zoom: 18.4, duration: 0 });
  });
  it('prepares the inset but waits for native presentation completion before a single library flight', () => {
    const { adapter, input, camera } = setup();
    const pending = { ...input, presentation: { ...input.presentation, presentationReady: false } };
    expect(getNativeSavedPlaceListFocusContentInset(pending)).not.toBeNull();
    adapter.update(pending);
    adapter.update(pending);
    expect(camera.flyTo).not.toHaveBeenCalled();
    adapter.update({
      ...pending,
      presentation: { ...pending.presentation, presentationReady: true },
    });
    expect(camera.flyTo).toHaveBeenCalledExactlyOnceWith({
      center: [126.978, 37.5665],
      zoom: 15,
      padding: { top: 0, right: 0, bottom: 0, left: 0 },
      duration: 850,
    });
    adapter.update(input);
    expect(camera.flyTo).toHaveBeenCalledOnce();
  });
  it('waits for both actual viewport and current summary measurement', () => {
    const { adapter, input, camera } = setup();
    adapter.update({ ...input, presentation: { ...input.presentation, summaryHeight: null } });
    adapter.update({ ...input, viewport: { width: 0, height: 0 } });
    expect(camera.flyTo).not.toHaveBeenCalled();
    adapter.update(input);
    expect(camera.flyTo).toHaveBeenCalledOnce();
  });
  it('waits for the live camera without creating a replacement coordinate', () => {
    const { adapter, input, camera } = setup();
    adapter.update({ ...input, camera: null });
    expect(camera.flyTo).not.toHaveBeenCalled();
    adapter.update(input);
    expect(camera.flyTo).toHaveBeenCalledOnce();
  });
  it('waits for provider readiness and clears padding when the map becomes concealed', () => {
    const { adapter, input, camera } = setup();
    adapter.update({ ...input, ready: false });
    expect(camera.flyTo).not.toHaveBeenCalled();
    adapter.update(input);
    adapter.update({ ...input, ready: false, presentation: undefined });
    expect(camera.flyTo).toHaveBeenCalledOnce();
    expect(camera.setStop).not.toHaveBeenCalled();
  });
  it('does not move into an entirely covered or nonfinite viewport', () => {
    const { adapter, input, camera } = setup();
    for (const height of [NaN, 0, 347, 379])
      adapter.update({ ...input, viewport: { width: 390, height } });
    expect(camera.flyTo).not.toHaveBeenCalled();
  });
  it.each([listOnly, 'unknown'])(
    'never focuses list-only/missing %s or creates a pin',
    (cardId) => {
      const { adapter, input, camera } = setup();
      adapter.update({
        ...input,
        presentation: { ...input.presentation, intent: intent(1, cardId) },
      });
      expect(camera.flyTo).not.toHaveBeenCalled();
      expect(collection.geoJson.features.map((point) => point.properties.cardId)).toEqual([
        id,
        second,
      ]);
    },
  );
  it('consumes the old value on renderer remount and accepts only the next explicit intent', () => {
    const { adapter, input, camera } = setup(1);
    adapter.update(input);
    expect(camera.flyTo).not.toHaveBeenCalled();
    adapter.update({ ...input, presentation: { ...input.presentation, intent: intent(2) } });
    expect(camera.flyTo).toHaveBeenCalledOnce();
  });
  it('replaces delayed selection without replaying the older measurement', () => {
    const { adapter, input, camera } = setup();
    adapter.update({ ...input, presentation: { ...input.presentation, summaryHeight: null } });
    adapter.update({
      ...input,
      presentation: { ...input.presentation, intent: intent(2, second) },
    });
    adapter.update(input);
    expect(camera.flyTo).toHaveBeenCalledOnce();
  });
  it.each(['foreground', 'principal', 'traversal', 'selection'] as const)(
    'cancels pending intent on %s and cannot resume it',
    (reason) => {
      const { adapter, input, camera, isCurrent } = setup();
      adapter.update({ ...input, presentation: { ...input.presentation, summaryHeight: null } });
      if (reason === 'foreground') adapter.update({ ...input, active: false });
      else {
        isCurrent.mockReturnValue(false);
        adapter.update(input);
        isCurrent.mockReturnValue(true);
      }
      adapter.update(input);
      expect(camera.flyTo).not.toHaveBeenCalled();
    },
  );
  it.each([2, 3])(
    'rechecks live authority at guard %s before the coordinate-bearing command',
    (guard) => {
      const { adapter, input, camera, isCurrent } = setup();
      for (let current = 1; current < guard; current++) isCurrent.mockReturnValueOnce(true);
      isCurrent.mockReturnValueOnce(false);
      adapter.update(input);
      expect(camera.flyTo).not.toHaveBeenCalled();
    },
  );
  it('clears the declarative list inset on close without any camera cleanup command', () => {
    const { adapter, input, camera } = setup();
    adapter.update(input);
    const closed = { ...input, presentation: undefined };
    expect(getNativeSavedPlaceListFocusContentInset(closed)).toBeNull();
    adapter.update(closed);
    adapter.update(closed);
    expect(camera.flyTo).toHaveBeenCalledOnce();
    expect(camera.setStop).not.toHaveBeenCalled();
  });
  it('allows READY same-card focus, accounts for the route panel and restores route inset without another stop', () => {
    const { adapter, input, camera } = setup();
    const routePadding = { top: 80, right: 44, bottom: 350, left: 44 };
    const withRoute = { ...input, routePadding, routeCameraOwnsInset: true };
    expect(getNativeSavedPlaceListFocusContentInset(withRoute)).toEqual({
      top: 80,
      right: 44,
      bottom: 363,
      left: 44,
    });
    adapter.update(withRoute);
    expect(camera.flyTo.mock.calls[0]![0]).toMatchObject({
      padding: { top: 80, right: 44, bottom: 363, left: 44 },
    });
    const closed = { ...withRoute, presentation: undefined };
    expect(getNativeSavedPlaceListFocusContentInset(closed) ?? closed.routePadding).toEqual(
      routePadding,
    );
    adapter.update(closed);
    expect(camera.flyTo).toHaveBeenCalledOnce();
    expect(camera.setStop).not.toHaveBeenCalled();
  });
  it('applies the measured sheet inset while a route is pending without READY route padding', () => {
    const { adapter, input, camera } = setup();
    const onCameraMoved = vi.fn();
    adapter.update({ ...input, routeCameraOwnsInset: true, onCameraMoved });
    expect(camera.flyTo).toHaveBeenCalledExactlyOnceWith({
      center: [126.978, 37.5665],
      zoom: 15,
      padding: { top: 16, right: 16, bottom: 363, left: 16 },
      duration: 850,
    });
    expect(onCameraMoved).toHaveBeenCalledOnce();
  });
  it('close cancels a delayed intent and unmount prohibits all subsequent commands', () => {
    const { adapter, input, camera } = setup();
    adapter.update({ ...input, presentation: { ...input.presentation, summaryHeight: null } });
    adapter.update({ ...input, presentation: undefined });
    adapter.update(input);
    adapter.dispose();
    adapter.update({ ...input, presentation: { ...input.presentation, intent: intent(2) } });
    expect(camera.flyTo).not.toHaveBeenCalled();
    expect(camera.setStop).not.toHaveBeenCalled();
  });
});
