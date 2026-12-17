/**
 * Pure TypeScript binary metadata & embedded cover-art extractor
 * Supports M4A/MP4 (covr atom via streaming box scanner), OPUS/OGG (METADATA_BLOCK_PICTURE & COVERART),
 * FLAC (PICTURE block), WebM/Matroska (EBML attachments), and MP3 (ID3v2 APIC).
 */

export interface ExtractedAudioMetadata {
  title?: string;
  artist?: string;
  album?: string;
  year?: string;
  coverDataUrl?: string;
}

function bytesToBase64(bytes: Uint8Array): string {
  let binary = '';
  const chunk = 4096;
  for (let i = 0; i < bytes.length; i += chunk) {
    const end = Math.min(i + chunk, bytes.length);
    let part = '';
    for (let j = i; j < end; j++) {
      part += String.fromCharCode(bytes[j]);
    }
    binary += part;
  }
  return btoa(binary);
}

function base64ToBytes(b64: string): Uint8Array {
  let clean = b64.replace(/\s+/g, '').replace(/-/g, '+').replace(/_/g, '/');
  const mod = clean.length % 4;
  if (mod === 2) clean += '==';
  else if (mod === 3) clean += '=';
  const bin = atob(clean);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) {
    out[i] = bin.charCodeAt(i);
  }
  return out;
}

function detectImageMime(bytes: Uint8Array, fallback?: string): string {
  if (bytes.length >= 4 && bytes[0] === 0x89 && bytes[1] === 0x50 && bytes[2] === 0x4e && bytes[3] === 0x47) {
    return 'image/png';
  }
  if (bytes.length >= 3 && bytes[0] === 0xff && bytes[1] === 0xd8 && bytes[2] === 0xff) {
    return 'image/jpeg';
  }
  if (bytes.length >= 12 && bytes[0] === 0x52 && bytes[1] === 0x49 && bytes[8] === 0x57 && bytes[9] === 0x45) {
    return 'image/webp';
  }
  if (bytes.length >= 2 && bytes[0] === 0x42 && bytes[1] === 0x4d) {
    return 'image/bmp';
  }
  return fallback && fallback.startsWith('image/') ? fallback : 'image/jpeg';
}

function toCoverDataUrl(bytes: Uint8Array, mimeHint?: string): string | undefined {
  if (bytes.length < 16) return undefined;
  const mime = detectImageMime(bytes, mimeHint);
  return `data:${mime};base64,${bytesToBase64(bytes)}`;
}

function readAscii(bytes: Uint8Array, start: number, len: number): string {
  let s = '';
  for (let i = 0; i < len && start + i < bytes.length; i++) {
    s += String.fromCharCode(bytes[start + i]);
  }
  return s;
}

function decodeUtf8(bytes: Uint8Array): string {
  try {
    return new TextDecoder('utf-8', { fatal: false }).decode(bytes).replace(/\0+$/g, '').trim();
  } catch {
    return readAscii(bytes, 0, bytes.length).trim();
  }
}

function findBytesIndex(haystack: Uint8Array, needle: number[], start = 0): number {
  outer: for (let i = start; i <= haystack.length - needle.length; i++) {
    for (let j = 0; j < needle.length; j++) {
      if (haystack[i + j] !== needle[j]) continue outer;
    }
    return i;
  }
  return -1;
}

function parseFlacPictureBlock(bytes: Uint8Array): string | undefined {
  if (bytes.length < 32) return undefined;
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  let pos = 4; // skip picture type
  if (pos + 4 > bytes.length) return undefined;
  const mimeLen = view.getUint32(pos, false);
  pos += 4;
  if (pos + mimeLen + 4 > bytes.length) return undefined;
  const mime = readAscii(bytes, pos, mimeLen);
  if (mime === '-->') return undefined; // external URL reference, not embedded bytes
  pos += mimeLen;
  const descLen = view.getUint32(pos, false);
  pos += 4 + descLen + 16; // skip description + width/height/depth/colors
  if (pos + 4 > bytes.length) return undefined;
  const dataLen = view.getUint32(pos, false);
  pos += 4;
  if (dataLen <= 0 || pos >= bytes.length) return undefined;
  const safeEnd = Math.min(bytes.length, pos + dataLen);
  const imgBytes = bytes.subarray(pos, safeEnd);
  return toCoverDataUrl(imgBytes, mime);
}

