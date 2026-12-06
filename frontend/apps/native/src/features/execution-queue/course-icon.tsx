import { Image } from 'expo-image';
import search from './assets/figma-search.svg';
import chevron from './assets/figma-right.svg';
import check from './assets/figma-check.svg';
import reorder from './assets/figma-drag.svg';
import edit from './assets/edit.png';
import close from './assets/figma-close.svg';
import plus from './assets/figma-plus.svg';
import calendar from './assets/figma-calendar.svg';
import clock from './assets/figma-clock.svg';
import filter from './assets/figma-filter.svg';
import heart from './assets/figma-heart.svg';
import up from './assets/figma-up.svg';
import previous from './assets/figma-previous.svg';
import next from './assets/figma-next.svg';
import homeCalendar from './assets/figma-home-calendar.svg';
import zap from './assets/v2-zap.svg';
import bookmark from './assets/v2-bookmark.svg';
import map from './assets/v2-map.svg';
import refresh from './assets/v2-refresh.svg';
import alert from './assets/v2-alert.svg';
import minus from './assets/v2-minus.svg';
import more from './assets/v2-more.svg';
import route from './assets/v2-nav.svg';
import globe from './assets/v2-globe.svg';
import sliders from './assets/v2-sliders.svg';
import info from './assets/v2-info.svg';
import trash from './assets/v2-trash.svg';
import pin from './assets/v2-pin.svg';
import handle from './assets/v2-menu.svg';

const icons = {
  search, chevron, check, reorder, edit, close, plus, calendar, clock, filter, heart, up, previous, next, homeCalendar,
  zap, bookmark, map, refresh, alert, minus, more, route, globe, sliders, info, trash, pin, handle,
};
export type CourseIconName = keyof typeof icons;

const intrinsicSize = (name: CourseIconName) =>
  name === 'check' ? 18 : name === 'homeCalendar' ? 32 : name === 'edit' ? 24 : 20;

/** Figma icon set. `color` tints the single-colour stroke assets; omit it to keep the asset's own colour. */
export function CourseIcon({ name, size = intrinsicSize(name), color }: Readonly<{
  name: CourseIconName; size?: number; color?: string;
}>) {
  return <Image accessible={false} source={icons[name]} contentFit="contain"
    style={{ width: size, height: size, ...(color === undefined ? null : { tintColor: color }) }} />;
}
