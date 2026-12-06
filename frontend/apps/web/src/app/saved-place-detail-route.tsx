'use client';

import { useLayoutEffect, useRef, useState } from 'react';
import { usePathname, useRouter } from 'next/navigation';
import { useAuth } from '@/features/auth';
import { SavedPlaceCardDetailFeature } from '@/features/saved-place-card-detail';
import { useSavedPlaceDirectionsNavigation } from './saved-place-directions-navigation';

/** Static shell params never identify the private detail. Revisit reads the browser pathname. */
export function SavedPlaceDetailRoute() {
  const pathname = usePathname();
  const router = useRouter();
  const auth = useAuth();
  const navigation = useSavedPlaceDirectionsNavigation();
  const [browserPathname, setBrowserPathname] = useState<string | null>(null);
  const mounted = useRef(false);
  useLayoutEffect(() => {
    mounted.current = true;
    const readPathname = () => setBrowserPathname(window.location.pathname);
    readPathname();
    window.addEventListener('popstate', readPathname);
    return () => {
      mounted.current = false;
      window.removeEventListener('popstate', readPathname);
    };
  }, [pathname]);
  const epoch = auth.currentAuthenticatedPrincipalEpoch();
  if (browserPathname === null) return <div role="status">카드 정보를 불러오고 있어요</div>;
  return (
    <SavedPlaceCardDetailFeature
      key={browserPathname}
      onStartDirections={(cardId) => {
        if (!mounted.current || window.location.pathname !== browserPathname) return;
        if (navigation.admit(cardId, epoch, browserPathname) !== null) router.push('/');
      }}
    />
  );
}
