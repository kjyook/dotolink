import observe from './image-observations.cjs';
import {describe, expect, it} from 'vitest';
const metadata = {id: 'stored-own-photo', width: 640, height: 480};
const rendered = {width: 640, height: 480};
const hash = 'a'.repeat(64), fetched = {sha256: hash, bytes: 8718};
describe('actual image observation oracle', () => {
 it('records actual decoded dimensions and bytes after equality checks', () => expect(observe(metadata, rendered, hash, fetched)).toEqual({...metadata, ...fetched}));
 it.each([{...metadata, width: 641}, {...metadata, height: 481}, null])('rejects missing or incorrectly positive owner dimensions %j', value => {
  expect(() => observe(value, rendered, hash, fetched)).toThrow('differ');
 });
 it('rejects fetched bytes with a different content hash', () => expect(() => observe(metadata, rendered, hash, {...fetched, sha256: 'b'.repeat(64)})).toThrow('differ'));
 it('rejects absent browser decoding or empty fetched bytes', () => {
  expect(() => observe(metadata, null, hash, fetched)).toThrow('differ');
  expect(() => observe(metadata, rendered, hash, {...fetched, bytes: 0})).toThrow('differ');
 });
});
