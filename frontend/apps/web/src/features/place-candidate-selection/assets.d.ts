declare module '*.png' {
  const source: {
    readonly src: string;
    readonly height: number;
    readonly width: number;
    readonly blurDataURL?: string;
  };
  export default source;
}