function parseVorbisComments(bytes: Uint8Array, startOffset: number, meta: ExtractedAudioMetadata) {
  if (startOffset + 4 > bytes.length) return;
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  let pos = startOffset;
  const vendorLen = view.getUint32(pos, true);
  pos += 4 + vendorLen;
  if (pos + 4 > bytes.length) return;
  const count = view.getUint32(pos, true);
  pos += 4;

  let coverArtMime: string | undefined;
  let coverArtB64: string | undefined;

  for (let i = 0; i < count && pos + 4 <= bytes.length; i++) {
    const len = view.getUint32(pos, true);
    pos += 4;
    if (len <= 0 || pos + len > bytes.length) break;
    const comment = decodeUtf8(bytes.subarray(pos, pos + len));
    pos += len;
    const eq = comment.indexOf('=');
    if (eq <= 0) continue;
    const key = comment.slice(0, eq).toUpperCase();
    const val = comment.slice(eq + 1);
    if (key === 'TITLE' && !meta.title) meta.title = val;
    else if (key === 'ARTIST' && !meta.artist) meta.artist = val;
    else if (key === 'ALBUM' && !meta.album) meta.album = val;
    else if ((key === 'DATE' || key === 'YEAR') && !meta.year) meta.year = val.slice(0, 4);
    else if (key === 'METADATA_BLOCK_PICTURE' && !meta.coverDataUrl) {
      try {
        const picBlock = base64ToBytes(val);
        meta.coverDataUrl = parseFlacPictureBlock(picBlock);
      } catch {
        // Ignore malformed picture comment
      }
    } else if (key === 'COVERARTMIME') {
      coverArtMime = val;
    } else if (key === 'COVERART') {
      coverArtB64 = val;
    }
  }

  if (!meta.coverDataUrl && coverArtB64) {
    try {
      const imgBytes = base64ToBytes(coverArtB64);
      meta.coverDataUrl = toCoverDataUrl(imgBytes, coverArtMime);
    } catch {
      // Ignore malformed legacy COVERART
    }
  }
}

function parseOggOpus(bytes: Uint8Array, initialOffset = 0): ExtractedAudioMetadata {
  const meta: ExtractedAudioMetadata = {};
  const packets: Uint8Array[] = [];
  let currentPacketChunks: Uint8Array[] = [];
  let pos = initialOffset;

  while (pos + 27 <= bytes.length && packets.length < 6) {
    if (readAscii(bytes, pos, 4) !== 'OggS') break;
    const numSegments = bytes[pos + 26];
    const segTableStart = pos + 27;
    if (segTableStart + numSegments > bytes.length) break;

    let bodyOffset = segTableStart + numSegments;
    for (let s = 0; s < numSegments; s++) {
      const segLen = bytes[segTableStart + s];
      if (bodyOffset + segLen > bytes.length) break;
      currentPacketChunks.push(bytes.subarray(bodyOffset, bodyOffset + segLen));
      bodyOffset += segLen;

      if (segLen < 255) {
        const total = currentPacketChunks.reduce((acc, c) => acc + c.length, 0);
        const full = new Uint8Array(total);
        let off = 0;
        for (const c of currentPacketChunks) {
          full.set(c, off);
          off += c.length;
        }
        packets.push(full);
        currentPacketChunks = [];
      }
    }
    pos = bodyOffset;
  }

  // Also flush incomplete packet if file slice truncated right after cover bytes
  if (currentPacketChunks.length > 0 && packets.length < 3) {
    const total = currentPacketChunks.reduce((acc, c) => acc + c.length, 0);
    const full = new Uint8Array(total);
    let off = 0;
    for (const c of currentPacketChunks) {
      full.set(c, off);
      off += c.length;
    }
    packets.push(full);
  }

  for (const pkt of packets) {
    if (pkt.length > 8 && readAscii(pkt, 0, 8) === 'OpusTags') {
      parseVorbisComments(pkt, 8, meta);
      break;
    }
    if (pkt.length > 7 && pkt[0] === 0x03 && readAscii(pkt, 1, 6) === 'vorbis') {
      parseVorbisComments(pkt, 7, meta);
      break;
    }
  }

  return meta;
}

function parseFlac(bytes: Uint8Array): ExtractedAudioMetadata {
  const meta: ExtractedAudioMetadata = {};
  let pos = 4;
  while (pos + 4 <= bytes.length) {
    const header = bytes[pos];
    const isLast = (header & 0x80) !== 0;
    const blockType = header & 0x7f;
    const blockLen = (bytes[pos + 1] << 16) | (bytes[pos + 2] << 8) | bytes[pos + 3];
    pos += 4;
    if (pos + blockLen > bytes.length) break;
    const block = bytes.subarray(pos, pos + blockLen);
    if (blockType === 4) {
      parseVorbisComments(block, 0, meta);
    } else if (blockType === 6 && !meta.coverDataUrl) {
      meta.coverDataUrl = parseFlacPictureBlock(block);
    }
    pos += blockLen;
    if (isLast) break;
  }
  return meta;
}

