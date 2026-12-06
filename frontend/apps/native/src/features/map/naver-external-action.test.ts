import {describe, it, expect, vi} from 'vitest';
import {openNativeNaverMap} from './naver-external-action';
const name = '헤이트 커피', address = '대구 중구 교동 82-8';
const action = {provider: 'NAVER' as const, mode: 'SEARCH' as const, provenance: 'NAME_ADDRESS' as const, url: 'https://map.naver.com/p/search/' + encodeURIComponent(name + ' ' + address)};
describe('Native Naver external action', () => {
  it('uses city/district before the name for both the installed app and HTTPS fallback', async () => {
    const open = vi.fn().mockRejectedValueOnce(new Error('dispatch failed')).mockResolvedValue(undefined);
    await openNativeNaverMap({action, name, address, applicationId: 'com.sm17.dotolink', isCurrent: () => true, canOpen: async () => true, open});
    expect(open.mock.calls.map(row => row[0])).toEqual([`nmap://search?query=${encodeURIComponent('대구 중구 '+name)}&appname=com.sm17.dotolink`, 'https://map.naver.com/p/search/'+encodeURIComponent('대구 중구 '+name)]);
  });
  it.each([
    ['총총', '대구광역시 중구 경상감영길 190 2층', '대구 중구 총총'],
    ['총총', '대구 중구 교동 82-8 2층', '대구 중구 총총'],
    ['카페', '서울특별시 성동구 성수동2가 123 1층', '서울 성동구 카페'],
    ['카페', '경기도 성남시 분당구 불정로 6 2층', '경기도 성남시 분당구 카페'],
    ['식당', '충청북도 청주시 상당구 상당로 1', '충청북도 청주시 상당구 식당'],
    ['카페', '세종특별자치시 한누리대로 1', '세종 카페'],
    ['카페', '부산광역시 기장군 기장읍 123', '부산 기장군 카페'],
    ['카페', '제주특별자치도 제주시 애월읍 123', '제주특별자치도 제주시 카페'],
    ['카페', '중구 교동 82-8', '중구 카페'],
    ['카페', '교동 82-8', '카페'],
    ['카페', '', '카페'],
    ['  총총 + 커피  ', ' 대구광역시\u00a0중구\n경상감영길 190 2층 ', '대구 중구 총총 + 커피'],
  ])('keeps only observed administrative levels (%s, %s)', async (placeName, placeAddress, query) => {
    const open = vi.fn().mockResolvedValue(undefined);
    await openNativeNaverMap({action, name: placeName, address: placeAddress, applicationId: null, isCurrent: () => true, canOpen: vi.fn(), open});
    expect(open).toHaveBeenCalledExactlyOnceWith('https://map.naver.com/p/search/'+encodeURIComponent(query));
  });
  it('uses the regional search in the installed app without opening a second link', async () => {
    const open = vi.fn().mockResolvedValue(undefined);
    await openNativeNaverMap({action, name: '총총', address: '대구광역시 중구 경상감영길 190 2층', applicationId: 'com.sm17.pinpop.dev2', isCurrent: () => true, canOpen: async () => true, open});
    expect(open).toHaveBeenCalledExactlyOnceWith('nmap://search?query='+encodeURIComponent('대구 중구 총총')+'&appname=com.sm17.pinpop.dev2');
  });
  it('uses the same web query when Naver Maps is absent or the application ID is invalid', async () => {
    for (const applicationId of ['com.sm17.pinpop.dev2', 'invalid']) {
      const open = vi.fn().mockResolvedValue(undefined);
      await openNativeNaverMap({action, name, address, applicationId, isCurrent: () => true, canOpen: async () => false, open});
      expect(open).toHaveBeenCalledExactlyOnceWith('https://map.naver.com/p/search/'+encodeURIComponent('대구 중구 '+name));
    }
  });
  it('preserves an observed exact listing link', async () => {
    const open = vi.fn().mockResolvedValue(undefined), canOpen = vi.fn();
    const exact = {provider: 'NAVER' as const, mode: 'EXACT_PLACE' as const, provenance: 'SERP_ADDRESS_BLOCK' as const, url: 'https://map.naver.com/p/entry/place/123'};
    await openNativeNaverMap({action: exact, name, address, applicationId: 'com.sm17.pinpop.dev2', isCurrent: () => true, canOpen, open});
    expect(open).toHaveBeenCalledExactlyOnceWith(exact.url); expect(canOpen).not.toHaveBeenCalled();
  });
  it('blocks dispatch and HTTPS fallback after owner or foreground changes during installation lookup', async () => {
    const open = vi.fn(); let current = true;
    await openNativeNaverMap({action, name, address, applicationId: 'com.sm17.dotolink', isCurrent: () => current, canOpen: async () => {current = false; return false;}, open});
    expect(open).not.toHaveBeenCalled();
  });
  it('preserves coordinate axes and rejects arbitrary provider URLs', async () => {
    const open = vi.fn();
    await openNativeNaverMap({action: {provider: 'NAVER', mode: 'COORDINATE', provenance: 'NAVER_POI', url: 'https://map.naver.com/p?c=128.6,35.87'}, name, address, applicationId: 'com.sm17.dotolink', isCurrent: () => true, canOpen: async () => true, open});
    expect(open.mock.calls[0]?.[0]).toContain('lat=35.87&lng=128.6');
    await expect(openNativeNaverMap({action: {...action, url: 'https://evil.test/'}, name, address, applicationId: null, isCurrent: () => true, canOpen: vi.fn(), open})).rejects.toThrow();
    expect(open).toHaveBeenCalledTimes(1);
  });
});
