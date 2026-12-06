import type { CandidateMapMarker } from '@pinpop/shared';

type Point = object;
type Bounds = { extend(point: Point): void };
type MapView = {
  setCenter(point: Point): void;
  setLevel(level: number): void;
  setBounds(bounds: Bounds, top: number, right: number, bottom: number, left: number): void;
  panTo(point: Point): void;
  relayout(): void;
};
export type KakaoMaps = {
  event?: {
    addListener(map: MapView, type: 'click', callback: (event: { latLng: { getLng(): number; getLat(): number } }) => void): void;
    removeListener(map: MapView, type: 'click', callback: (event: { latLng: { getLng(): number; getLat(): number } }) => void): void;
  };
  load(callback: () => void): void;
  LatLng: new (lat: number, lng: number) => Point;
  LatLngBounds: new () => Bounds;
  Map: new (element: HTMLElement, options: { center: Point; level: number }) => MapView;
  CustomOverlay: new (options: {
    map: MapView;
    position: Point;
    content: HTMLElement;
    zIndex: number;
  }) => { setMap(map: MapView | null): void };
};
type SdkWindow = Window & { kakao?: { maps: KakaoMaps } };
let loading: { key: string; promise: Promise<KakaoMaps> } | undefined;
export function validKakaoMapKey(key: string | undefined): key is string {
  return key?.length === 32 && /^[0-9a-fA-F]{32}$/.test(key);
}

/** Shared loader; consumers own cancellation so one closed sheet cannot break another. */
export function loadKakaoMapSdk(key: string): Promise<KakaoMaps> {
  if (!validKakaoMapKey(key)) return Promise.reject(new Error('Map unavailable'));
  if (loading)
    return loading.key === key ? loading.promise : Promise.reject(new Error('Map unavailable'));
  const promise = new Promise<KakaoMaps>((resolve, reject) => {
    const script = document.createElement('script');
    let done = false;
    const fail = () => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      script.remove();
      loading = undefined;
      reject(new Error('Map unavailable'));
    };
    const timer = setTimeout(fail, 10_000);
    script.src = `https://dapi.kakao.com/v2/maps/sdk.js?appkey=${encodeURIComponent(key)}&autoload=false`;
    script.async = true;
    script.referrerPolicy = 'strict-origin';
    script.dataset.pinpopCandidateMap = 'true';
    script.onerror = fail;
    script.onload = () => {
      if (done) return;
      try {
        const maps = (window as SdkWindow).kakao?.maps;
        if (!maps) {
          fail();
          return;
        }
        maps.load(() => {
          if (!done) {
            done = true;
            clearTimeout(timer);
            script.onerror = null;
            script.onload = null;
            resolve(maps);
          }
        });
      } catch {
        fail();
      }
    };
    document.head.append(script);
  });
  loading = { key, promise };
  return promise;
}

export function createCandidateMap(
  element: HTMLElement,
  maps: KakaoMaps,
  onSelect: (id: string) => void,
) {
  const map = new maps.Map(element, { center: new maps.LatLng(37.5, 127), level: 3 });
  let markers: readonly CandidateMapMarker[] = [];
  let overlays: { setMap(map: MapView | null): void }[] = [];
  let generation = 0;
  let disposed = false;
  const point = (marker: CandidateMapMarker) => new maps.LatLng(marker.latitude, marker.longitude);
  function fit() {
    if (disposed || !markers.length) return;
    if (markers.length === 1) {
      map.setCenter(point(markers[0]!));
      map.setLevel(3);
    } else {
      const bounds = new maps.LatLngBounds();
      markers.forEach((m) => bounds.extend(point(m)));
      map.setBounds(bounds, 48, 48, 48, 48);
    }
  }
  const resize = new ResizeObserver(() => {
    if (!disposed) {
      map.relayout();
      fit();
    }
  });
  resize.observe(element);
  return {
    render(next: readonly CandidateMapMarker[], selected: string | null) {
      if (disposed) return;
      const current = ++generation;
      markers = next;
      overlays.forEach((o) => o.setMap(null));
      overlays = [];
      markers.forEach((marker, index) => {
        const active = marker.id === selected;
        const button = document.createElement('button');
        button.type = 'button';
        button.tabIndex = -1;
        button.textContent = String(index + 1);
        button.dataset.markerId = marker.id;
        button.dataset.selected = String(active);
        button.style.cssText = `width:44px;height:44px;border:3px solid #fff;border-radius:50%;font-size:18px;font-weight:700;box-shadow:0 2px 6px #0003;cursor:pointer;background:${active ? '#246e62' : '#fff'};color:${active ? '#fff' : '#6a635a'}`;
        button.onclick = () => {
          if (!disposed && current === generation) onSelect(marker.id);
        };
        overlays.push(
          new maps.CustomOverlay({
            map,
            position: point(marker),
            content: button,
            zIndex: active ? 2 : 1,
          }),
        );
      });
      const chosen = markers.find((m) => m.id === selected);
      if (chosen) map.panTo(point(chosen));
      else fit();
    },
    fit,
    dispose() {
      disposed = true;
      generation++;
      resize.disconnect();
      overlays.forEach((o) => o.setMap(null));
      overlays = [];
      markers = [];
      element.replaceChildren();
    },
  };
}
