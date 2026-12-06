import { createElement } from 'react';
import type * as Screens from './history-ui';

export * from './session';

export function HistoryList(props: Parameters<typeof Screens.HistoryList>[0]) {
  return createElement((require('./history-ui') as typeof Screens).HistoryList, props);
}

export function HistorySourceScreen(props: Parameters<typeof Screens.HistorySourceScreen>[0]) {
  return createElement((require('./history-ui') as typeof Screens).HistorySourceScreen, props);
}

export function loadEnglishCopy() {
  return (require('./copy.en') as typeof import('./copy.en')).englishCopy;
}
