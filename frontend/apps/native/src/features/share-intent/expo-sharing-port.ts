import { ANDROID_SHARE_SETUP_PRACTICE_TEXT } from '../../../modules/pinpop-android-share-setup/practice-text';
import { clearSharedPayloads, getSharedPayloads } from 'expo-sharing';

import {
  normalizeSharedPayloads,
  type ExpoRawSharedPayload,
  type ShareIntakeResult,
} from './share-intake';

export interface ExpoSharingPort {
  clearSharedPayloads(): void;
  getSharedPayloads(): readonly ExpoRawSharedPayload[];
}

export const expoSharingPort: ExpoSharingPort = {
  clearSharedPayloads,
  getSharedPayloads,
};

export function consumeSharedPayloads(port: ExpoSharingPort): ShareIntakeResult {
  let result: ShareIntakeResult;

  try {
    result = normalizeSharedPayloads(port.getSharedPayloads());
  } catch {
    result = {
      kind: 'REJECTED',
      reason: 'READ_FAILED',
    };
  }

  try {
    port.clearSharedPayloads();
  } catch {
    return {
      kind: 'REJECTED',
      reason: 'CLEAR_FAILED',
    };
  }

  return result;
}


export function discardAndroidShareSetupPractice(port: ExpoSharingPort): boolean {
  let payloads: readonly ExpoRawSharedPayload[];
  try {
    payloads = port.getSharedPayloads();
  } catch {
    return false;
  }
  const [payload] = payloads;
  if (
    payloads.length !== 1 ||
    (payload?.shareType !== undefined && payload.shareType !== 'text') ||
    (payload?.mimeType !== undefined && payload.mimeType !== 'text/plain') ||
    payload?.value !== ANDROID_SHARE_SETUP_PRACTICE_TEXT
  ) return false;

  try {
    port.clearSharedPayloads();
  } catch {
    // The known practice item must never enter the product flow, even if cleanup fails.
  }
  return true;
}
