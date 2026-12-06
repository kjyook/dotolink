import {beforeEach, it, expect, vi} from 'vitest';
const bridge = vi.hoisted(() => ({module: null as null | {configured: boolean}, requireView: vi.fn(() => 'NaverView'), requireModule: vi.fn()}));
vi.mock('expo', () => ({requireOptionalNativeModule: bridge.requireModule, requireNativeView: bridge.requireView}));
beforeEach(() => {vi.resetModules(); bridge.requireView.mockReset().mockReturnValue('NaverView'); bridge.requireModule.mockReset();});
it.each([null, {configured: false}])('leaves the list usable without module/key (%j)', async module => {
  bridge.requireModule.mockReturnValue(module); const {getCandidateMapView} = await import('pinpop-naver-map');
  expect(getCandidateMapView()).toBeNull(); expect(bridge.requireView).not.toHaveBeenCalled();
});
it('caches the configured optional native view without exposing metadata to JS', async () => {
  bridge.requireModule.mockReturnValue({configured: true}); const {getCandidateMapView} = await import('pinpop-naver-map');
  expect(getCandidateMapView()).toBe('NaverView'); expect(getCandidateMapView()).toBe('NaverView'); expect(bridge.requireView).toHaveBeenCalledExactlyOnceWith('PinPopNaverMap');
});
it('contains optional module/view loader failures', async () => {
  bridge.requireModule.mockImplementationOnce(() => {throw new Error('missing native build');}); const {getCandidateMapView} = await import('pinpop-naver-map');
  expect(getCandidateMapView()).toBeNull(); bridge.requireModule.mockReturnValue({configured: true}); bridge.requireView.mockImplementationOnce(() => {throw new Error('missing view');}); expect(getCandidateMapView()).toBeNull();
});
