import { Track } from '../types/audio';
import { extractEmbeddedAudioMetadata } from './embeddedMetadata';

const DB_NAME = 'klangwerk84_library';
const STORE_NAME = 'custom_tracks';
const DEFAULT_LOCAL_COVER = '/src/assets/images/cover_chrome_horizon_1796825549529.jpg';

interface StoredTrackRecord {
  id: string;
  title: string;
  artist: string;
  album: string;
  year: string;
  duration: number;
  blob: Blob;
  mimeType: string;
  fileExt?: string;
  coverDataUrl?: string;
  addedAt: number;
}

export interface ImportableAudioInput {
  name: string;
  type: string;
  blob: Blob;
  title?: string;
  artist?: string;
  album?: string;
  year?: string;
  duration?: number;
  coverDataUrl?: string;
}

function openDb(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const req = indexedDB.open(DB_NAME, 1);
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains(STORE_NAME)) {
        db.createObjectStore(STORE_NAME, { keyPath: 'id' });
      }
    };
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
}

function getAudioDurationFromBlob(blob: Blob): Promise<number> {
  return new Promise((resolve) => {
    const url = URL.createObjectURL(blob);
    const audio = new Audio();
    audio.preload = 'metadata';
    const timer = window.setTimeout(() => {
      URL.revokeObjectURL(url);
      resolve(180);
    }, 3500);
    audio.onloadedmetadata = () => {
      window.clearTimeout(timer);
      const d = Number.isFinite(audio.duration) ? audio.duration : 180;
      URL.revokeObjectURL(url);
      resolve(Math.round(d));
    };
    audio.onerror = () => {
      window.clearTimeout(timer);
      URL.revokeObjectURL(url);
      resolve(180);
    };
    audio.src = url;
  });
}

function parseFilenameMetadata(filename: string): { title: string; artist: string } {
  const base = filename.replace(/\.[^/.]+$/, '').replace(/_/g, ' ').trim();
  const parts = base.split(/\s+-\s+/);
  if (parts.length >= 2) {
    return {
      artist: parts[0].trim(),
      title: parts.slice(1).join(' - ').trim(),
    };
  }
  return {
    artist: 'Cinta Personal',
    title: base || 'Pista sin título',
  };
}

const AUDIO_EXT_REGEX =
  /\.(mp3|m4a|m4b|m4p|mp4|aac|adts|ogg|oga|opus|flac|wav|wave|webm|weba|mka|wma|aiff|aif|aifc|caf|amr|3gp|3gpp|alac|ac3|eac3)$/i;

const NON_AUDIO_EXT_REGEX =
  /\.(jpg|jpeg|png|gif|webp|bmp|svg|pdf|txt|doc|docx|zip|rar|7z|apk|json|xml|html)$/i;

const AUDIO_MIME_EXT_MAP: Record<string, string> = {
  mp3: 'audio/mpeg',
  m4a: 'audio/mp4',
  m4b: 'audio/mp4',
  m4p: 'audio/mp4',
  mp4: 'audio/mp4',
  aac: 'audio/aac',
  adts: 'audio/aac',
  ogg: 'audio/ogg',
  oga: 'audio/ogg',
  opus: 'audio/ogg; codecs=opus',
  flac: 'audio/flac',
  wav: 'audio/wav',
  wave: 'audio/wav',
  webm: 'audio/webm',
  weba: 'audio/webm',
  mka: 'audio/x-matroska',
  wma: 'audio/x-ms-wma',
  aiff: 'audio/aiff',
  aif: 'audio/aiff',
  aifc: 'audio/aiff',
  caf: 'audio/x-caf',
  amr: 'audio/amr',
  '3gp': 'audio/3gpp',
  '3gpp': 'audio/3gpp',
};

function isSupportedAudioFile(name: string, type: string): boolean {
  const mime = (type || '').toLowerCase();
  if (
    mime.startsWith('audio/') ||
    mime === 'application/ogg' ||
    mime === 'application/x-ogg'
  ) {
    return true;
  }
  if (AUDIO_EXT_REGEX.test(name)) {
    return true;
  }
  if ((!mime || mime === 'application/octet-stream' || mime === 'video/mp4') && !NON_AUDIO_EXT_REGEX.test(name)) {
    return true;
  }
  return false;
}

function getExtensionUpper(filename: string, mime: string): string {
  const match = filename.match(/\.([^/.]+)$/);
  if (match) return match[1].toUpperCase();
  const lowerMime = mime.toLowerCase();
  if (lowerMime.includes('mp4') || lowerMime.includes('m4a')) return 'M4A';
  if (lowerMime.includes('mpeg')) return 'MP3';
  if (lowerMime.includes('flac')) return 'FLAC';
  if (lowerMime.includes('opus')) return 'OPUS';
  if (lowerMime.includes('ogg')) return 'OGG';
  if (lowerMime.includes('wav')) return 'WAV';
  if (lowerMime.includes('aac')) return 'AAC';
  return 'AUDIO';
}

