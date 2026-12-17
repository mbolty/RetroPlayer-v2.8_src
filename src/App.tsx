/**
 * @license
 * SPDX-License-Identifier: Apache-2.0
 */

import { lazy, Suspense, useCallback, useEffect, useRef, useState } from 'react';
import {
  playCassetteInsertSound,
  playMechanicalPlayClunk,
  playMechanicalStopClack,
  playMotorSeekWhir,
  playTactileButtonClick,
} from './audio/cassetteFoley';
import type { ImportableAudioInput } from './audio/localLibraryDb';
import { retroAudioEngine } from './audio/retroAudioEngine';
import { MainPlayerView } from './components/MainPlayerView';
import { BUILTIN_80S_TRACKS, CLASSIC_80S_PRESETS } from './data/presetsAndTracks';
import { AnalogEffectsState, DeckView, NativeStorageListing, RepeatMode, Track } from './types/audio';

const MusicLibraryView = lazy(() =>
  import('./components/MusicLibraryView').then((m) => ({ default: m.MusicLibraryView }))
);
const EqualizerAndFxView = lazy(() =>
  import('./components/EqualizerAndFxView').then((m) => ({ default: m.EqualizerAndFxView }))
);

const DEFAULT_LOCAL_COVER = '/src/assets/images/cover_chrome_horizon_1796825549529.jpg';

export interface NativeTrackDTO {
  id: string;
  name: string;
  mime?: string;
  title?: string;
  artist?: string;
  album?: string;
  year?: string;
  duration?: number;
  audioUrl: string;
  coverUrl?: string;
  hasCover?: boolean;
  fileExt?: string;
}

declare global {
  interface Window {
    AndroidAudioBridge?: {
      pickAudioFiles: () => void;
      pickAudioFilesCompat?: () => void;
      scanDeviceAudio?: () => void;
      hasStorageAccess?: () => boolean;
      requestStorageAccess?: () => void;
      requestBasicAudioPermission?: () => void;
      restartAppForPermissions?: () => void;
      hasFolderTreePicker?: () => boolean;
      pickMusicFolder?: () => void;
      setPlaybackActive?: (active: boolean) => void;
      listStorageDirectory?: (path: string) => string;
      importFromPaths?: (pathsJson: string) => void;
      consumeImportedTracksJson?: () => string;
      getSavedTracksJson?: () => string;
      deleteSavedTrack?: (trackId: string) => void;
      saveTrackMetadata?: (
        trackId: string,
        coverDataUrl: string,
        title: string,
        artist: string,
        album: string,
        year: string
      ) => string;
      repairMissingCovers?: () => void;
      notifyDeckReady?: () => void;
      savePlaybackCheckpoint?: (
        trackId: string,
        positionSec: number,
        wasPlaying: boolean,
        flushSync: boolean
      ) => void;
      getPlaybackCheckpointJson?: () => string;
    };
    __onNativeTracksProgress?: (message: string) => void;
    __onNativeTracksReady?: () => void;
    __onNativeAudioCancelled?: () => void;
    __onNativeAudioError?: (message: string) => void;
    __onStorageAccessState?: (granted: boolean) => void;
    __onNativeSuspendAudio?: () => void;
    __onNativeWakeFromSleep?: () => void;
    __onTrackCoverUpdated?: (trackId: string, coverUrl: string) => void;
  }
}

function nativeDtoToTrack(dto: NativeTrackDTO): Track {
  const ext = dto.fileExt || dto.name.split('.').pop()?.toUpperCase() || 'AUDIO';
  return {
    id: dto.id,
    title: dto.title || dto.name.replace(/\.[^/.]+$/, '').replace(/_/g, ' '),
    artist: dto.artist || 'Cinta Personal',
    album: dto.album || `Biblioteca Local · ${ext}`,
    year: dto.year || ext,
    tapeType: 'HI-FI DIGITAL',
    fileExt: ext,
    duration: dto.duration && dto.duration > 0 ? dto.duration : 180,
    coverUrl: dto.coverUrl || DEFAULT_LOCAL_COVER,
    audioUrl: dto.audioUrl,
    isCustom: true,
  };
}

const STORAGE_KEY = 'klangwerk84_deck_prefs_v1';
const PLAYBACK_STATE_KEY = 'klangwerk84_playback_state_v1';

interface PlaybackCheckpoint {
  trackId: string;
  position: number;
  wasPlaying: boolean;
  updatedAt?: number;
}

function loadSavedPlaybackState(): PlaybackCheckpoint | null {
  let nativeCp: PlaybackCheckpoint | null = null;
  let localCp: PlaybackCheckpoint | null = null;
  try {
    const rawNative = window.AndroidAudioBridge?.getPlaybackCheckpointJson?.();
    if (rawNative) {
      const parsed = JSON.parse(rawNative) as Partial<PlaybackCheckpoint>;
      if (parsed.trackId && typeof parsed.position === 'number' && Number.isFinite(parsed.position)) {
        nativeCp = {
          trackId: parsed.trackId,
          position: Math.max(0, parsed.position),
          wasPlaying: Boolean(parsed.wasPlaying),
          updatedAt: parsed.updatedAt ?? 0,
        };
      }
    }
  } catch {
    // Ignore native checkpoint parse errors
  }
  try {
    const rawLocal = localStorage.getItem(PLAYBACK_STATE_KEY);
    if (rawLocal) {
      const parsed = JSON.parse(rawLocal) as Partial<PlaybackCheckpoint>;
      if (parsed.trackId && typeof parsed.position === 'number' && Number.isFinite(parsed.position)) {
        localCp = {
          trackId: parsed.trackId,
          position: Math.max(0, parsed.position),
          wasPlaying: Boolean(parsed.wasPlaying),
          updatedAt: parsed.updatedAt ?? 0,
        };
      }
    }
  } catch {
    // Ignore localStorage checkpoint parse errors
  }
  if (nativeCp && localCp) {
    return (nativeCp.updatedAt ?? 0) >= (localCp.updatedAt ?? 0) ? nativeCp : localCp;
  }
  return nativeCp ?? localCp;
}

