import { AppState } from 'react-native';
import { productAnalytics } from './installed';

const pause = () => {
  productAnalytics.setEligible(false);
  // The next mount must reconcile an interval whose AppState transitions were not observed.
  productAnalytics.setForeground(false);
};

/** Composed by the authenticated product's effect; this port owns no React state. */
export function mountProductAnalytics(eligible: boolean): () => void {
  if (!eligible || !productAnalytics.isConfigured()) {
    pause();
    return () => {};
  }
  productAnalytics.setForeground(AppState.currentState === 'active');
  productAnalytics.setEligible(true);
  const subscription = AppState.addEventListener('change', (state) => {
    productAnalytics.setForeground(state === 'active');
  });
  return () => {
    subscription.remove();
    pause();
  };
}