export async function saveLocalAudioFiles(files: FileList | File[] | ImportableAudioInput[]): Promise<Track[]> {
  let db: IDBDatabase | null = null;
  try {
    db = await openDb();
  } catch {
    db = null;
  }

  const created: Track[] = [];
  const list: Array<File | ImportableAudioInput> =
    files instanceof FileList ? Array.from(files) : files;

  for (const item of list) {
    const rawName = item.name || 'Pista local';
    const rawType = item.type || '';
    const isFile = item instanceof File;
    const sourceBlob: Blob = isFile ? item : item.blob;
    const nativeMeta = isFile ? undefined : item;

    if (!isSupportedAudioFile(rawName, rawType)) {
      continue;
    }

    const fallback = parseFilenameMetadata(rawName);
    const ext = getExtensionUpper(rawName, rawType);
    const inferredMime =
      rawType && rawType !== 'application/octet-stream'
        ? rawType
        : AUDIO_MIME_EXT_MAP[ext.toLowerCase()] || 'audio/mpeg';

    let cleanBlob: Blob = sourceBlob;
    try {
      const arrayBuf = await sourceBlob.arrayBuffer();
      if (arrayBuf.byteLength === 0) {
        continue;
      }
      cleanBlob = new Blob([arrayBuf], { type: inferredMime });
    } catch {
      cleanBlob = sourceBlob.slice(0, sourceBlob.size, inferredMime);
    }

    // Use native Android MediaMetadataRetriever metadata if present, and fill any missing fields/cover via binary parser
    const needsBinaryFallback =
      !nativeMeta?.coverDataUrl || !nativeMeta?.title || !nativeMeta?.artist;
    const parsedMeta = needsBinaryFallback ? await extractEmbeddedAudioMetadata(cleanBlob) : {};

    const title = nativeMeta?.title || parsedMeta.title || fallback.title;
    const artist = nativeMeta?.artist || parsedMeta.artist || fallback.artist;
    const album = nativeMeta?.album || parsedMeta.album || `Biblioteca Local · ${ext}`;
    const year = nativeMeta?.year || parsedMeta.year || ext;
    const coverDataUrl = nativeMeta?.coverDataUrl || parsedMeta.coverDataUrl;
    const duration = nativeMeta?.duration ?? (await getAudioDurationFromBlob(cleanBlob));

    const id = `local-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;

    const record: StoredTrackRecord = {
      id,
      title,
      artist,
      album,
      year,
      duration,
      blob: cleanBlob,
      mimeType: inferredMime,
      fileExt: ext,
      coverDataUrl,
      addedAt: Date.now(),
    };

    if (db) {
      try {
        await new Promise<void>((resolve, reject) => {
          const tx = db!.transaction(STORE_NAME, 'readwrite');
          tx.objectStore(STORE_NAME).put(record);
          tx.oncomplete = () => resolve();
          tx.onerror = () => reject(tx.error);
        });
      } catch {
        // Still allow in-memory playback even if IndexedDB quota is exceeded
      }
    }

    created.push({
      id,
      title,
      artist,
      album,
      year,
      tapeType: 'HI-FI DIGITAL',
      fileExt: ext,
      duration,
      coverUrl: coverDataUrl || DEFAULT_LOCAL_COVER,
      audioUrl: URL.createObjectURL(cleanBlob),
      isCustom: true,
    });
  }

  db?.close();
  return created;
}

export async function loadSavedLocalTracks(): Promise<Track[]> {
  if (typeof indexedDB === 'undefined') return [];
  try {
    const db = await openDb();
    const records = await new Promise<StoredTrackRecord[]>((resolve, reject) => {
      const tx = db.transaction(STORE_NAME, 'readonly');
      const req = tx.objectStore(STORE_NAME).getAll();
      req.onsuccess = () => resolve((req.result as StoredTrackRecord[]) || []);
      req.onerror = () => reject(req.error);
    });

    const loaded: Track[] = [];
    const sorted = records.sort((a, b) => a.addedAt - b.addedAt);
    for (const rec of sorted) {
      const typedBlob = rec.blob.type
        ? rec.blob
        : rec.blob.slice(0, rec.blob.size, rec.mimeType || 'audio/mpeg');

      let coverUrl = rec.coverDataUrl;
      let title = rec.title;
      let artist = rec.artist;
      let album = rec.album;
      let year = rec.year;

      if (!coverUrl) {
        const extracted = await extractEmbeddedAudioMetadata(typedBlob);
        if (extracted.coverDataUrl || extracted.title || extracted.artist) {
          coverUrl = extracted.coverDataUrl || coverUrl;
          title = extracted.title || title;
          artist = extracted.artist || artist;
          album = extracted.album || album;
          year = extracted.year || year;

          try {
            const writeTx = db.transaction(STORE_NAME, 'readwrite');
            writeTx.objectStore(STORE_NAME).put({
              ...rec,
              title,
              artist,
              album,
              year,
              coverDataUrl: coverUrl,
            });
          } catch {
            // Ignore cache update failure
          }
        }
      }

      loaded.push({
        id: rec.id,
        title,
        artist,
        album,
        year,
        tapeType: 'HI-FI DIGITAL',
        fileExt: rec.fileExt || getExtensionUpper('', rec.mimeType || ''),
        duration: rec.duration,
        coverUrl: coverUrl || DEFAULT_LOCAL_COVER,
        audioUrl: URL.createObjectURL(typedBlob),
        isCustom: true,
      });
    }
    db.close();
    return loaded;
  } catch {
    return [];
  }
}

export async function deleteLocalTrack(trackId: string): Promise<void> {
  if (typeof indexedDB === 'undefined') return;
  try {
    const db = await openDb();
    await new Promise<void>((resolve, reject) => {
      const tx = db.transaction(STORE_NAME, 'readwrite');
      tx.objectStore(STORE_NAME).delete(trackId);
      tx.oncomplete = () => resolve();
      tx.onerror = () => reject(tx.error);
    });
    db.close();
  } catch {
    // Ignore cleanup errors
  }
}
