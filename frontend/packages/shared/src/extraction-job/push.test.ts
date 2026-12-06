import { describe, expect, it } from 'vitest';
import { parseNativeExtractionPushPayload } from './parse';

// Same literal wire contract asserted against ApnsHttp2Transport.payload in Backend.
const payload = (type = 'EXTRACTION_READY', title = '도토링크') => ({
  aps: { alert: { title, body: type === 'EXTRACTION_PROCESSING'
    ? '추출 진행 중이에요. 완료되면 알려드릴게요.' : type === 'EXTRACTION_FAILED' ? '정확한 장소를 찾지 못했어요. 직접 찾기로 장소를 찾아 저장해주세요.' : '추출이 완료되었어요. 장소를 선택해 주세요!' }, sound: 'default' },
  schemaVersion: 'native-extraction-notification.v1', type, resumeId: 'a'.repeat(43),
});
describe('strict branded extraction push', () => {
  it.each(['도토링크', 'PinPop'])('preserves supported title %s for all event hints', title => {
    for (const type of ['EXTRACTION_PROCESSING', 'EXTRACTION_READY', 'EXTRACTION_FAILED']) {
      const wire = payload(type, title);
      expect(parseNativeExtractionPushPayload(wire)).toEqual(wire);
    }
  });
  it.each([
    { ...payload(), jobId: 'private' },
    { ...payload(), resumeId: 'not-a-locator' },
    { ...payload(), type: 'READY' },
    { ...payload(), type: 'EXTRACTION_FAILED' },
    { ...payload('EXTRACTION_FAILED'), jobId: 'private' },
    { ...payload(), schemaVersion: 'v2' },
    payload('EXTRACTION_READY', 'Other'),
    { ...payload(), aps: { ...payload().aps, sound: 'custom' } },
    { ...payload(), aps: { ...payload().aps, badge: 1 } },
    { ...payload(), aps: { ...payload().aps, alert: { ...payload().aps.alert, subtitle: 'extra' } } },
    { ...payload(), aps: { ...payload().aps, alert: { ...payload().aps.alert, body: '추출 진행 중이에요. 완료되면 알려드릴게요.' } } },
  ])('rejects mismatched or expanded wire contracts %#', wire => {
    expect(() => parseNativeExtractionPushPayload(wire)).toThrow();
  });
});
