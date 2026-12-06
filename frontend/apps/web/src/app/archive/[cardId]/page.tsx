import { SavedPlaceDetailRoute } from '../../saved-place-detail-route';

const STATIC_DETAIL_SHELL = '__pinpop-detail-shell__';

export const dynamicParams = false;

export function generateStaticParams() {
  return [{ cardId: STATIC_DETAIL_SHELL }];
}

export default function SavedPlaceCardDetailPage() {
  return <SavedPlaceDetailRoute />;
}
