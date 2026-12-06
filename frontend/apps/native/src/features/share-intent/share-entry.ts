import type { ShareIntakeResult } from './share-intake';
import type {
  ColdInitialCapture,
  ShareOutcomeLease,
  SharePreviewController,
} from './share-preview-controller';

export interface ShareLinkEvent {
  readonly url: string;
}

export interface ShareLinkSubscription {
  remove(): void;
}

export interface ShareLinkSource {
  addEventListener(event: 'url', listener: (event: ShareLinkEvent) => void): ShareLinkSubscription;
  getInitialURL(): Promise<string | null>;
}

export interface ShareEntryRuntime {
  stop(): void;
}

export function isExpoSharingEntry(entry: string | null | undefined): entry is string {
  if (entry == null) {
    return false;
  }

  try {
    return new URL(entry).hostname === 'expo-sharing';
  } catch {
    return false;
  }
}

export function isShareIntentEnabled(value: string | undefined): boolean {
  return value === '1';
}

async function consumeAndPublish(
  controller: SharePreviewController,
  lease: ShareOutcomeLease | null,
  consume: () => ShareIntakeResult | Promise<ShareIntakeResult>,
): Promise<void> {
  if (lease === null) {
    return;
  }
  const outcome = await consume();
  controller.publishOutcome(lease, outcome);
}

export function startShareEntryRuntime({
  consume,
  controller,
  discardPractice,
  enabled,
  linkSource,
}: Readonly<{
  consume: () => ShareIntakeResult | Promise<ShareIntakeResult>;
  controller: SharePreviewController;
  discardPractice?: () => boolean;
  enabled: boolean;
  linkSource: ShareLinkSource;
}>): ShareEntryRuntime {
  if (!enabled) {
    return {
      stop() {},
    };
  }

  let stopped = false;
  const coldCapture: ColdInitialCapture = controller.captureColdInitial();

  const subscription = linkSource.addEventListener('url', ({ url }) => {
    if (stopped || !isExpoSharingEntry(url)) {
      return;
    }
    if (discardPractice?.()) return;
    void consumeAndPublish(controller, controller.beginMatchingWarm(), consume);
  });

  void linkSource
    .getInitialURL()
    .then((entry) => {
      if (stopped || !controller.isColdInitialEligible(coldCapture) || !isExpoSharingEntry(entry)) {
        return;
      }
      if (discardPractice?.()) return;
      return consumeAndPublish(controller, controller.beginMatchingCold(coldCapture), consume);
    })
    .catch(() => {});

  return {
    stop() {
      if (stopped) {
        return;
      }
      stopped = true;
      subscription.remove();
      controller.dispose();
    },
  };
}
