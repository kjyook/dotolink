import type { SVGProps } from 'react';

export type NavigationIconName = 'map' | 'archive' | 'flag' | 'user' | 'plus';

const ICON_PATHS: Readonly<Record<NavigationIconName, string>> = {
  map: 'M15 6 9 3 3 6v15l6-3m0-15v15m6-12 6-3v15l-6 3-6-3m6 3V6',
  archive: 'M10 12h4M3 8h18v11a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V8ZM2 4h20v4H2V4Z',
  flag: 'M4 15s1-1 4-1 5 2 8 2 4-1 4-1V3s-1 1-4 1-5-2-8-2-4 1-4 1v12Zm0 0v7',
  user: 'M20 21v-2a4 4 0 0 0-4-4H8a4 4 0 0 0-4 4v2m12-14a4 4 0 1 1-8 0 4 4 0 0 1 8 0Z',
  plus: 'M14 5.833v16.334M5.833 14h16.334',
};

export function NavigationIcon({
  name,
  size = name === 'plus' ? 28 : 24,
  ...props
}: SVGProps<SVGSVGElement> & {
  readonly name: NavigationIconName;
  readonly size?: number;
}) {
  const viewBox = name === 'plus' ? '0 0 28 28' : '0 0 24 24';

  return (
    <svg
      aria-hidden="true"
      fill="none"
      focusable="false"
      height={size}
      viewBox={viewBox}
      width={size}
      {...props}
    >
      <path
        d={ICON_PATHS[name]}
        stroke="currentColor"
        strokeLinecap="round"
        strokeLinejoin="round"
        strokeWidth="2"
      />
    </svg>
  );
}
