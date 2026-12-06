import { Clipboard } from 'react-native';

/** Writes only a validated address supplied by the detail projection, and never reads clipboard. */
export function copyNativeSavedPlaceAddress(address: string | null): boolean {
  if (address === null) return false;
  try {
    Clipboard.setString(address);
    return true;
  } catch {
    return false;
  }
}
