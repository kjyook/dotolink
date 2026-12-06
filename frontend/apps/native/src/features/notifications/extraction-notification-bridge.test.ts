import { describe, expect, it } from 'vitest';

import { ExtractionNotificationBridge } from './extraction-notification-bridge';

const payload = {
  aps: {
    alert: { title: '도토링크', body: '추출이 완료되었어요. 장소를 선택해 주세요!' },
    sound: 'default',
  },
  schemaVersion: 'native-extraction-notification.v1',
  type: 'EXTRACTION_READY',
  resumeId: 'A'.repeat(43),
};

describe('ExtractionNotificationBridge', () => {
  it('accepts the strict opaque locator once without exposing a job identifier', () => {
    const bridge = new ExtractionNotificationBridge();
    expect(bridge.consume('notification-1', payload)).toEqual({
      resumeId: payload.resumeId,
      type: 'EXTRACTION_READY',
    });
    expect(bridge.consume('notification-1', payload)).toBeNull();
    expect(JSON.stringify(payload)).not.toContain('jobId');
  });

  it('does not consume malformed payloads or poison later valid delivery', () => {
    const bridge = new ExtractionNotificationBridge();
    expect(bridge.consume('notification-1', { ...payload, jobId: 'private' })).toBeNull();
    expect(bridge.consume('notification-1', payload)).not.toBeNull();
  });
});
