/** Figma `6781:1838` palette (보관함 v3 밤색 계열). */
export const PET_COLORS = Object.freeze({
  action: '#6B4632',
  actionPressed: '#513321',
  onAction: '#FFFDF8',
  soft: '#F1E7DC',
  page: '#F7F3EC',
  card: '#FFFFFF',
  ink: '#1E1B18',
  secondary: '#6A635A',
  tertiary: '#8B8377',
  border: '#EDE6DC',
  borderStrong: '#DCD3C6',
  sunken: '#EFE9DF',
  badge: '#C94F3D',
  bar: '#FFFDF8',
  settingInk: '#4B342A',
  settingMuted: '#8A7664',
  scrim: 'rgba(30, 27, 24, 0.32)',
  shadow: '#4A3D30',
});

/** Figma 01: the pet is 92pt at the default size. */
export const PET_BASE_SIZE = 92;
export const PET_MIN_TOUCH = 44;
export const PET_EDGE_MARGIN = 12;
export const PET_PEEK_SIZE = Object.freeze({ width: 30, height: 55 });

export const PET_FLOATING_SHADOW = Object.freeze({
  shadowColor: PET_COLORS.shadow,
  shadowOpacity: 0.18,
  shadowRadius: 12,
  shadowOffset: { width: 0, height: 8 },
  elevation: 6,
});
