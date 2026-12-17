import React, { useEffect, useState } from 'react';
import {
  Disc3,
  Library,
  Pause,
  Play,
  Repeat,
  Repeat1,
  Shuffle,
  SkipBack,
  SkipForward,
  SlidersHorizontal,
  Volume2,
  VolumeX,
} from 'lucide-react';
import { DeckView, RepeatMode, Track } from '../types/audio';
import { AmberVuMeter } from './AmberVuMeter';

interface MainPlayerViewProps {
  currentTrack: Track;
  isPlaying: boolean;
  currentTime: number;
  duration: number;
  shuffle: boolean;
  repeatMode: RepeatMode;
  volume: number;
  isMuted: boolean;
  nightBrightness: number;
  playbackError?: string | null;
  onTogglePlay: () => void;
  onPrev: () => void;
  onNext: () => void;
  onSeek: (time: number) => void;
  onToggleShuffle: () => void;
  onCycleRepeat: () => void;
  onChangeVolume: (val: number) => void;
  onToggleMute: () => void;
  onNavigate: (view: DeckView) => void;
}

function formatTime(sec: number): string {
  if (!Number.isFinite(sec) || sec < 0) return '00:00';
  const m = Math.floor(sec / 60);
  const s = Math.floor(sec % 60);
  return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
}

