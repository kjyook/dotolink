// Private projections for one validator invocation. These are parsing results,
// never cached validation/approval decisions. Raw-byte checks remain in callers.
import { readFileSync, writeFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
const joined = lines => lines.map(line => `${line}\n`).join('');

function section(text, heading) {
  const lines = text.split(/\r?\n/);
  const output = [];
  let inside = false;
  let fence = null;
  for (const line of lines) {
    if (fence) {
      if (inside) output.push(line);
      const closing = new RegExp(`^ {0,3}${fence.char}{${fence.length},}[ \\t]*$`);
      if (closing.test(line)) fence = null;
      continue;
    }
    const opening = line.match(/^ {0,3}(`{3,}|~{3,})/);
    if (opening) {
      if (inside) output.push(line);
      fence = {char: opening[1][0], length: opening[1].length};
      continue;
    }
    if (!inside) {
      if (line === heading) inside = true;
      continue;
    }
    if (/^ {0,3}##(?:[ \t]+|$)/.test(line)) break;
    output.push(line);
  }
  return joined(output);
}

function headings(text) {
  const lines = text.split(/\r?\n/);
  const output = [];
  let fence = null;
  for (const line of lines) {
    if (fence) {
      const closing = new RegExp(`^ {0,3}${fence.char}{${fence.length},}[ \\t]*$`);
      if (closing.test(line)) fence = null;
      continue;
    }
    const opening = line.match(/^ {0,3}(`{3,}|~{3,})/);
    if (opening) {
      fence = {char: opening[1][0], length: opening[1].length};
      continue;
    }
    const topLevelAtx = /^ {0,3}(#{1,6})(?:[ \t]+|$)/;
    const containerAtx = /^ {0,3}(?:(?:> ?)|(?:[-+*] +)|(?:\d+[.)] +))+(#{1,6})(?:[ \t]+|$)/;
    const setextOrBreak = /^ {0,3}(?:> ?)*(?:-+|=+)[ \t]*$/;
    if (/<h[1-6](?:[ \t>])/i.test(line)) {
      output.push('__RAW_HTML_HEADING__');
    } else if (containerAtx.test(line)) {
      output.push('__CONTAINER_HEADING__');
    } else if (setextOrBreak.test(line)) {
      output.push('__SETEXT_HEADING_OR_THEMATIC_BREAK__');
    } else if (topLevelAtx.test(line)) {
      output.push(line);
    }
  }
  return joined(output);
}

function payload(text, heading) {
  const lines = text.split('\n');
  const output = [];
  let inside = false;
  let found = false;
  let fence = null;

  function openingFence(line) {
    const match = line.match(/^ {0,3}(`{3,}|~{3,})(.*)$/);
    return match ? {char: match[1][0], length: match[1].length} : null;
  }

  function isClosingFence(line, open) {
    const escaped = open.char === '`' ? '`' : '~';
    return new RegExp(`^ {0,3}${escaped}{${open.length},}[ \\t]*$`).test(line);
  }

  function isDelimiterCandidate(line) {
    return /^ {0,3}(?:`{3,}|~{3,})/.test(line);
  }

  for (const line of lines) {
    if (fence) {
      if (isClosingFence(line, fence)) {
        fence = null;
        continue;
      }
      if (isDelimiterCandidate(line)) return {content: joined(output), status: 2};
      if (inside) output.push(line);
      continue;
    }

    if (/^ {0,3}##(?:[ \\t]+|$)/.test(line)) {
      if (inside) break;
      if (line === heading) {
        inside = true;
        found = true;
      }
      continue;
    }

    const opening = openingFence(line);
    if (opening) {
      fence = opening;
      continue;
    }
    if (inside) output.push(line);
  }

  if (fence || !found) return {content: joined(output), status: 2};
  return {content: joined(output), status: 0};
}

function isoTimestamp(value) {
  const match = value.match(/^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})(?:\.\d+)?(Z|[+-]\d{2}:\d{2})$/);
  if (!match) return false;
  const [, yearText, monthText, dayText, hourText, minuteText, secondText, zone] = match;
  const year = Number(yearText);
  const month = Number(monthText);
  const day = Number(dayText);
  const hour = Number(hourText);
  const minute = Number(minuteText);
  const second = Number(secondText);
  const maxDay = month >= 1 && month <= 12 ? new Date(Date.UTC(year, month, 0)).getUTCDate() : 0;
  if (year < 1000 || day < 1 || day > maxDay || hour > 23 || minute > 59 || second > 59) return false;
  if (zone !== 'Z') {
    const [zoneHour, zoneMinute] = zone.slice(1).split(':').map(Number);
    if (zoneHour > 23 || zoneMinute > 59) return false;
  }
  if (Number.isNaN(Date.parse(value))) return false;
  return true;
}

// Only generated numeric names are used for document-derived keys. NUL-delimited
// indices are data, not shell source, and payloads stay byte streams (including NUL).
const [file, directory] = process.argv.slice(2);
const bytes = readFileSync(file);
const text = bytes.toString('utf8');
// Preserve the executing platform's awk semantics (notably metadata NUL handling).
// Batch all first metadata fields in one read instead of spawning awk per lookup.
writeFileSync(`${directory}/source`, bytes);
const count = execFileSync('awk', [`
  BEGIN { directory = ENVIRON["PINPOP_DOCUMENT_PROJECTION_DIRECTORY"]; count = 0 }
  /^## / { exit }
  {
    separator = index($0, ": ")
    if (separator > 0) {
      key = substr($0, 1, separator - 1)
      if (!(key in seen)) {
        seen[key] = 1
        keyFile = directory "/key-" count
        valueFile = directory "/value-" count
        printf "%s", key >keyFile
        print substr($0, separator + 2) >valueFile
        close(keyFile); close(valueFile); count++
      }
    }
  }
  END { print count }
`, `${directory}/source`], {encoding: 'utf8', env: {...process.env, PINPOP_DOCUMENT_PROJECTION_DIRECTORY: directory}});
if (!/^(0|[1-9][0-9]*)\n$/.test(count)) throw new Error('invalid metadata projection');
const fields = new Map(Array.from({length: Number(count)}, (_, number) => [
  readFileSync(`${directory}/key-${number}`, 'utf8'), readFileSync(`${directory}/value-${number}`),
]));
function save(kind, entries) {
  let index = '', number = 0;
  for (const [key, value] of entries) {
    if (key.includes('\0')) continue;
    index += `${key}\0${number}\0`;
    writeFileSync(`${directory}/${kind}-${number++}`, value);
  }
  writeFileSync(`${directory}/${kind}.index`, index);
}
writeFileSync(`${directory}/headings`, headings(text));
save('field', fields);
const keys = [...new Set(text.split(/\r?\n/).filter(line => /^ {0,3}##(?:[ \t]+|$)/.test(line)))];
save('section', keys.map(key => [key, section(text, key)]));
const payloads = keys.map(key => [key, payload(text, key)]);
save('payload', payloads.map(([key, value]) => [key, value.content]));
save('status', payloads.map(([key, value]) => [key, String(value.status)]));
const times = [...new Set([...fields.values()].map(value => value.toString('utf8').replace(/\n+$/, '')))]
  .filter(value => !value.includes('\0'))
  .map(value => `${value}\0${isoTimestamp(value) ? 1 : 0}\0${Date.parse(value)}\0`).join('');
writeFileSync(`${directory}/times`, times);
process.stdout.write('document-projection-v1\n');