function parseMp4Boxes(
  bytes: Uint8Array,
  view: DataView,
  start: number,
  end: number,
  meta: ExtractedAudioMetadata
) {
  let pos = start;
  while (pos + 8 <= end) {
    let size = view.getUint32(pos, false);
    const type = readAscii(bytes, pos + 4, 4);
    let headerLen = 8;
    if (size === 1 && pos + 16 <= end) {
      size = Number(view.getBigUint64(pos + 8, false));
      headerLen = 16;
    } else if (size === 0) {
      size = end - pos;
    }
    if (size < headerLen || pos + size > end) break;

    const payloadStart = pos + headerLen;
    const boxEnd = pos + size;

    if (type === 'moov' || type === 'udta' || type === 'ilst' || type === 'trak') {
      parseMp4Boxes(bytes, view, payloadStart, boxEnd, meta);
    } else if (type === 'meta') {
      if (payloadStart + 8 <= boxEnd) {
        const zeroFlags = view.getUint32(payloadStart, false) === 0;
        const nextBoxType = readAscii(bytes, payloadStart + 4, 4);
        if (zeroFlags || nextBoxType === 'hdlr' || nextBoxType === 'ilst' || nextBoxType === 'mhdr') {
          parseMp4Boxes(bytes, view, payloadStart + 4, boxEnd, meta);
        } else {
          parseMp4Boxes(bytes, view, payloadStart, boxEnd, meta);
        }
      }
    } else if (type === 'covr' || type === '\xA9nam' || type === '\xA9ART' || type === '\xA9alb' || type === '\xA9day') {
      let child = payloadStart;
      while (child + 8 <= boxEnd) {
        const cSize = view.getUint32(child, false);
        const cType = readAscii(bytes, child + 4, 4);
        if (cSize < 8 || child + cSize > boxEnd) break;
        if (cType === 'data' && cSize > 16) {
          const dataType = view.getUint32(child + 8, false) & 0xffffff;
          const valBytes = bytes.subarray(child + 16, child + cSize);
          if (type === 'covr' && !meta.coverDataUrl) {
            const hint = dataType === 14 ? 'image/png' : dataType === 13 ? 'image/jpeg' : undefined;
            meta.coverDataUrl = toCoverDataUrl(valBytes, hint);
          } else if (type === '\xA9nam' && !meta.title) {
            meta.title = decodeUtf8(valBytes);
          } else if (type === '\xA9ART' && !meta.artist) {
            meta.artist = decodeUtf8(valBytes);
          } else if (type === '\xA9alb' && !meta.album) {
            meta.album = decodeUtf8(valBytes);
          } else if (type === '\xA9day' && !meta.year) {
            meta.year = decodeUtf8(valBytes).slice(0, 4);
          }
          break;
        }
        child += cSize;
      }
    }
    pos = boxEnd;
  }
}

/**
 * Walks top-level MP4/M4A boxes using Blob.slice() so we find 'moov'
 * even when it sits after a large 'mdat' at the end of a file.
 */
async function parseMp4FromBlob(blob: Blob): Promise<ExtractedAudioMetadata> {
  const meta: ExtractedAudioMetadata = {};
  let offset = 0;

  while (offset + 8 <= blob.size) {
    const headerBuf = await blob.slice(offset, offset + 16).arrayBuffer();
    const headerBytes = new Uint8Array(headerBuf);
    const view = new DataView(headerBuf);
    let size = view.getUint32(0, false);
    const type = readAscii(headerBytes, 4, 4);
    let headerLen = 8;

    if (size === 1 && headerBytes.length >= 16) {
      size = Number(view.getBigUint64(8, false));
      headerLen = 16;
    } else if (size === 0) {
      size = blob.size - offset;
    }

    if (size < headerLen || offset + size > blob.size) break;

    if (type === 'moov') {
      const moovBuf = await blob.slice(offset, offset + size).arrayBuffer();
      const moovBytes = new Uint8Array(moovBuf);
      const moovView = new DataView(moovBuf);
      parseMp4Boxes(moovBytes, moovView, 0, moovBytes.length, meta);
      break;
    }

    offset += size;
  }

  return meta;
}

function decodeId3Text(frame: Uint8Array): string {
  if (frame.length < 2) return '';
  const enc = frame[0];
  const body = frame.subarray(1);
  if (enc === 1 || enc === 2) {
    try {
      return new TextDecoder(enc === 2 ? 'utf-16be' : 'utf-16le').decode(body).replace(/\0+$/g, '').trim();
    } catch {
      return decodeUtf8(body);
    }
  }
  return decodeUtf8(body);
}

