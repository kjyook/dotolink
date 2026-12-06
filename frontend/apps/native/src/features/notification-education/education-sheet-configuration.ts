import type { ComponentType } from 'react';
import type { ViewProps } from 'react-native';

export function getOnboardingSheetConfigurationView():
  ComponentType<ViewProps & { readonly sheetHeight: number }> | null {
  return null;
}
