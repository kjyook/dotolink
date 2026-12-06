export type NotificationEducationPresentationState =
  | 'unresolved' | 'waiting' | 'presenting' | 'dismissing' | 'idle' | 'not-applicable';
export interface NotificationEducationPresentationEvent {
  readonly owner: number;
  readonly state: NotificationEducationPresentationState;
}
