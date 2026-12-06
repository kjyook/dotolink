export type SavedPlaceCardDetailIconName =
  | 'back'
  | 'share'
  | 'more'
  | 'calendar'
  | 'source'
  | 'directions'
  | 'place'
  | 'clock'
  | 'price'
  | 'parking'
  | 'menu'
  | 'visit'
  | 'check'
  | 'alert'
  | 'info'
  | 'sparkles'
  | 'chevron'
  | 'heart'
  | 'heartSelected'
  | 'copy'
  | 'external'
  | 'navigation';

export function SavedPlaceCardDetailIcon({
  name,
  color,
  size = 24,
}: {
  readonly name: SavedPlaceCardDetailIconName;
  readonly color: string;
  readonly size?: number;
}) {
  // Keep the detail feature's SVG implementation lazy at its render boundary. App-root
  // composition tests intentionally import App with this feature unopened and must not execute
  // React Native's platform-native SVG module merely by discovering the nested overlay.
  const {
    default: Svg,
    Circle,
    Path,
    Polyline,
  } = require('react-native-svg') as typeof import('react-native-svg');
  const common = {
    fill: 'none',
    stroke: color,
    strokeLinecap: 'round' as const,
    strokeLinejoin: 'round' as const,
    strokeWidth: 2,
  };
  if (name === 'back') {
    return (
      <Svg width={size} height={size} viewBox="0 0 20 20">
        <Path {...common} d="M12.5003 4.16663L6.66699 9.99996L12.5003 15.8333" />
      </Svg>
    );
  }
  if (name === 'share') {
    return (
      <Svg width={size} height={size} viewBox="0 0 20 20">
        <Path
          {...common}
          d="M7.66667 9.41667L12.3333 7.08333M7.66667 11L12.3333 13.3333M14.1667 6.66667C14.7192 6.66667 15.2491 6.44717 15.6398 6.05647C16.0305 5.66577 16.25 5.13587 16.25 4.58333C16.25 4.0308 16.0305 3.50089 15.6398 3.11019C15.2491 2.71949 14.7192 2.5 14.1667 2.5C13.6141 2.5 13.0842 2.71949 12.6935 3.11019C12.3028 3.50089 12.0833 4.0308 12.0833 4.58333C12.0833 5.13587 12.3028 5.66577 12.6935 6.05647C13.0842 6.44717 13.6141 6.66667 14.1667 6.66667ZM5.83333 12.5C6.38587 12.5 6.91577 12.2805 7.30647 11.8898C7.69717 11.4991 7.91667 10.9692 7.91667 10.4167C7.91667 9.86413 7.69717 9.33423 7.30647 8.94353C6.91577 8.55283 6.38587 8.33333 5.83333 8.33333C5.2808 8.33333 4.75089 8.55283 4.36019 8.94353C3.96949 9.33423 3.75 9.86413 3.75 10.4167C3.75 10.9692 3.96949 11.4991 4.36019 11.8898C4.75089 12.2805 5.2808 12.5 5.83333 12.5ZM14.1667 17.5C14.7192 17.5 15.2491 17.2805 15.6398 16.8898C16.0305 16.4991 16.25 15.9692 16.25 15.4167C16.25 14.8641 16.0305 14.3342 15.6398 13.9435C15.2491 13.5528 14.7192 13.3333 14.1667 13.3333C13.6141 13.3333 13.0842 13.5528 12.6935 13.9435C12.3028 14.3342 12.0833 14.8641 12.0833 15.4167C12.0833 15.9692 12.3028 16.4991 12.6935 16.8898C13.0842 17.2805 13.6141 17.5 14.1667 17.5Z"
        />
      </Svg>
    );
  }
  if (name === 'more') {
    return (
      <Svg width={size} height={size} viewBox="0 0 20 20">
        <Path {...common} d="M5 10H5.00833M10 10H10.0083M15 10H15.0083" />
      </Svg>
    );
  }
  if (name === 'calendar') {
    return (
      <Svg width={size} height={size} viewBox="0 0 24 24">
        <Path {...common} d="M5 4h14a2 2 0 012 2v14H3V6a2 2 0 012-2zM8 2v4m8-4v4M3 9h18" />
      </Svg>
    );
  }
  if (name === 'source') {
    return (
      <Svg width={size} height={size} viewBox="0 0 24 24">
        <Path
          {...common}
          d="M10 13a5 5 0 007.1.1l2-2a5 5 0 00-7.1-7.1l-1.1 1.1M14 11a5 5 0 00-7.1-.1l-2 2A5 5 0 0012 20l1.1-1.1"
        />
      </Svg>
    );
  }
  if (name === 'directions') {
    return (
      <Svg width={size} height={size} viewBox="0 0 24 24">
        <Path {...common} d="M3 6.5l5-2.5 8 3 5-2.5v13L16 20l-8-3-5 2.5v-13zM8 4v13m8-10v13" />
      </Svg>
    );
  }
  if (name === 'place') {
    return (
      <Svg width={size} height={size} viewBox="0 0 15 15">
        <Path
          fill="none"
          stroke={color}
          strokeWidth={1.06667}
          d="M12.5 6.25C12.5 9.375 7.5 13.75 7.5 13.75C7.5 13.75 2.5 9.375 2.5 6.25C2.5 4.92392 3.02678 3.65215 3.96447 2.71447C4.90215 1.77678 6.17392 1.25 7.5 1.25C8.82608 1.25 10.0979 1.77678 11.0355 2.71447C11.9732 3.65215 12.5 4.92392 12.5 6.25Z"
        />
        <Circle fill="none" stroke={color} strokeWidth={1.06667} cx="7.5" cy="6.25" r="1.5625" />
      </Svg>
    );
  }
  if (name === 'clock') {
    return (
      <Svg width={size} height={size} viewBox="0 0 24 24">
        <Circle {...common} strokeWidth={1.65} cx="12" cy="12" r="9" />
        <Path {...common} strokeWidth={1.65} d="M12 7V12H16" />
      </Svg>
    );
  }
  if (name === 'price') {
    return (
      <Svg width={size} height={size} viewBox="0 0 24 24">
        <Path
          {...common}
          strokeWidth={1.65}
          d="M20 7V4H6C4.34315 4 3 5.34315 3 7M3 7C3 8.65685 4.34315 10 6 10H20V20H6C4.34315 20 3 18.6569 3 17V7ZM20 12H16C14.8954 12 14 12.8954 14 14C14 15.1046 14.8954 16 16 16H20M17 14H17.01"
        />
      </Svg>
    );
  }
  if (name === 'parking') {
    return (
      <Svg width={size} height={size} viewBox="0 0 24 24">
        <Path
          {...common}
          strokeWidth={1.65}
          d="M5 8L7 3H17L19 8M5 17V20M19 17V20M3 12H6M18 12H21M3 8H21V17H3V8Z"
        />
      </Svg>
    );
  }
  if (name === 'menu') {
    return (
      <Svg width={size} height={size} viewBox="0 0 24 24">
        <Path
          {...common}
          strokeWidth={1.65}
          d="M4 3V8C4 9.65685 5.34315 11 7 11C8.65685 11 10 9.65685 10 8V3M7 3V21M20 13H16V11C16 7 17 4 20 3V21"
        />
      </Svg>
    );
  }
  if (name === 'visit') {
    return (
      <Svg width={size} height={size} viewBox="0 0 24 24">
        <Path
          {...common}
          d="M12 3.5l2.6 5.3 5.8.8-4.2 4.1 1 5.8-5.2-2.7-5.2 2.7 1-5.8-4.2-4.1 5.8-.8L12 3.5z"
        />
      </Svg>
    );
  }
  if (name === 'check') {
    return (
      <Svg width={size} height={size} viewBox="0 0 24 24">
        <Polyline {...common} points="6 12 10 16 18 8" />
      </Svg>
    );
  }
  if (name === 'heart' || name === 'heartSelected') {
    return (
      <Svg width={size} height={size} viewBox="0 0 22 22">
        <Path
          fill={name === 'heartSelected' ? color : 'none'}
          stroke={color}
          strokeLinecap="round"
          strokeLinejoin="round"
          strokeWidth={1.5125}
          d="M19.1036 4.22604C18.6354 3.75763 18.0795 3.38605 17.4677 3.13254C16.8558 2.87902 16.2001 2.74854 15.5378 2.74854C14.8755 2.74854 14.2197 2.87902 13.6079 3.13254C12.996 3.38605 12.4401 3.75763 11.9719 4.22604L11.0003 5.19771L10.0286 4.22604C9.08289 3.28032 7.80022 2.74903 6.46277 2.74903C5.12532 2.74903 3.84266 3.28032 2.89694 4.22604C1.95122 5.17176 1.41992 6.45443 1.41992 7.79188C1.41992 9.12932 1.95122 10.412 2.89694 11.3577L11.0003 19.461L19.1036 11.3577C19.572 10.8895 19.9436 10.3336 20.1971 9.72178C20.4506 9.10995 20.5811 8.45416 20.5811 7.79188C20.5811 7.1296 20.4506 6.4738 20.1971 5.86197C19.9436 5.25013 19.572 4.69424 19.1036 4.22604Z"
        />
      </Svg>
    );
  }
  if (name === 'copy') {
    return (
      <Svg width={size} height={size} viewBox="0 0 24 24">
        <Path
          {...common}
          strokeWidth={1.65}
          d="M19 9H11C9.89543 9 9 9.89543 9 11V19C9 20.1046 9.89543 21 11 21H19C20.1046 21 21 20.1046 21 19V11C21 9.89543 20.1046 9 19 9Z"
        />
        <Path
          {...common}
          strokeWidth={1.65}
          d="M5 15H4C2.89543 15 2 14.1046 2 13V4C2 2.89543 2.89543 2 4 2H13C14.1046 2 15 2.89543 15 4V5"
        />
      </Svg>
    );
  }
  if (name === 'external') {
    return (
      <Svg width={size} height={size} viewBox="0 0 17 17">
        <Path
          {...common}
          strokeWidth={1.65}
          d="M4.95801 12.0418L12.0413 4.9585M12.0413 12.0418V4.9585H4.95801"
        />
      </Svg>
    );
  }
  if (name === 'navigation') {
    return (
      <Svg width={size} height={size} viewBox="0 0 17 17">
        <Path
          {...common}
          strokeWidth={1.65}
          d="M2.125 7.7915L15.5833 1.4165L9.20833 14.8748L7.79167 9.20817L2.125 7.7915Z"
        />
      </Svg>
    );
  }
  if (name === 'alert') {
    return (
      <Svg width={size} height={size} viewBox="0 0 24 24">
        <Circle {...common} cx="12" cy="12" r="9" />
        <Path {...common} d="M12 7.5v6m0 3h.01" />
      </Svg>
    );
  }
  if (name === 'info') {
    return (
      <Svg width={size} height={size} viewBox="0 0 24 24">
        <Circle {...common} cx="12" cy="12" r="9" />
        <Path {...common} d="M12 10.5v6m0-9h.01" />
      </Svg>
    );
  }
  if (name === 'sparkles') {
    return (
      <Svg width={size} height={size} viewBox="0 0 24 24">
        <Path
          {...common}
          d="M12 2l1.5 4.5L18 8l-4.5 1.5L12 14l-1.5-4.5L6 8l4.5-1.5L12 2zM19 15l.8 2.2L22 18l-2.2.8L19 21l-.8-2.2L16 18l2.2-.8L19 15zM5 13l.7 1.8L7.5 15l-1.8.7L5 17.5l-.7-1.8L2.5 15l1.8-.2L5 13z"
        />
      </Svg>
    );
  }
  return (
    <Svg width={size} height={size} viewBox="0 0 24 24">
      <Polyline {...common} points="10 7 15 12 10 17" />
    </Svg>
  );
}
