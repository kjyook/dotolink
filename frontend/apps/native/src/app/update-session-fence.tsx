import { useNativeAuth } from '../features/auth';
export interface UpdateSessionFence {
  current: () => string;
}
/** Read current runtime identity at receipt AND release; a policy never creates an auth owner. */
export function UpdateSessionFenceBinding({ binding }: { binding: UpdateSessionFence }) {
  const auth = useNativeAuth();
  binding.current = () =>
    JSON.stringify([
      auth.currentMyHomePrincipalEpoch?.() ?? auth.notificationPrincipalEpoch,
      auth.principalBindingEpoch,
      auth.placeProfile,
      auth.currentPlaceDataEpoch?.(),
      auth.currentPlaceInteractionEpoch?.(),
    ]);
  return null;
}
