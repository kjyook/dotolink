import { StyleSheet } from 'react-native';

export const loginButtonStyles = StyleSheet.create({
  button: {
    width: '100%',
    minHeight: 56,
    paddingVertical: 12,
    paddingHorizontal: 16,
    borderRadius: 16,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 8,
  },
  label: {
    flexShrink: 1,
    textAlign: 'center',
    fontSize: 15,
    lineHeight: 25,
    fontWeight: '700',
    letterSpacing: -0.25,
  },
  pressed: { opacity: 0.75 },
});
