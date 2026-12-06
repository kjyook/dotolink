import { requireNativeView, requireOptionalNativeModule } from 'expo';
import type { ComponentType } from 'react';
import type { ViewProps } from 'react-native';

export type CandidateMapViewProps = ViewProps & {
  renderCommand: string;
  fitRequest: number;
  onMapEvent: (event: { nativeEvent: { data: string } }) => void;
};
let nativeView: ComponentType<CandidateMapViewProps> | undefined;
/** Missing modules in an older installed build must leave list selection usable. */
export function getCandidateMapView(): ComponentType<CandidateMapViewProps> | null {
  try {
    const module = requireOptionalNativeModule<{ configured: boolean }>('PinPopNaverMap');
    if (!module?.configured) return null;
    return (nativeView ??= requireNativeView<CandidateMapViewProps>('PinPopNaverMap'));
  } catch {
    return null;
  }
}
