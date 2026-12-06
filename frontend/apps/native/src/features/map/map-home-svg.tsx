/** Same lazy Native SVG boundary used by the existing place-sheet icons. */
export function MapHomeSvg({
  xml,
  width,
  height,
}: {
  readonly xml: string;
  readonly width: number;
  readonly height: number;
}) {
  const { SvgXml } = require('react-native-svg') as typeof import('react-native-svg');
  return <SvgXml xml={xml} width={width} height={height} />;
}