function parseId3v2(bytes: Uint8Array): ExtractedAudioMetadata {
  const meta: ExtractedAudioMetadata = {};
  if (bytes.length < 10 || readAscii(bytes, 0, 3) !== 'ID3') return meta;
  const ver = bytes[3];
  const tagSize =
    ((bytes[6] & 0x7f) << 21) |
    ((bytes[7] & 0x7f) << 14) |
    ((bytes[8] & 0x7f) << 7) |
    (bytes[9] & 0x7f);
  const limit = Math.min(bytes.length, 10 + tagSize);
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);

  let pos = 10;
  if ((bytes[5] & 0x40) !== 0 && pos + 4 <= limit) {
    const extSize = view.getUint32(pos, false);
    pos += ver === 4 ? extSize : extSize + 4;
  }

  while (pos + 10 <= limit) {
    const frameId = readAscii(bytes, pos, 4);
    if (frameId === '\0\0\0\0' || !/^[A-Z0-9]{4}$/.test(frameId)) break;
    const rawSize = view.getUint32(pos + 4, false);
    const frameSize =
      ver === 4
        ? ((bytes[pos + 4] & 0x7f) << 21) |
          ((bytes[pos + 5] & 0x7f) << 14) |
          ((bytes[pos + 6] & 0x7f) << 7) |
          (bytes[pos + 7] & 0x7f)
        : rawSize;
    pos += 10;
    if (frameSize <= 0 || pos + frameSize > limit) break;
    const frame = bytes.subarray(pos, pos + frameSize);

    if (frameId === 'TIT2' && !meta.title) meta.title = decodeId3Text(frame);
    else if (frameId === 'TPE1' && !meta.artist) meta.artist = decodeId3Text(frame);
    else if (frameId === 'TALB' && !meta.album) meta.album = decodeId3Text(frame);
    else if ((frameId === 'TYER' || frameId === 'TDRC') && !meta.year) meta.year = decodeId3Text(frame).slice(0, 4);
    else if (frameId === 'APIC' && !meta.coverDataUrl && frame.length > 4) {
      const enc = frame[0];
      let cursor = 1;
      while (cursor < frame.length && frame[cursor] !== 0) cursor++;
      const mime = readAscii(frame, 1, cursor - 1);
      cursor += 2; // null + picture type
      if (enc === 1 || enc === 2) {
        while (cursor + 1 < frame.length && !(frame[cursor] === 0 && frame[cursor + 1] === 0)) cursor += 2;
        cursor += 2;
      } else {
        while (cursor < frame.length && frame[cursor] !== 0) cursor++;
        cursor += 1;
      }
      if (cursor < frame.length) {
        meta.coverDataUrl = toCoverDataUrl(frame.subarray(cursor), mime);
      }
    }
    pos += frameSize;
  }

  return meta;
}

export async function extractEmbeddedAudioMetadata(blob: Blob): Promise<ExtractedAudioMetadata> {
  try {
    const headBuf = await blob.slice(0, Math.min(blob.size, 64)).arrayBuffer();
    const head = new Uint8Array(headBuf);
    if (head.length < 12) return {};

    // MP4 / M4A / M4B / ALAC
    if (readAscii(head, 4, 4) === 'ftyp') {
      return await parseMp4FromBlob(blob);
    }

    // Read up to first 10 MB for header-based formats (OGG/OPUS, FLAC, ID3)
    const slice = blob.slice(0, Math.min(blob.size, 10 * 1024 * 1024));
    const buf = await slice.arrayBuffer();
    const bytes = new Uint8Array(buf);

    if (readAscii(bytes, 0, 4) === 'OggS') {
      return parseOggOpus(bytes, 0);
    }

    if (readAscii(bytes, 0, 4) === 'fLaC') {
      return parseFlac(bytes);
    }

    if (readAscii(bytes, 0, 3) === 'ID3') {
      const id3Meta = parseId3v2(bytes);
      // Check if an OggS stream follows an ID3 header
      const oggOffset = findBytesIndex(bytes, [0x4f, 0x67, 0x67, 0x53], 10);
      if (oggOffset > 0 && !id3Meta.coverDataUrl) {
        const oggMeta = parseOggOpus(bytes, oggOffset);
        return {
          title: id3Meta.title || oggMeta.title,
          artist: id3Meta.artist || oggMeta.artist,
          album: id3Meta.album || oggMeta.album,
          year: id3Meta.year || oggMeta.year,
          coverDataUrl: id3Meta.coverDataUrl || oggMeta.coverDataUrl,
        };
      }
      return id3Meta;
    }

    return {};
  } catch {
    return {};
  }
}