export const MainPlayerView: React.FC<MainPlayerViewProps> = ({
  currentTrack,
  isPlaying,
  currentTime,
  duration,
  shuffle,
  repeatMode,
  volume,
  isMuted,
  nightBrightness,
  playbackError,
  onTogglePlay,
  onPrev,
  onNext,
  onSeek,
  onToggleShuffle,
  onCycleRepeat,
  onChangeVolume,
  onToggleMute,
  onNavigate,
}) => {
  const [imgError, setImgError] = useState(false);

  useEffect(() => {
    setImgError(false);
  }, [currentTrack.id, currentTrack.coverUrl]);

  const effectiveDuration = duration > 0 ? duration : currentTrack.duration;
  const resolvedExt =
    currentTrack.fileExt ||
    (currentTrack.isCustom ? 'AUDIO' : 'WAV');

  return (
    <div className="flex flex-col md:grid md:grid-cols-12 gap-3 sm:gap-4 lg:gap-5 h-full w-full p-3 sm:p-4 lg:p-5 overflow-y-auto md:overflow-hidden deck-scroll">
      {/* LEFT STAGE: Album Cover Art + Track Info + Tape Scrubber Inset in Dark Wood */}
      <div className="md:col-span-5 flex flex-col justify-between gap-3 sm:gap-4 bg-[#101216] border-2 border-[#331c0a] rounded-lg p-3.5 sm:p-4 lg:p-5 min-h-0 shadow-[inset_0_2px_10px_rgba(0,0,0,0.85),0_1px_0_rgba(255,220,175,0.22)]">
        <div className="flex flex-row md:flex-col items-center md:justify-center gap-3.5 sm:gap-4 flex-1 min-h-0">
          {/* Album Cover Artwork */}
          <div className="relative w-24 h-24 sm:w-32 sm:h-32 md:w-44 md:h-44 lg:w-52 lg:h-52 max-h-[38vh] aspect-square shrink-0 rounded-md overflow-hidden border-2 border-[#2d323d] bg-[#161920] shadow-lg">
            {!imgError ? (
              <img
                src={currentTrack.coverUrl}
                alt={`Carátula de ${currentTrack.title}`}
                referrerPolicy="no-referrer"
                onError={() => setImgError(true)}
                className="w-full h-full object-cover"
              />
            ) : (
              <div className="w-full h-full flex flex-col items-center justify-center bg-gradient-to-br from-[#231b0e] via-[#13161c] to-[#0a0b0e] p-3 text-center">
                <Disc3 className="w-10 h-10 sm:w-12 sm:h-12 text-amber-400/80 mb-2" />
                <span className="font-display text-xs text-amber-200/90 line-clamp-2">
                  {currentTrack.title}
                </span>
              </div>
            )}
            <div
              className="pointer-events-none absolute inset-0"
              style={{
                background: 'linear-gradient(135deg, rgba(255,255,255,0.10) 0%, transparent 45%)',
              }}
            />
          </div>

          {/* Track Metadata */}
          <div className="flex flex-col justify-center min-w-0 flex-1 md:flex-initial w-full text-left md:text-center">
            <div className="flex flex-wrap items-center justify-start md:justify-center gap-1.5 text-xs text-[#9ea6b5] mb-1">
              <span className="font-display tracking-wider uppercase text-amber-400/90">
                {currentTrack.tapeType}
              </span>
              <span aria-hidden="true">·</span>
              <span className="font-mono-tech font-bold uppercase text-amber-200">
                .{resolvedExt}
              </span>
              <span aria-hidden="true">·</span>
              <span className="font-mono-tech">{currentTrack.year}</span>
            </div>

            <h1 className="font-display text-xl sm:text-2xl lg:text-3xl font-bold tracking-tight text-[#f7f1e3] truncate">
              {currentTrack.title}
            </h1>

            <p className="text-sm sm:text-base font-medium text-amber-300/90 truncate mt-0.5">
              {currentTrack.artist}
            </p>

            <p className="text-xs sm:text-sm text-[#8d96a6] truncate mt-0.5">
              {currentTrack.album}
            </p>

            {playbackError && (
              <p className="text-xs text-red-400 font-medium mt-1.5 leading-snug">
                {playbackError}
              </p>
            )}
          </div>
        </div>

        {/* Enlarged Interactive Scrubbable Tape Progress Bar with Aluminum Fader Scale */}
        <div className="shrink-0 pt-2.5 border-t border-[#1e222b]">
          <div className="flex items-center justify-between font-mono-tech text-xs sm:text-sm text-[#b8c0ce] mb-1.5">
            <span className="amber-glow-text font-semibold">{formatTime(currentTime)}</span>
            <span className="text-[#7e8796]">-{formatTime(Math.max(0, effectiveDuration - currentTime))}</span>
          </div>
          <div className="relative flex items-center px-2 py-2 rounded-md bg-[#0a0c10] border border-[#252933] shadow-inner">
            <div
              aria-hidden="true"
              className="pointer-events-none absolute inset-x-3 top-1/2 -translate-y-1/2 h-6 opacity-40"
              style={{
                backgroundImage:
                  'repeating-linear-gradient(90deg, #9aa3b2 0px, #9aa3b2 1px, transparent 1px, transparent 14px)',
              }}
            />
            <input
              type="range"
              min={0}
              max={effectiveDuration || 100}
              step={0.25}
              value={Math.min(currentTime, effectiveDuration || 100)}
              onChange={(e) => onSeek(Number(e.target.value))}
              aria-label="Posición de la cinta"
              className="retro-slider-lg relative z-10 w-full h-9"
            />
          </div>
        </div>
      </div>

      {/* RIGHT STAGE: Dual Amber VU Meters + Brushed Silver Cassette Keys on Dark Wood */}
      <div className="md:col-span-7 flex flex-col justify-between gap-3 sm:gap-4 min-h-0">
        {/* Dual Analog Needle VU Meters Inset */}
        <div className="bg-[#101216] border-2 border-[#331c0a] rounded-lg p-2.5 sm:p-3 shrink-0 shadow-[inset_0_2px_8px_rgba(0,0,0,0.85),0_1px_0_rgba(255,220,175,0.22)]">
          <AmberVuMeter isPlaying={isPlaying} nightBrightness={nightBrightness} />
        </div>

        {/* Classic Brushed Silver Cassette Deck Push-Buttons Mounted Directly on Beech Wood */}
        <div className="flex flex-col justify-between gap-2.5 sm:gap-3 flex-1 min-h-0 pt-0.5">
          {/* Row 1: Primary Transport Controls (3 equal aligned cassette keys) */}
          <div className="grid grid-cols-3 gap-2.5">
            <button
              type="button"
              onClick={onPrev}
              aria-label="Pista anterior"
              className="deck-key rounded-lg h-16 sm:h-[72px] flex flex-col items-center justify-center gap-1 text-[#1a1f28] cursor-pointer whitespace-nowrap focus-visible:outline-2 focus-visible:outline-amber-400"
            >
              <SkipBack className="w-6 h-6 sm:w-7 sm:h-7" />
              <span className="font-display text-[11px] font-bold tracking-wider text-[#353e4c]">REW</span>
            </button>

            <button
              type="button"
              onClick={onTogglePlay}
              aria-label={isPlaying ? 'Pausar reproducción' : 'Iniciar reproducción'}
              className="deck-key relative rounded-lg h-16 sm:h-[72px] flex flex-col items-center justify-center gap-1 text-[#151922] cursor-pointer whitespace-nowrap focus-visible:outline-2 focus-visible:outline-amber-400"
            >
              <span
                aria-hidden="true"
                className="absolute top-2 right-2.5 w-2 h-2 rounded-full transition-all duration-150"
                style={{
                  backgroundColor: isPlaying ? '#ff9d00' : '#3a414d',
                  boxShadow: isPlaying
                    ? '0 0 8px rgba(255, 165, 0, 0.95), 0 0 12px rgba(255, 140, 0, 0.6)'
                    : 'inset 0 1px 1px rgba(0,0,0,0.6)',
                }}
              />
              {isPlaying ? (
                <Pause className="w-7 h-7 sm:w-8 sm:h-8 text-[#151922]" />
              ) : (
                <Play className="w-7 h-7 sm:w-8 sm:h-8 text-[#151922] ml-0.5" />
              )}
              <span className="font-display text-xs font-extrabold tracking-widest text-[#1a1f28]">
                {isPlaying ? 'PAUSE' : 'PLAY'}
              </span>
            </button>

            <button
              type="button"
              onClick={onNext}
              aria-label="Siguiente pista"
              className="deck-key rounded-lg h-16 sm:h-[72px] flex flex-col items-center justify-center gap-1 text-[#1a1f28] cursor-pointer whitespace-nowrap focus-visible:outline-2 focus-visible:outline-amber-400"
            >
              <SkipForward className="w-6 h-6 sm:w-7 sm:h-7" />
              <span className="font-display text-[11px] font-bold tracking-wider text-[#353e4c]">FF</span>
            </button>
          </div>

          {/* Row 2: Playback Modes with Glowing Green LED Circle Indicators (No sunken state) */}
          <div className="grid grid-cols-2 gap-2.5">
            <button
              type="button"
              onClick={onToggleShuffle}
              aria-pressed={shuffle}
              className="deck-key min-h-[48px] px-3 rounded-md flex items-center justify-center gap-2.5 text-[#1a1f28] cursor-pointer whitespace-nowrap focus-visible:outline-2 focus-visible:outline-amber-400"
            >
              <span
                aria-hidden="true"
                className="w-2.5 h-2.5 rounded-full shrink-0 transition-all duration-150"
                style={{
                  backgroundColor: shuffle ? '#22ff66' : '#1b2d20',
                  border: shuffle ? '1px solid #b4ffd0' : '1px solid #3c4b41',
                  boxShadow: shuffle
                    ? '0 0 8px rgba(34, 255, 102, 0.95), 0 0 14px rgba(16, 210, 76, 0.7), inset 0 1px 1px rgba(255, 255, 255, 0.75)'
                    : 'inset 0 1px 2px rgba(0, 0, 0, 0.75)',
                }}
              />
              <Shuffle className="w-4 h-4 shrink-0 text-[#1a1f28]" />
              <span className="font-display text-xs font-bold tracking-wider">SHUFFLE</span>
            </button>

            <button
              type="button"
              onClick={onCycleRepeat}
              aria-label="Modo repetición"
              aria-pressed={repeatMode !== 'off'}
              className="deck-key min-h-[48px] px-3 rounded-md flex items-center justify-center gap-2.5 text-[#1a1f28] cursor-pointer whitespace-nowrap focus-visible:outline-2 focus-visible:outline-amber-400"
            >
              <span
                aria-hidden="true"
                className="w-2.5 h-2.5 rounded-full shrink-0 transition-all duration-150"
                style={{
                  backgroundColor: repeatMode !== 'off' ? '#22ff66' : '#1b2d20',
                  border: repeatMode !== 'off' ? '1px solid #b4ffd0' : '1px solid #3c4b41',
                  boxShadow:
                    repeatMode !== 'off'
                      ? '0 0 8px rgba(34, 255, 102, 0.95), 0 0 14px rgba(16, 210, 76, 0.7), inset 0 1px 1px rgba(255, 255, 255, 0.75)'
                      : 'inset 0 1px 2px rgba(0, 0, 0, 0.75)',
                }}
              />
              {repeatMode === 'one' ? (
                <Repeat1 className="w-4 h-4 shrink-0 text-[#1a1f28]" />
              ) : (
                <Repeat className="w-4 h-4 shrink-0 text-[#1a1f28]" />
              )}
              <span className="font-display text-xs font-bold tracking-wider">
                {repeatMode === 'off' ? 'REPEAT' : repeatMode === 'all' ? 'REP ALL' : 'REP 1'}
              </span>
            </button>
          </div>

          {/* Row 3: Enlarged Full-Width Master Volume Strip with Aluminum Fader Scale */}
          <div className="flex items-center gap-3 bg-[#101216] border-2 border-[#331c0a] rounded-md px-3.5 py-1.5 min-h-[64px] shadow-[inset_0_2px_6px_rgba(0,0,0,0.85),0_1px_0_rgba(255,220,175,0.22)]">
            <button
              type="button"
              onClick={onToggleMute}
              aria-label={isMuted ? 'Activar sonido' : 'Silenciar'}
              className="min-w-[42px] min-h-[42px] flex items-center justify-center text-amber-400/90 hover:text-amber-300 cursor-pointer shrink-0"
            >
              {isMuted || volume === 0 ? <VolumeX className="w-5 h-5" /> : <Volume2 className="w-5 h-5" />}
            </button>
            <div className="relative flex-1 flex items-center px-2 py-2 rounded-md bg-[#090b0f] border border-[#242832]">
              <div
                aria-hidden="true"
                className="pointer-events-none absolute inset-x-3 top-1/2 -translate-y-1/2 h-6 opacity-40"
                style={{
                  backgroundImage:
                    'repeating-linear-gradient(90deg, #9aa3b2 0px, #9aa3b2 1px, transparent 1px, transparent 14px)',
                }}
              />
              <input
                type="range"
                min={0}
                max={1}
                step={0.02}
                value={isMuted ? 0 : volume}
                onChange={(e) => onChangeVolume(Number(e.target.value))}
                aria-label="Volumen maestro"
                className="retro-slider-lg relative z-10 w-full h-9"
              />
            </div>
            <span className="font-mono-tech text-sm font-semibold text-amber-300/90 w-11 text-right shrink-0">
              {Math.round((isMuted ? 0 : volume) * 100)}%
            </span>
          </div>

          {/* Row 4: Navigation Cassette Deck Keys (2 equal aligned columns) */}
          <div className="grid grid-cols-2 gap-2.5">
            <button
              type="button"
              onClick={() => onNavigate('library')}
              className="deck-key rounded-lg min-h-[52px] px-3 flex items-center justify-center gap-2.5 text-[#1a1f28] cursor-pointer whitespace-nowrap focus-visible:outline-2 focus-visible:outline-amber-400"
            >
              <Library className="w-5 h-5 text-[#222834] shrink-0" />
              <span className="font-display text-sm font-bold tracking-wider">BIBLIOTECA</span>
            </button>

            <button
              type="button"
              onClick={() => onNavigate('eq')}
              className="deck-key rounded-lg min-h-[52px] px-3 flex items-center justify-center gap-2.5 text-[#1a1f28] cursor-pointer whitespace-nowrap focus-visible:outline-2 focus-visible:outline-amber-400"
            >
              <SlidersHorizontal className="w-5 h-5 text-[#222834] shrink-0" />
              <span className="font-display text-sm font-bold tracking-wider">EQ &amp; FX</span>
            </button>
          </div>
        </div>
      </div>
    </div>
  );
};
