/** Display-only rows: preserve prices and commas inside a menu's parentheses. */
export function informationListLines(values: readonly string[]): string[] {
  return values.flatMap(value => {
    const lines: string[] = [];
    let start = 0;
    let depth = 0;
    for (let i = 0; i < value.length; i++) {
      const char = value[i]!;
      if ('([{（'.includes(char)) depth++;
      else if (')]}）'.includes(char)) depth = Math.max(0, depth - 1);
      const numericComma = char === ',' && /\d/.test(value[i - 1] ?? '') && /\d/.test(value[i + 1] ?? '');
      if (depth === 0 && (char === '\n' || char === ';' || (char === ',' && !numericComma))) {
        const line = value.slice(start, i).trim();
        if (line) lines.push(line);
        start = i + 1;
      }
    }
    const last = value.slice(start).trim();
    if (last) lines.push(last);
    return lines;
  });
}
