export const fakeSdk = `
window.__mapCalls = [];
window.kakao = { maps: {
  load: callback => callback(),
  LatLng: class { constructor(lat, lng) { this.lat = lat; this.lng = lng; } },
  LatLngBounds: class { points = []; extend(point) { this.points.push(point); } getSouthWest() { return this.points[0]; } },
  Map: class {
    constructor(element) { this.element = element; element.style.background = '#e6eee7'; element.dataset.fakeSdk = 'true'; }
    setCenter() { window.__mapCalls.push('center'); }
    setLevel() { window.__mapCalls.push('level'); }
    setBounds() { window.__mapCalls.push('bounds'); }
    panTo() { window.__mapCalls.push('pan'); }
    relayout() { window.__mapCalls.push('resize'); }
  },
  CustomOverlay: class {
    constructor(options) { this.content = options.content; this.content.style.position = 'absolute'; this.content.style.left = (10 + Number(this.content.textContent) * 12) + '%'; this.content.style.top = '45%'; options.map.element.append(this.content); }
    setMap(value) { if (value === null) this.content.remove(); }
  }
}};`;