function persistPlaybackCheckpoint(
  trackId: string,
  position: number,
  wasPlaying: boolean,
  flushSync = false
): void {
  if (!trackId) return;
  const safePos = Number.isFinite(position) && position > 0 ? position : 0;
  try {
    const payload: PlaybackCheckpoint = {
      trackId,
      position: safePos,
      wasPlaying,
      updatedAt: Date.now(),
    };
    localStorage.setItem(PLAYBACK_STATE_KEY, JSON.stringify(payload));
  } catch {
    // Ignore storage quota errors
  }
  try {
    window.AndroidAudioBridge?.savePlaybackCheckpoint?.(trackId, safePos, wasPlaying, flushSync);
  } catch {
    // Ignore bridge errors
  }
}

interface SavedPrefs {
  eqBands: number[];
  activePresetId: string;
  effects: AnalogEffectsState;
  nightBrightness: number;
  shuffle: boolean;
  repeatMode: RepeatMode;
  volume: number;
}

function loadPrefs(): SavedPrefs {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (raw) {
      return JSON.parse(raw) as SavedPrefs;
    }
  } catch {
    // Fallback to defaults
  }
  return {
    eqBands: [...CLASSIC_80S_PRESETS[1].bands],
    activePresetId: CLASSIC_80S_PRESETS[1].id,
    effects: {
      saturation: 0.35,
      hiss: 0.16,
      flutter: 0.12,
      stereoWide: 0.28,
      mechanicalSounds: true,
    },
    nightBrightness: 0.85,
    shuffle: false,
    repeatMode: 'all',
    volume: 0.85,
  };
}

