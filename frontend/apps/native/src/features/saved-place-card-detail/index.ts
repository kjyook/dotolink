import { createElement } from 'react';

import type { SavedPlaceCardDetailFeatureProps } from './saved-place-card-detail-feature';

export type { SavedPlaceCardDetailFeatureProps } from './saved-place-card-detail-feature';

export function SavedPlaceCardDetailFeature(props: SavedPlaceCardDetailFeatureProps) {
  const Feature = (
    require('./saved-place-card-detail-feature') as typeof import('./saved-place-card-detail-feature')
  ).SavedPlaceCardDetailFeature;
  return createElement(Feature, props);
}
export {
  NativeSavedPlaceCardDetailController,
  type NativeSavedPlaceCardDetailRuntimePort,
} from './saved-place-card-detail-controller';
export { SavedPlaceMapDetailPreview } from './saved-place-map-detail-preview';

export { NativeVisitRecordSession } from './visit-record-controller';

export { NativeLocationVisitSession } from './location-visit-controller';

export { SavedPlacePinSummary } from './visit-stamp';

/** 영어 표시 사전. 표시 언어가 영어일 때만 app root가 불러온다. */
export function loadEnglishCopy() {
  return (require('./copy.en') as typeof import('./copy.en')).englishCopy;
}
