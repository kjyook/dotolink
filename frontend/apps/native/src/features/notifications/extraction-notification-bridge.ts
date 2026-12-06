import {
  parseHybridNativeExtractionPushPayload,
} from '@pinpop/shared/extraction-job';

type NativeExtractionPushPayload = ReturnType<typeof parseHybridNativeExtractionPushPayload>;

export interface ExtractionNotificationIntent {
  readonly resumeId: string;
  readonly type: NativeExtractionPushPayload['type'];
}

/** Memory-only initial/warm response dedup. Locator values are never persisted or logged. */
export class ExtractionNotificationBridge {
  private readonly consumed = new Set<string>();

  consume(identifier: string, payload: unknown): ExtractionNotificationIntent | null {
    if (this.consumed.has(identifier)) return null;
    let parsed: NativeExtractionPushPayload;
    try {
      parsed = parseHybridNativeExtractionPushPayload(payload);
    } catch {
      return null;
    }
    this.consumed.add(identifier);
    if (this.consumed.size > 32) this.consumed.delete(this.consumed.values().next().value!);
    return { resumeId: parsed.resumeId, type: parsed.type };
  }

  clear(): void {
    this.consumed.clear();
  }
}
