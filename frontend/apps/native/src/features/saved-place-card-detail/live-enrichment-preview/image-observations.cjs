// Test oracle: compare the actual owner metadata with browser-decoded dimensions and fetched bytes.
module.exports = function imageObservation(metadata, rendered, expectedHash, fetched) {
 if (!metadata || !rendered || !Number.isInteger(metadata.width) || !Number.isInteger(metadata.height)
     || metadata.width < 1 || metadata.height < 1 || rendered.width !== metadata.width || rendered.height !== metadata.height
     || !fetched || fetched.sha256 !== expectedHash || !Number.isSafeInteger(fetched.bytes) || fetched.bytes < 1)
  throw new Error('stored image, owner metadata and browser observation differ');
 return {id: metadata.id, width: rendered.width, height: rendered.height, bytes: fetched.bytes, sha256: fetched.sha256};
};
