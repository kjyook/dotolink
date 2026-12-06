/** App root supplies install-scoped admission; no preference or account data crosses this port. */
export interface NativeLocationUsageGate {
  readonly getAvailability?: () => 'on' | 'off' | 'unknown';
  readonly isEnabled: () => boolean;
  readonly subscribe: (listener: () => void) => () => void;
}
