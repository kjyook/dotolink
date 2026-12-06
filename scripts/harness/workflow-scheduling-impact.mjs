// A bounded scanner for the three registered workflows, not a YAML interpreter.
const scalar = value => {
  if (/^[&*!]|^<<:/.test(value)) return null;
  if (value.startsWith('"')) { try { const v = JSON.parse(value); return typeof v === 'string' ? v : null; } catch { return null; } }
  if (value.startsWith("'")) return /^'(?:[^']|'')*'$/.test(value) ? value.slice(1, -1).replaceAll("''", "'") : null;
  return value && !/^[,|>@`%]|^[-?:](?:\s|$)|[\r\n\t#\[\]{}]|:(?:\s|$)/.test(value.replace(/\$\{\{[^\n]*?\}\}/g, 'expression')) ? value : null;
};
// Ambiguous YAML implicit types require quotes for a string-valued group.
const nonString = /^(?:~|null|true|false|yes|no|on|off|[-+]?(?:0[bB][01_]+|0[oO][0-7_]+|0[xX][\da-fA-F_]+|(?:\d[\d_]*(?:\.[\d_]*)?|\.[\d_]+)(?:e[-+]?\d+)?|\.inf)|\.nan)$/i;
function mask(source) {
  const lines = source.split(/(?<=\n)/), outside = [], stack = [];
  let blockIndent = null, unsupported = false;
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i], text = line.replace(/\r?\n$/, '');
    if (/^\s*(?:#.*)?$/.test(text)) { outside.push(line); continue; }
    const indent = text.match(/^ */)[0].length;
    if (blockIndent !== null && indent > blockIndent) { outside.push(line); continue; }
    blockIndent = null;
    if (/\t/.test(text.slice(0, indent + 1)) || indent % 2) unsupported = true;
    while (stack.length && stack.at(-1).indent >= indent) stack.pop();
    const body = text.slice(indent), sequence = body.startsWith('- ');
    const content = sequence ? body.slice(2) : body;
    if (/^<<:/.test(content)) unsupported = true;
    const match = content.match(/^(?:([A-Za-z_][\w-]*)|'([\w-]+)'|"([\w-]+)"): *(.*)$/);
    if (!match) {
      // Only single-line sequence scalars are supported outside mappings. This
      // also rejects anchors and quoted/flow continuations before masking.
      if (!sequence || scalar(content) === null) unsupported = true;
      outside.push(line); continue;
    }
    const key = match[1] || match[2] || match[3], value = match[4];
    const eligible = !sequence && (indent === 0 || (indent === 4 && stack.length === 2 && stack[0].key === 'jobs' && stack[0].indent === 0 && stack[1].indent === 2));
    if (key === 'concurrency' && eligible) {
      if (stack.at(-1)?.concurrency || (indent === 0 && outside.topConcurrency)) throw new Error('duplicate concurrency mapping');
      if (indent === 0) outside.topConcurrency = true; else stack.at(-1).concurrency = true;
      if (value && !value.startsWith('#')) { unsupported = true; outside.push(line); continue; }
      const seen = new Set();
      let j = i + 1;
      for (; j < lines.length; j++) {
        const raw = lines[j].replace(/\r?\n$/, '');
        if (!raw.trim()) break;
        const depth = raw.match(/^ */)[0].length;
        if (depth <= indent) break;
        if (/^\s*#/.test(raw)) { unsupported = true; continue; }
        const field = raw.slice(depth).match(/^(group|queue|cancel-in-progress): *(.*)$/);
        if (depth !== indent + 2 || !field) { unsupported = true; continue; }
        if (seen.has(field[1])) throw new Error('duplicate concurrency field');
        seen.add(field[1]);
        const v = scalar(field[2]);
        if (v === null) {
          if (!field[2].trim()) throw new Error('invalid concurrency scalar');
          if (!/^["'\[\]{},&*!|>@`%?:-]/.test(field[2]) && /:(?:\s|$)/.test(field[2])) throw new Error('invalid concurrency scalar');
          unsupported = true; continue;
        }
        if (field[1] === 'group' && (!v.trim() || nonString.test(field[2].trim()))) throw new Error('invalid concurrency group');
        if (field[1] === 'queue' && !['single', 'max'].includes(v)) throw new Error('invalid concurrency queue');
        if (field[1] === 'cancel-in-progress' && !['true', 'false'].includes(field[2]) && !/^\$\{\{.+\}\}$/.test(v)) throw new Error('invalid concurrency cancel-in-progress');
      }
      if (!seen.has('group')) throw new Error('concurrency mapping requires group');
      i = j - 1;
      continue;
    }
    // Reject YAML reference/tag features outside scalars, preserving all bytes.
    if (/^[|>][+-]?[1-9]?(?:\s+#.*)?$/.test(value)) blockIndent = indent + (sequence ? 2 : 0);
    else if (!value || value.startsWith('#')) { if (!sequence) stack.push({ key, indent }); }
    else if (scalar(value) === null) unsupported = true;
    outside.push(line);
  }
  return { text: outside.join(''), unsupported };
}
export function schedulingOnly(before, after) {
  const a = mask(before), b = mask(after);
  return !a.unsupported && !b.unsupported && a.text === b.text;
}
