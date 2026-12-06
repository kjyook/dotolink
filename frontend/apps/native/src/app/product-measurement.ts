import { productAnalytics } from '../features/product-analytics';
export { mountProductAnalytics as mountProductMeasurement } from '../features/product-analytics';

/** Composition-only routing: product features expose payload-free success callbacks and small enums. */
export const productEvents = {
  extractionCardCreated: () =>
    productAnalytics.track({ name: 'card_saved', saveOrigin: 'extraction' }),
  mapCardCreated: () => productAnalytics.track({ name: 'card_saved', saveOrigin: 'map_search' }),
  extractionAccepted: (entryPoint: 'url_input' | 'incoming_share') =>
    productAnalytics.track({ name: 'extraction_requested', entryPoint }),
  resultDisplayed: (resultKind: 'ready' | 'partial' | 'no_candidate' | undefined) =>
    productAnalytics.track({ name: 'extraction_result_viewed', resultKind }),
  directionsRequested: () => productAnalytics.track({ name: 'directions_requested' }),
  visitRecorded: () => productAnalytics.track({ name: 'visit_recorded' }),
};