export default function App() {
  const initialPrefs = useRef(loadPrefs()).current;

  const [tracks, setTracks] = useState<Track[]>(BUILTIN_80S_TRACKS);
  const [currentTrackId, setCurrentTrackId] = useState<string>(BUILTIN_80S_TRACKS[0].id);
  const [isPlaying, setIsPlaying] = useState(false);
  const [currentTime, setCurrentTime] = useState(0);
  const [duration, setDuration] = useState(BUILTIN_80S_TRACKS[0].duration);
  const [view, setView] = useState<DeckView>('player');

  const [eqBands, setEqBands] = useState<number[]>(initialPrefs.eqBands);
  const [activePresetId, setActivePresetId] = useState<string>(initialPrefs.activePresetId);
  const [effects, setEffects] = useState<AnalogEffectsState>(initialPrefs.effects);
  const [nightBrightness, setNightBrightness] = useState<number>(initialPrefs.nightBrightness);
  const [shuffle, setShuffle] = useState<boolean>(initialPrefs.shuffle);
  const [repeatMode, setRepeatMode] = useState<RepeatMode>(initialPrefs.repeatMode);
  const [volume, setVolume] = useState<number>(initialPrefs.volume);
  const [isMuted, setIsMuted] = useState(false);
  const [isImporting, setIsImporting] = useState(false);
  const [importNotice, setImportNotice] = useState<string | null>(null);
  const [playbackError, setPlaybackError] = useState<string | null>(null);
  const [hasStorageAccess, setHasStorageAccess] = useState<boolean>(() => {
    try {
      return window.AndroidAudioBridge?.hasStorageAccess?.() ?? true;
    } catch {
      return true;
    }
  });

  const enrichedTrackIdsRef = useRef<Set<string>>(new Set());
  const didRestorePlaybackRef = useRef(false);
  const lastCheckpointWriteRef = useRef(0);

  const currentTrack = tracks.find((t) => t.id === currentTrackId) ?? tracks[0];

  const currentTrackRef = useRef(currentTrack);
  const currentTimeRef = useRef(currentTime);
  const isPlayingRef = useRef(isPlaying);
  currentTrackRef.current = currentTrack;
  currentTimeRef.current = currentTime;
  isPlayingRef.current = isPlaying;

  useEffect(() => {
    document.documentElement.style.setProperty('--amber-intensity', String(nightBrightness));
  }, [nightBrightness]);

  useEffect(() => {
    try {
      const payload: SavedPrefs = {
        eqBands,
        activePresetId,
        effects,
        nightBrightness,
        shuffle,
        repeatMode,
        volume,
      };
      localStorage.setItem(STORAGE_KEY, JSON.stringify(payload));
    } catch {
      // Ignore storage quota errors
    }
  }, [eqBands, activePresetId, effects, nightBrightness, shuffle, repeatMode, volume]);

  const enrichSingleTrackCover = useCallback((track: Track) => {
    const audioUrl = track.audioUrl;
    if (!track.isCustom || !audioUrl || !track.id.startsWith('native_')) return;
    if (track.coverUrl !== DEFAULT_LOCAL_COVER) return;
    if (enrichedTrackIdsRef.current.has(track.id)) return;
    enrichedTrackIdsRef.current.add(track.id);

    void (async () => {
      try {
        const resp = await fetch(audioUrl, {
          headers: { Range: 'bytes=0-1048575' },
        });
        if (!resp.ok) return;
        const blob = await resp.blob();
        const { extractEmbeddedAudioMetadata } = await import('./audio/embeddedMetadata');
        const meta = await extractEmbeddedAudioMetadata(blob);
        if (!meta.coverDataUrl && !meta.title && !meta.artist) return;

        const cachedCoverUrl = window.AndroidAudioBridge?.saveTrackMetadata?.(
          track.id,
          meta.coverDataUrl || '',
          meta.title || '',
          meta.artist || '',
          meta.album || '',
          meta.year || ''
        );
        const resolvedCover = cachedCoverUrl || meta.coverDataUrl;

        setTracks((prev) =>
          prev.map((t) =>
            t.id === track.id
              ? {
                  ...t,
                  title: meta.title || t.title,
                  artist: meta.artist || t.artist,
                  album: meta.album || t.album,
                  year: meta.year || t.year,
                  coverUrl: resolvedCover || t.coverUrl,
                }
              : t
          )
        );
      } catch {
        // Ignore enrichment errors
      }
    })();
  }, []);

  // Dismiss native & web splash screens smoothly once React deck shell mounts
  useEffect(() => {
    window.AndroidAudioBridge?.notifyDeckReady?.();
    const splashEl = document.getElementById('boot-splash');
    if (splashEl) {
      const delay = window.AndroidAudioBridge ? 0 : 950;
      const timer = window.setTimeout(() => {
        splashEl.style.opacity = '0';
        splashEl.style.pointerEvents = 'none';
        window.setTimeout(() => splashEl.remove(), 300);
      }, delay);
      return () => window.clearTimeout(timer);
    }
  }, []);

  // Defer track hydration, cover repair, and saved playback position restoration
  useEffect(() => {
    let repairTimer: number | null = null;
    const savedCheckpoint = loadSavedPlaybackState();

    const restoreSavedPlayback = (availableTracks: Track[]) => {
      if (didRestorePlaybackRef.current) return;
      didRestorePlaybackRef.current = true;
      if (!savedCheckpoint) return;

      const matched = availableTracks.find((t) => t.id === savedCheckpoint.trackId);
      if (!matched) return;

      const maxPos = matched.duration > 1 ? matched.duration - 0.5 : matched.duration;
      const targetPos = Math.max(0, Math.min(savedCheckpoint.position, maxPos || savedCheckpoint.position));
      setCurrentTrackId(matched.id);
      setDuration(matched.duration);
      setCurrentTime(targetPos);
      enrichSingleTrackCover(matched);

      void retroAudioEngine
        .loadAndPlay(matched, savedCheckpoint.wasPlaying, targetPos)
        .then((started) => {
          setIsPlaying(savedCheckpoint.wasPlaying && started);
        });
    };

    const timer = window.setTimeout(() => {
      if (window.AndroidAudioBridge?.getSavedTracksJson) {
        let resolvedTracks = BUILTIN_80S_TRACKS;
        try {
          const rawJson = window.AndroidAudioBridge.getSavedTracksJson();
          if (rawJson) {
            const parsed = JSON.parse(rawJson);
            if (Array.isArray(parsed) && parsed.length > 0) {
              const nativeTracks = (parsed as NativeTrackDTO[]).map(nativeDtoToTrack);
              resolvedTracks = [...BUILTIN_80S_TRACKS, ...nativeTracks];
              setTracks(resolvedTracks);
              repairTimer = window.setTimeout(() => {
                window.AndroidAudioBridge?.repairMissingCovers?.();
              }, 3000);
            }
          }
        } catch {
          // Ignore native hydration errors
        }
        restoreSavedPlayback(resolvedTracks);
        return;
      }

      // Browser preview fallback (IndexedDB lazy-loaded)
      void import('./audio/localLibraryDb').then(({ loadSavedLocalTracks }) =>
        loadSavedLocalTracks()
          .then((saved) => {
            let resolvedTracks = BUILTIN_80S_TRACKS;
            if (saved.length > 0) {
              const seen = new Set(BUILTIN_80S_TRACKS.map((t) => t.id));
              const extra = saved.filter((s) => !seen.has(s.id));
              if (extra.length > 0) {
                resolvedTracks = [...BUILTIN_80S_TRACKS, ...extra];
                setTracks(resolvedTracks);
              }
            }
            restoreSavedPlayback(resolvedTracks);
          })
          .catch(() => {
            restoreSavedPlayback(BUILTIN_80S_TRACKS);
          })
      );
    }, 30);

    return () => {
      window.clearTimeout(timer);
      if (repairTimer !== null) window.clearTimeout(repairTimer);
    };
  }, [enrichSingleTrackCover]);

  useEffect(() => {
    retroAudioEngine.applyEq(eqBands);
  }, [eqBands]);

  useEffect(() => {
    retroAudioEngine.applyEffects(effects);
  }, [effects]);

  useEffect(() => {
    retroAudioEngine.applyVolume(volume, isMuted);
  }, [volume, isMuted]);

  const pickNextTrack = useCallback(
    (direction: 1 | -1): Track => {
      if (tracks.length <= 1) return currentTrack;
      if (shuffle) {
        const pool = tracks.filter((t) => t.id !== currentTrack.id);
        return pool[Math.floor(Math.random() * pool.length)] ?? tracks[0];
      }
      const idx = tracks.findIndex((t) => t.id === currentTrack.id);
      const nextIdx = (idx + direction + tracks.length) % tracks.length;
      return tracks[nextIdx];
    },
    [tracks, currentTrack, shuffle]
  );

  const playTrack = useCallback(
    async (track: Track, withInsertFoley = false) => {
      setCurrentTrackId(track.id);
      setCurrentTime(0);
      setDuration(track.duration);
      setPlaybackError(null);
      enrichSingleTrackCover(track);
      persistPlaybackCheckpoint(track.id, 0, true, true);
      lastCheckpointWriteRef.current = Date.now();
      if (withInsertFoley) {
        playCassetteInsertSound(effects.mechanicalSounds);
      } else {
        playMotorSeekWhir(effects.mechanicalSounds);
      }
      const started = await retroAudioEngine.loadAndPlay(track, true);
      setIsPlaying(started);
      persistPlaybackCheckpoint(track.id, 0, started, true);
      if (!started) {
        const extLabel = track.fileExt ? `.${track.fileExt}` : 'AUDIO';
        setPlaybackError(`No se pudo reproducir (${extLabel}): formato no compatible o archivo inaccesible.`);
      }
    },
    [effects.mechanicalSounds, enrichSingleTrackCover]
  );

  const handleTogglePlay = useCallback(async () => {
    if (isPlaying) {
      playMechanicalStopClack(effects.mechanicalSounds);
      const pos = Math.max(
        retroAudioEngine.element.currentTime || 0,
        retroAudioEngine.getPendingSeekSeconds() ?? 0,
        currentTimeRef.current
      );
      retroAudioEngine.pause();
      setIsPlaying(false);
      persistPlaybackCheckpoint(currentTrack.id, pos, false, true);
    } else {
      setPlaybackError(null);
      playMechanicalPlayClunk(effects.mechanicalSounds);
      const started = await retroAudioEngine.play(currentTrack);
      retroAudioEngine.updateMediaSession(currentTrack);
      setIsPlaying(started);
      const pos = Math.max(
        retroAudioEngine.element.currentTime || 0,
        retroAudioEngine.getPendingSeekSeconds() ?? 0,
        currentTimeRef.current
      );
      persistPlaybackCheckpoint(currentTrack.id, pos, started, true);
      if (!started) {
        const extLabel = currentTrack.fileExt ? `.${currentTrack.fileExt}` : 'AUDIO';
        setPlaybackError(`No se pudo reproducir (${extLabel}): formato no compatible o archivo inaccesible.`);
      }
    }
  }, [isPlaying, currentTrack, effects.mechanicalSounds]);

  const handlePrev = useCallback(() => {
    if (currentTime > 4) {
      playMotorSeekWhir(effects.mechanicalSounds);
      retroAudioEngine.seek(0);
      setCurrentTime(0);
      persistPlaybackCheckpoint(currentTrack.id, 0, isPlayingRef.current, true);
      return;
    }
    const prev = pickNextTrack(-1);
    playTrack(prev, false);
  }, [currentTime, currentTrack.id, effects.mechanicalSounds, pickNextTrack, playTrack]);

  const handleNext = useCallback(() => {
    const next = pickNextTrack(1);
    playTrack(next, false);
  }, [pickNextTrack, playTrack]);

  // Wire HTMLAudioElement events across pipeline rebuilds & Background MediaSession handlers
  useEffect(() => {
    const onTimeUpdate = () => {
      const el = retroAudioEngine.element;
      const pendingSeek = retroAudioEngine.getPendingSeekSeconds();
      const reported = el.currentTime || 0;
      if (pendingSeek !== null && reported < 0.5 && pendingSeek > 0.5) {
        return;
      }
      setCurrentTime(reported);
      if (Number.isFinite(el.duration) && el.duration > 0) {
        setDuration(el.duration);
      }
      retroAudioEngine.updateMediaPositionState();

      const now = Date.now();
      if (now - lastCheckpointWriteRef.current >= 1500) {
        lastCheckpointWriteRef.current = now;
        persistPlaybackCheckpoint(
          currentTrackRef.current.id,
          reported,
          !el.paused && !el.ended,
          false
        );
      }
    };

    const onLoadedMetadata = () => {
      const el = retroAudioEngine.element;
      if (Number.isFinite(el.duration) && el.duration > 0) {
        setDuration(el.duration);
      }
    };

    const onPlay = () => {
      setIsPlaying(true);
      retroAudioEngine.syncHissState();
      if ('mediaSession' in navigator) {
        navigator.mediaSession.playbackState = 'playing';
      }
    };

    const onPause = () => {
      setIsPlaying(false);
      retroAudioEngine.syncHissState();
      const el = retroAudioEngine.element;
      const pos = Math.max(
        el.currentTime || 0,
        retroAudioEngine.getPendingSeekSeconds() ?? 0,
        currentTimeRef.current
      );
      persistPlaybackCheckpoint(currentTrackRef.current.id, pos, false, true);
      if ('mediaSession' in navigator) {
        navigator.mediaSession.playbackState = 'paused';
      }
    };

    const onEnded = () => {
      const el = retroAudioEngine.element;
      if (repeatMode === 'one') {
        el.currentTime = 0;
        el.play().catch(() => {});
        return;
      }
      const idx = tracks.findIndex((t) => t.id === currentTrack.id);
      const isLast = idx === tracks.length - 1;
      if (repeatMode === 'off' && !shuffle && isLast) {
        playMechanicalStopClack(effects.mechanicalSounds);
        setIsPlaying(false);
        return;
      }
      const next = pickNextTrack(1);
      playTrack(next, false);
    };

    const onError = () => {
      void (async () => {
        const recovered = await retroAudioEngine.retryWithNativeDecode();
        if (recovered) {
          setPlaybackError(null);
          setIsPlaying(true);
          return;
        }
        setIsPlaying(false);
        const extLabel = currentTrack.fileExt ? `.${currentTrack.fileExt}` : 'AUDIO';
        setPlaybackError(`Error al decodificar (${extLabel}): formato no soportado o pista dañada.`);
        retroAudioEngine.syncHissState();
      })();
    };

    retroAudioEngine.onElementEvent('timeupdate', onTimeUpdate);
    retroAudioEngine.onElementEvent('loadedmetadata', onLoadedMetadata);
    retroAudioEngine.onElementEvent('play', onPlay);
    retroAudioEngine.onElementEvent('pause', onPause);
    retroAudioEngine.onElementEvent('ended', onEnded);
    retroAudioEngine.onElementEvent('error', onError);

    return () => {
      retroAudioEngine.offElementEvent('timeupdate', onTimeUpdate);
      retroAudioEngine.offElementEvent('loadedmetadata', onLoadedMetadata);
      retroAudioEngine.offElementEvent('play', onPlay);
      retroAudioEngine.offElementEvent('pause', onPause);
      retroAudioEngine.offElementEvent('ended', onEnded);
      retroAudioEngine.offElementEvent('error', onError);
    };
  }, [currentTrack, tracks, repeatMode, shuffle, effects.mechanicalSounds, pickNextTrack, playTrack]);

  // Register Android API 30 / System MediaSession Controls for background playback
  useEffect(() => {
    if (!('mediaSession' in navigator)) return;
    retroAudioEngine.updateMediaSession(currentTrack);

    const safeSetHandler = (action: MediaSessionAction, handler: MediaSessionActionHandler | null) => {
      try {
        navigator.mediaSession.setActionHandler(action, handler);
      } catch {
        // Ignore unsupported actions
      }
    };

    safeSetHandler('play', () => {
      void retroAudioEngine.play(currentTrack);
    });
    safeSetHandler('pause', () => {
      retroAudioEngine.pause();
    });
    safeSetHandler('previoustrack', () => {
      handlePrev();
    });
    safeSetHandler('nexttrack', () => {
      handleNext();
    });
    safeSetHandler('seekto', (details) => {
      if (typeof details.seekTime === 'number') {
        retroAudioEngine.seek(details.seekTime);
        setCurrentTime(details.seekTime);
        persistPlaybackCheckpoint(currentTrack.id, details.seekTime, isPlayingRef.current, true);
      }
    });
    safeSetHandler('seekbackward', (details) => {
      const offset = details.seekOffset ?? 10;
      const target = Math.max(0, retroAudioEngine.element.currentTime - offset);
      retroAudioEngine.seek(target);
      setCurrentTime(target);
      persistPlaybackCheckpoint(currentTrack.id, target, isPlayingRef.current, true);
    });
    safeSetHandler('seekforward', (details) => {
      const offset = details.seekOffset ?? 10;
      const target = retroAudioEngine.element.currentTime + offset;
      retroAudioEngine.seek(target);
      setCurrentTime(target);
      persistPlaybackCheckpoint(currentTrack.id, target, isPlayingRef.current, true);
    });
  }, [currentTrack, handlePrev, handleNext]);

  // Flush playback position checkpoint on page hide, unload, or backgrounding
  useEffect(() => {
    const flushLiveCheckpoint = () => {
      const wakeSnap = retroAudioEngine.getWakeResumeSnapshot();
      if (wakeSnap) {
        persistPlaybackCheckpoint(wakeSnap.track.id, wakeSnap.position, true, true);
        return;
      }
      const el = retroAudioEngine.element;
      const pos = Math.max(
        Number.isFinite(el.currentTime) ? el.currentTime : 0,
        retroAudioEngine.getPendingSeekSeconds() ?? 0,
        currentTimeRef.current
      );
      persistPlaybackCheckpoint(currentTrackRef.current.id, pos, isPlayingRef.current, true);
    };

    const onVisibility = () => {
      if (document.visibilityState === 'hidden') {
        flushLiveCheckpoint();
      }
    };

    window.addEventListener('pagehide', flushLiveCheckpoint);
    window.addEventListener('beforeunload', flushLiveCheckpoint);
    document.addEventListener('visibilitychange', onVisibility);
    return () => {
      window.removeEventListener('pagehide', flushLiveCheckpoint);
      window.removeEventListener('beforeunload', flushLiveCheckpoint);
      document.removeEventListener('visibilitychange', onVisibility);
    };
  }, []);

  // Deep-sleep watchdog: detects sudden kernel suspend even if MCU skipped SCREEN_OFF broadcast
  useEffect(() => {
    let lastTick = Date.now();
    const timer = window.setInterval(() => {
      const now = Date.now();
      const gap = now - lastTick;
      lastTick = now;
      if (gap > 6000) {
        void retroAudioEngine.wakeFromHardwareSleep((_track, pos, playing) => {
          setCurrentTime(pos);
          setIsPlaying(playing);
        });
      }
    }, 2000);
    return () => window.clearInterval(timer);
  }, []);

  const importAudioInputs = useCallback(
    async (inputs: FileList | File[] | ImportableAudioInput[]) => {
      setIsImporting(true);
      setImportNotice('Procesando pistas de audio...');
      try {
        const { saveLocalAudioFiles } = await import('./audio/localLibraryDb');
        const imported = await saveLocalAudioFiles(inputs);
        if (imported.length > 0) {
          setTracks((prev) => [...prev, ...imported]);
          setImportNotice(
            imported.length === 1
              ? `Pista añadida: ${imported[0].title}`
              : `${imported.length} pistas añadidas a la biblioteca.`
          );
          playTrack(imported[0], true);
          setView('player');
        } else {
          setImportNotice('No se pudo leer ningún archivo de audio compatible.');
        }
      } catch {
        setImportNotice('Error al importar los archivos seleccionados.');
      } finally {
        setIsImporting(false);
      }
    },
    [playTrack]
  );

  const consumeNativeBatch = useCallback(() => {
    const raw = window.AndroidAudioBridge?.consumeImportedTracksJson?.();
    if (!raw) return false;
    setIsImporting(false);
    try {
      const items = JSON.parse(raw) as NativeTrackDTO[];
      if (!Array.isArray(items) || items.length === 0) {
        setImportNotice('No se encontró ninguna pista compatible.');
        return true;
      }

      const importedTracks = items.map(nativeDtoToTrack);
      setTracks((prev) => {
        const byId = new Map(prev.map((t) => [t.id, t]));
        for (const tr of importedTracks) {
          byId.set(tr.id, tr);
        }
        return Array.from(byId.values());
      });

      setImportNotice(
        importedTracks.length === 1
          ? `Pista añadida: ${importedTracks[0].title}`
          : `${importedTracks.length} pistas listas en la biblioteca.`
      );

      playTrack(importedTracks[0], true);
      setView('player');
      return true;
    } catch {
      setImportNotice('Error al procesar la lista de pistas importadas.');
      return true;
    }
  }, [playTrack]);

  // Wire Android native bridge + sleep/wake audio recovery callbacks
  useEffect(() => {
    window.__onNativeTracksProgress = (message) => {
      setIsImporting(true);
      setImportNotice(message);
    };

    window.__onNativeTracksReady = () => {
      consumeNativeBatch();
    };

    window.__onNativeAudioCancelled = () => {
      setIsImporting(false);
      setImportNotice(null);
    };

    window.__onNativeAudioError = (message) => {
      setIsImporting(false);
      setImportNotice(message || 'No se pudo cargar el archivo seleccionado.');
    };

    window.__onStorageAccessState = (granted) => {
      setHasStorageAccess(Boolean(granted));
    };

    window.__onNativeSuspendAudio = () => {
      const existingWake = retroAudioEngine.getWakeResumeSnapshot();
      if (existingWake) {
        persistPlaybackCheckpoint(existingWake.track.id, existingWake.position, true, true);
      } else {
        const el = retroAudioEngine.element;
        const pos = Math.max(
          Number.isFinite(el.currentTime) ? el.currentTime : 0,
          retroAudioEngine.getPendingSeekSeconds() ?? 0,
          currentTimeRef.current
        );
        const active =
          (!el.paused && !el.ended && Boolean(el.src)) || isPlayingRef.current;
        persistPlaybackCheckpoint(currentTrackRef.current.id, pos, active, true);
      }
      setIsPlaying(false);
      void retroAudioEngine.suspendForHardwareSleep();
    };

    window.__onNativeWakeFromSleep = () => {
      const existingWake = retroAudioEngine.getWakeResumeSnapshot();
      if (existingWake) {
        setCurrentTime(existingWake.position);
      }
      void retroAudioEngine.wakeFromHardwareSleep((_track, pos, playing) => {
        setCurrentTime(pos);
        setIsPlaying(playing);
      });
    };

    window.__onTrackCoverUpdated = (trackId, coverUrl) => {
      if (!trackId || !coverUrl) return;
      setTracks((prev) =>
        prev.map((t) => (t.id === trackId ? { ...t, coverUrl } : t))
      );
    };

    if (window.AndroidAudioBridge?.hasStorageAccess) {
      setHasStorageAccess(Boolean(window.AndroidAudioBridge.hasStorageAccess()));
    }

    consumeNativeBatch();

    return () => {
      delete window.__onNativeTracksProgress;
      delete window.__onNativeTracksReady;
      delete window.__onNativeAudioCancelled;
      delete window.__onNativeAudioError;
      delete window.__onStorageAccessState;
      delete window.__onNativeSuspendAudio;
      delete window.__onNativeWakeFromSleep;
      delete window.__onTrackCoverUpdated;
    };
  }, [consumeNativeBatch]);

  useEffect(() => {
    window.AndroidAudioBridge?.setPlaybackActive?.(isPlaying);
  }, [isPlaying]);

  const handleRequestAddMusic = (fallbackTrigger: () => void) => {
    playTactileButtonClick(effects.mechanicalSounds);
    setImportNotice(null);
    if (window.AndroidAudioBridge?.pickAudioFiles) {
      setIsImporting(true);
      setImportNotice('Abriendo selector de audio...');
      window.AndroidAudioBridge.pickAudioFiles();
    } else {
      fallbackTrigger();
    }
  };

  const handleRequestAltPicker = () => {
    playTactileButtonClick(effects.mechanicalSounds);
    if (!window.AndroidAudioBridge?.pickAudioFilesCompat) return;
    setIsImporting(true);
    setImportNotice('Abriendo selector alternativo...');
    window.AndroidAudioBridge.pickAudioFilesCompat();
  };

  const handleScanDevice = () => {
    playTactileButtonClick(effects.mechanicalSounds);
    if (!window.AndroidAudioBridge?.scanDeviceAudio) return;
    setIsImporting(true);
    setImportNotice('Escaneando USB y memoria interna...');
    window.AndroidAudioBridge.scanDeviceAudio();
  };

  const handleRequestStorageAccess = useCallback(() => {
    playTactileButtonClick(effects.mechanicalSounds);
    window.AndroidAudioBridge?.requestStorageAccess?.();
  }, [effects.mechanicalSounds]);

  const handleRequestBasicAudioPermission = useCallback(() => {
    playTactileButtonClick(effects.mechanicalSounds);
    window.AndroidAudioBridge?.requestBasicAudioPermission?.();
  }, [effects.mechanicalSounds]);

  const handleRestartForPermissions = useCallback(() => {
    playTactileButtonClick(effects.mechanicalSounds);
    window.AndroidAudioBridge?.restartAppForPermissions?.();
  }, [effects.mechanicalSounds]);

  const handlePickMusicFolder = useCallback(() => {
    playTactileButtonClick(effects.mechanicalSounds);
    if (!window.AndroidAudioBridge?.pickMusicFolder) return;
    setIsImporting(true);
    setImportNotice('Abriendo selector nativo de carpetas...');
    window.AndroidAudioBridge.pickMusicFolder();
  }, [effects.mechanicalSounds]);

  const handleListDirectory = useCallback((path: string): NativeStorageListing | null => {
    try {
      const raw = window.AndroidAudioBridge?.listStorageDirectory?.(path);
      if (!raw) return null;
      return JSON.parse(raw) as NativeStorageListing;
    } catch {
      return null;
    }
  }, []);

  const handleImportPaths = useCallback((paths: string[]) => {
    if (!window.AndroidAudioBridge?.importFromPaths || paths.length === 0) return;
    playTactileButtonClick(effects.mechanicalSounds);
    setIsImporting(true);
    setImportNotice('Importando pistas desde almacenamiento...');
    window.AndroidAudioBridge.importFromPaths(JSON.stringify(paths));
  }, [effects.mechanicalSounds]);

  const handleImportFiles = async (fileList: FileList) => {
    await importAudioInputs(fileList);
  };

  const handleDeleteCustomTrack = async (trackId: string) => {
    playTactileButtonClick(effects.mechanicalSounds);
    if (trackId.startsWith('native_')) {
      window.AndroidAudioBridge?.deleteSavedTrack?.(trackId);
    } else {
      const { deleteLocalTrack } = await import('./audio/localLibraryDb');
      await deleteLocalTrack(trackId);
    }
    setTracks((prev) => {
      const remaining = prev.filter((t) => t.id !== trackId);
      if (currentTrackId === trackId && remaining.length > 0) {
        setCurrentTrackId(remaining[0].id);
        retroAudioEngine.loadAndPlay(remaining[0], isPlaying);
      }
      return remaining.length > 0 ? remaining : BUILTIN_80S_TRACKS;
    });
  };

  return (
    <main className="silver-aluminum-frame relative w-screen h-[100dvh] overflow-hidden p-[15px] sm:p-[20px] border border-[#dce2ea] flex items-center justify-center">
      {/* Machined Stainless Slotted Corner Screws on Brushed Silver Bezel */}
      <span aria-hidden="true" className="silver-screw pointer-events-none absolute top-[4px] left-[4px] sm:top-[5px] sm:left-[5px] w-3 h-3 sm:w-3.5 sm:h-3.5 rounded-full flex items-center justify-center">
        <span className="w-2 h-[1.5px] bg-[#3f4754] rotate-45" />
      </span>
      <span aria-hidden="true" className="silver-screw pointer-events-none absolute top-[4px] right-[4px] sm:top-[5px] sm:right-[5px] w-3 h-3 sm:w-3.5 sm:h-3.5 rounded-full flex items-center justify-center">
        <span className="w-2 h-[1.5px] bg-[#3f4754] -rotate-45" />
      </span>
      <span aria-hidden="true" className="silver-screw pointer-events-none absolute bottom-[4px] left-[4px] sm:bottom-[5px] sm:left-[5px] w-3 h-3 sm:w-3.5 sm:h-3.5 rounded-full flex items-center justify-center">
        <span className="w-2 h-[1.5px] bg-[#3f4754] -rotate-12" />
      </span>
      <span aria-hidden="true" className="silver-screw pointer-events-none absolute bottom-[4px] right-[4px] sm:bottom-[5px] sm:right-[5px] w-3 h-3 sm:w-3.5 sm:h-3.5 rounded-full flex items-center justify-center">
        <span className="w-2 h-[1.5px] bg-[#3f4754] rotate-12" />
      </span>

      {/* Recessed Beech Wood Faceplate Well inside the Silver Aluminum Frame */}
      <div className="beech-wood-well relative w-full h-full rounded-lg overflow-hidden flex flex-col">
        {/* Night Dimmer Warm Cabin Overlay when dimmed */}
        <div
          aria-hidden="true"
          className="pointer-events-none absolute inset-0 z-30 transition-opacity duration-200"
          style={{
            backgroundColor: '#040302',
            opacity: Math.max(0, (1 - nightBrightness) * 0.42),
          }}
        />

        {/* Active Deck Screen */}
        <div className="relative z-10 flex-1 min-h-0 w-full">
          {view === 'player' && (
            <MainPlayerView
              currentTrack={currentTrack}
              isPlaying={isPlaying}
              currentTime={currentTime}
              duration={duration}
              shuffle={shuffle}
              repeatMode={repeatMode}
              volume={volume}
              isMuted={isMuted}
              nightBrightness={nightBrightness}
              playbackError={playbackError}
              onTogglePlay={handleTogglePlay}
              onPrev={handlePrev}
              onNext={handleNext}
              onSeek={(t) => {
                retroAudioEngine.seek(t);
                setCurrentTime(t);
                persistPlaybackCheckpoint(currentTrack.id, t, isPlayingRef.current, true);
              }}
              onToggleShuffle={() => {
                playTactileButtonClick(effects.mechanicalSounds);
                setShuffle((s) => !s);
              }}
              onCycleRepeat={() => {
                playTactileButtonClick(effects.mechanicalSounds);
                setRepeatMode((m) => (m === 'off' ? 'all' : m === 'all' ? 'one' : 'off'));
              }}
              onChangeVolume={(val) => {
                setIsMuted(false);
                setVolume(val);
              }}
              onToggleMute={() => {
                playTactileButtonClick(effects.mechanicalSounds);
                setIsMuted((m) => !m);
              }}
              onNavigate={(nextView) => {
                playTactileButtonClick(effects.mechanicalSounds);
                setView(nextView);
              }}
            />
          )}

          {view === 'library' && (
            <Suspense fallback={<div className="w-full h-full bg-[#0b0d11]" />}>
              <MusicLibraryView
                tracks={tracks}
                currentTrackId={currentTrack.id}
                isPlaying={isPlaying}
                isImporting={isImporting}
                importNotice={importNotice}
                hasNativeScanner={Boolean(window.AndroidAudioBridge?.scanDeviceAudio)}
                hasNativeBrowser={Boolean(window.AndroidAudioBridge?.listStorageDirectory)}
                hasStorageAccess={hasStorageAccess}
                hasAltPicker={Boolean(window.AndroidAudioBridge?.pickAudioFilesCompat)}
                onSelectTrack={(track) => {
                  playTrack(track, true);
                  setView('player');
                }}
                onRequestAddMusic={handleRequestAddMusic}
                onRequestAltPicker={handleRequestAltPicker}
                onScanDevice={handleScanDevice}
                onRequestStorageAccess={handleRequestStorageAccess}
                onRequestBasicAudioPermission={handleRequestBasicAudioPermission}
                onRestartForPermissions={handleRestartForPermissions}
                onPickMusicFolder={
                  window.AndroidAudioBridge?.pickMusicFolder &&
                  (window.AndroidAudioBridge?.hasFolderTreePicker?.() ?? false)
                    ? handlePickMusicFolder
                    : undefined
                }
                onListDirectory={handleListDirectory}
                onImportPaths={handleImportPaths}
                onImportFiles={handleImportFiles}
                onDeleteCustomTrack={handleDeleteCustomTrack}
                onBack={() => {
                  playTactileButtonClick(effects.mechanicalSounds);
                  setView('player');
                }}
              />
            </Suspense>
          )}

          {view === 'eq' && (
            <Suspense fallback={<div className="w-full h-full bg-[#0b0d11]" />}>
              <EqualizerAndFxView
                eqBands={eqBands}
                activePresetId={activePresetId}
                effects={effects}
                nightBrightness={nightBrightness}
                onChangeBand={(idx, db) => {
                  setActivePresetId('custom');
                  setEqBands((prev) => prev.map((v, i) => (i === idx ? db : v)));
                }}
                onSelectPreset={(presetId) => {
                  playTactileButtonClick(effects.mechanicalSounds);
                  const found = CLASSIC_80S_PRESETS.find((p) => p.id === presetId);
                  if (found) {
                    setActivePresetId(found.id);
                    setEqBands([...found.bands]);
                  }
                }}
                onResetEq={() => {
                  playTactileButtonClick(effects.mechanicalSounds);
                  setActivePresetId('flat');
                  setEqBands([0, 0, 0, 0, 0, 0, 0]);
                }}
                onChangeEffects={setEffects}
                onChangeNightBrightness={setNightBrightness}
                onBack={() => {
                  playTactileButtonClick(effects.mechanicalSounds);
                  setView('player');
                }}
              />
            </Suspense>
          )}
        </div>
      </div>
    </main>
  );
}
