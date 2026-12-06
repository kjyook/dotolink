import { mapUuid } from '../map-place-search/wire';
import { isWellFormedUnicode, utf8ByteLength } from "../extraction/code-points";

export type ConfirmedCoordinate = Readonly<{ longitude: string; latitude: string }>;
export type UserConfirmedPlace = ConfirmedCoordinate & Readonly<{
  origin: "USER_CONFIRMED"; draftId: string; name: string; address: string; note: string | null;
}>;
export type AddressSearchLocation = ConfirmedCoordinate & Readonly<{ locationId: string; address: string }>;
export type AddressSearchResponse = Readonly<{
  schemaVersion: "place-address-search.v1"; searchId: string;
  status: "FOUND" | "NO_LOCATION_FOUND"; locations: readonly AddressSearchLocation[];
}>;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
function exact(value: unknown, keys: readonly string[]): Record<string, unknown> {
  if (value === null || typeof value !== "object" || Array.isArray(value)) throw invalid();
  const object = value as Record<string, unknown>;
  if (Object.keys(object).length !== keys.length || keys.some(key => !Object.hasOwn(object, key))) throw invalid();
  return object;
}
function invalid(): Error { return new Error("Invalid user-confirmed place"); }
export function validatePrivatePlaceText(value: unknown, maximum = 1024, multiline = false): string | null {
  if (typeof value !== "string" || !isWellFormedUnicode(value)
      || (multiline ? /[\u0000-\u0009\u000b-\u001f\u007f-\u009f]/u : /[\u0000-\u001f\u007f-\u009f]/u).test(value)) return null;
  const clean = value.trim();
  return clean.length > 0 && utf8ByteLength(clean) <= maximum ? clean : null;
}
export function isConfirmedCoordinate(value: unknown, maximum: number): value is string {
  return typeof value === "string" && /^-?(?:0|[1-9][0-9]{0,2})\.[0-9]{15}$/.test(value)
    && value !== "-0.000000000000000" && (() => {
      const [whole, fraction] = value.replace(/^-/, "").split(".");
      return Number(whole) < maximum || Number(whole) === maximum && fraction === "000000000000000";
    })();
}
export function confirmCoordinate(longitude: number, latitude: number): ConfirmedCoordinate | null {
  if (!Number.isFinite(longitude) || !Number.isFinite(latitude) || Math.abs(longitude) > 180 || Math.abs(latitude) > 90) return null;
  const fixed = (value: number) => { const text = value.toFixed(15); return Number(text) === 0 ? "0.000000000000000" : text; };
  return { longitude: fixed(longitude), latitude: fixed(latitude) };
}
export function parseUserConfirmedPlace(value: unknown): UserConfirmedPlace {
  const v = exact(value, ["origin", "draftId", "name", "address", "longitude", "latitude", "note"]);
  const name = validatePrivatePlaceText(v.name), address = validatePrivatePlaceText(v.address);
  let note: string | null = null;
  if (v.note !== null) {
    // Whitespace-only is normalized only after validating Unicode/control characters.
    if (typeof v.note !== "string" || !isWellFormedUnicode(v.note) || /[\u0000-\u0009\u000b-\u001f\u007f-\u009f]/u.test(v.note)) throw invalid();
    if (v.note.trim()) { note = validatePrivatePlaceText(v.note, 4096, true); if (note === null) throw invalid(); }
  }
  if (v.origin !== "USER_CONFIRMED" || typeof v.draftId !== "string" || !UUID.test(v.draftId)
      || name === null || address === null || !isConfirmedCoordinate(v.longitude, 180) || !isConfirmedCoordinate(v.latitude, 90)) throw invalid();
  return { origin: "USER_CONFIRMED", draftId: v.draftId, name, address, longitude: v.longitude, latitude: v.latitude, note };
}
export function parseAddressSearchResponse(value: unknown): AddressSearchResponse {
  const root = exact(value, ["schemaVersion", "searchId", "status", "locations"]);
  if (root.schemaVersion !== "place-address-search.v1" || typeof root.searchId !== "string" || !UUID.test(root.searchId)
      || !Array.isArray(root.locations) || root.locations.length > 5 || utf8ByteLength(JSON.stringify(root)) > 65536) throw invalid();
  const locations = root.locations.map((raw, index): AddressSearchLocation => {
    const row = exact(raw, ["locationId", "address", "longitude", "latitude"]);
    const address = validatePrivatePlaceText(row.address);
    if (row.locationId !== `as:${root.searchId}:${index}` || address === null || address !== row.address
        || !isConfirmedCoordinate(row.longitude, 180) || !isConfirmedCoordinate(row.latitude, 90)) throw invalid();
    return { locationId: row.locationId, address, longitude: row.longitude, latitude: row.latitude };
  });
  const status = locations.length ? "FOUND" : "NO_LOCATION_FOUND";
  if (root.status !== status) throw invalid();
  return { schemaVersion: "place-address-search.v1", searchId: root.searchId, status, locations };
}
export type NeutralAddressSearchResponse = Readonly<{
  schemaVersion: 'place-address-search.v2'; profile: 'NAVER_V1'; dataEpoch: string; searchId: string;
  status: 'FOUND' | 'NO_RESULTS'; locations: readonly AddressSearchLocation[];
}>;
export function parseNeutralAddressSearchResponse(value: unknown): NeutralAddressSearchResponse {
  const raw = exact(value, ['schemaVersion','profile','dataEpoch','searchId','status','locations']);
  const searchId = mapUuid(raw.searchId), dataEpoch = mapUuid(raw.dataEpoch);
  if (raw.schemaVersion !== 'place-address-search.v2' || raw.profile !== 'NAVER_V1' || !Array.isArray(raw.locations)
    || raw.locations.length > 1 || utf8ByteLength(JSON.stringify(raw)) > 65536) throw invalid();
  const locations = raw.locations.map((input): AddressSearchLocation => {
    const row = exact(input, ['locationId','address','longitude','latitude']);
    const address = validatePrivatePlaceText(row.address);
    if (row.locationId !== `${searchId}:address:1` || address === null || address !== row.address
      || !isConfirmedCoordinate(row.longitude, 180) || !isConfirmedCoordinate(row.latitude, 90)
      || Number(row.longitude) < 124 || Number(row.longitude) > 132 || Number(row.latitude) < 33 || Number(row.latitude) > 39) throw invalid();
    return { locationId: row.locationId, address, longitude: row.longitude, latitude: row.latitude };
  });
  const status = locations.length > 0 ? 'FOUND' : 'NO_RESULTS';
  if (raw.status !== status) throw invalid();
  return { schemaVersion: 'place-address-search.v2', profile: 'NAVER_V1', dataEpoch, searchId, status, locations };
}
export type UserConfirmedDraft = Readonly<{
  draftId: string; name: string; address: string; note: string;
  revision: number; searching: boolean; locations: readonly AddressSearchLocation[];
  selectedLocationId: string | null; pin: ConfirmedCoordinate | null; pinConfirmed: boolean; confirming: boolean;
}>;
export function createUserConfirmedDraft(draftId: string, name: string, address: string, note: string): UserConfirmedDraft {
  if (!UUID.test(draftId)) throw invalid();
  return { draftId, name, address, note, revision: 0, searching: false, locations: [], selectedLocationId: null,
    pin: null, pinConfirmed: false, confirming: false };
}
export type UserConfirmedDraftEvent =
  | { type: "EDIT"; field: "name" | "address" | "note"; value: string }
  | { type: "SEARCH" }
  | { type: "RESULT"; revision: number; result: AddressSearchResponse | NeutralAddressSearchResponse }
  | { type: "FAILED"; revision: number }
  | { type: "SELECT_LOCATION"; locationId: string }
  | { type: "MAP_PIN"; longitude: number; latitude: number }
  | { type: "CONFIRM_PIN" | "CONFIRM" | "BACK" };
export function reduceUserConfirmedDraft(state: UserConfirmedDraft, event: UserConfirmedDraftEvent): UserConfirmedDraft {
  switch (event.type) {
    case "EDIT": return { ...state, [event.field]: event.value, confirming: false,
      ...(event.field === "address" ? { revision: state.revision + 1, searching: false, locations: [], selectedLocationId: null, pin: null, pinConfirmed: false } : {}) };
    case "SEARCH": return validatePrivatePlaceText(state.address) === null || state.searching ? state
      : { ...state, revision: state.revision + 1, searching: true, locations: [], selectedLocationId: null, pin: null, pinConfirmed: false, confirming: false };
    case "RESULT": return !state.searching || state.revision !== event.revision ? state
      : { ...state, searching: false, locations: event.result.locations };
    case "FAILED": return !state.searching || state.revision !== event.revision ? state : { ...state, searching: false };
    case "SELECT_LOCATION": {
      const place = state.locations.find(location => location.locationId === event.locationId);
      return place ? { ...state, selectedLocationId: place.locationId, pin: { longitude: place.longitude, latitude: place.latitude }, pinConfirmed: false, confirming: false } : state;
    }
    case "MAP_PIN": {
      const pin = confirmCoordinate(event.longitude, event.latitude);
      return pin ? { ...state, selectedLocationId: null, pin, pinConfirmed: false, confirming: false } : state;
    }
    case "CONFIRM_PIN": return state.pin ? { ...state, pinConfirmed: true, confirming: false } : state;
    case "CONFIRM": return confirmedDraftValue(state) ? { ...state, confirming: true } : state;
    case "BACK": return { ...state, confirming: false };
  }
}
/** Explicit pin and final form confirmation are separate from the later batch save. */
export function confirmedDraftValue(state: UserConfirmedDraft): UserConfirmedPlace | null {
  if (state.pin === null || !state.pinConfirmed) return null;
  try { return parseUserConfirmedPlace({ origin: "USER_CONFIRMED", draftId: state.draftId, name: state.name,
    address: state.address, note: state.note, ...state.pin }); } catch { return null; }
}

export type UserConfirmedRow = Readonly<{ rowKey: string; place: UserConfirmedPlace }>;
export function privateCandidateId(place: UserConfirmedPlace): string { return `uc:${place.draftId}`; }
/** A private draft stays visibly distinct from Kakao observations and Caption evidence. */
export function projectUserConfirmedRows<R extends import("./selection").CandidateChoiceRow>(
  rows: readonly R[],
  privateRows: readonly UserConfirmedRow[],
): readonly (R | import("./projection").PlaceResolutionRowViewModel)[] {
  const replacements = new Map(privateRows.map(row => [row.rowKey, row.place]));
  const project = (rowKey: string, place: UserConfirmedPlace): import("./projection").PlaceResolutionRowViewModel => ({
    placeContextId: rowKey, captionPlaceName: place.name, addressHint: null,
    state: "SINGLE_CANDIDATE", retryable: false,
    candidates: [{ candidateId: privateCandidateId(place), provider: "USER_CONFIRMED",
      providerPlaceName: place.name, displayAddress: place.address, categoryName: null,
      longitude: Number(place.longitude), latitude: Number(place.latitude), placeUrl: null,
      isRegionVerified: false }],
  });
  const result = rows.map(row => {
    const place = replacements.get(row.placeContextId);
    if (!place) return row;
    replacements.delete(row.placeContextId);
    return project(row.placeContextId, place);
  });
  for (const [rowKey, place] of replacements) result.push(project(rowKey, place));
  return result;
}
