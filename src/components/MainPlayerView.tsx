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
    <div className="flex flex-col md:grid md:grid-cols-12 gap-3 sm:gap-4 h-full w-full p-2.5 sm:p-4 overflow-y-auto md:overflow-hidden deck-scroll">
      {/* LEFT STAGE: Unified Dark Hardware Display Housing + Compact Brushed Aluminum Scrubber Plate Aligned with Bottom Deck Keys */}
      <div className="md:col-span-6 flex flex-col justify-between gap-2 sm:gap-2.5 min-h-0">
        {/* TOP HOUSING: Black VFD / Album Display Window */}
        <div className="flex-1 min-h-0 flex flex-col bg-[#0c0e12] border-2 border-[#231206] rounded-lg p-2 sm:p-2.5 shadow-[inset_0_2px_10px_rgba(0,0,0,0.9),0_2px_6px_rgba(0,0,0,0.55)]">
          <div className="flex-1 min-h-0 bg-[#050608] border border-[#1f242e] rounded-md p-3 sm:p-4 flex flex-col justify-between gap-2.5 sm:gap-3 shadow-[inset_0_4px_16px_rgba(0,0,0,0.95)]">
            {/* Upper Row: Cover Art + VFD Digital Clock (No Countdown) */}
            <div className="flex flex-row items-center gap-3.5 sm:gap-4 flex-1 min-h-0">
              {/* Album Cover Artwork (~3% larger) */}
              <div className="relative w-[100px] h-[100px] sm:w-[134px] sm:h-[134px] lg:w-[166px] lg:h-[166px] aspect-square shrink-0 rounded border border-[#2c313c] bg-[#14171e] overflow-hidden shadow-[0_6px_16px_rgba(0,0,0,0.85)]">
                {!imgError ? (
                  <img
                    src={currentTrack.coverUrl}
                    alt={`Carátula de ${currentTrack.title}`}
                    referrerPolicy="no-referrer"
                    onError={() => setImgError(true)}
                    className="w-full h-full object-cover"
                  />
                ) : (
                  <div className="w-full h-full flex flex-col items-center justify-center bg-gradient-to-br from-[#231b0e] via-[#13161c] to-[#0a0b0e] p-2.5 text-center">
                    <Disc3 className="w-10 h-10 text-amber-400/80 mb-1.5" />
                    <span className="font-display text-xs text-amber-200/90 line-clamp-2">
                      {currentTrack.title}
                    </span>
                  </div>
                )}
                <div
                  className="pointer-events-none absolute inset-0"
                  style={{
                    background: 'linear-gradient(135deg, rgba(255,255,255,0.12) 0%, transparent 45%)',
                  }}
                />
              </div>

              {/* Right Side VFD Tape Type & Large Glowing Amber Time Readout */}
              <div className="flex flex-col justify-center min-w-0 flex-1 gap-1.5">
                <div className="text-[11px] font-mono-tech uppercase tracking-widest text-amber-400/85 truncate">
                  {currentTrack.tapeType}
                </div>
                <div className="font-mono-tech text-3xl sm:text-4xl lg:text-5xl font-bold tracking-wider amber-glow-text leading-none">
                  {formatTime(currentTime)}
                </div>
              </div>
            </div>

            {/* Bottom Row Inside Display: Track Info Left-Aligned Directly Below Cover Art */}
            <div className="w-full min-w-0 text-left shrink-0">
              <h1 className="font-display text-lg sm:text-xl lg:text-2xl font-bold tracking-wide text-[#f7f1e3] truncate text-left">
                {currentTrack.title}
              </h1>

              <div className="flex items-center justify-start gap-2 mt-0.5 text-left">
                <p className="text-xs sm:text-sm text-amber-200/80 truncate">
                  {currentTrack.artist} · {currentTrack.album}
                </p>
                <span className="font-mono-tech text-xs font-bold uppercase text-amber-400 shrink-0 tracking-wider">
                  .{resolvedExt}
                </span>
              </div>

              {playbackError && (
                <p className="text-xs text-red-400 font-medium mt-1 leading-snug text-left">
                  {playbackError}
                </p>
              )}
            </div>
          </div>
        </div>

        {/* BOTTOM MODULE: Lower-Profile Brushed Aluminum Scrubber Plate Aligned with Bottom Buttons */}
        <div className="scrubber-aluminum-plate shrink-0 rounded-md border border-[#626c7a] px-3 sm:px-4 py-1 sm:py-1.5 min-h-[50px] flex flex-col justify-center gap-0.5">
          <div className="flex items-center justify-between gap-2 leading-none">
            <span className="font-mono-tech text-[11px] font-bold text-[#343c48]">
              {formatTime(currentTime)}
            </span>
            <span className="font-display text-[11px] sm:text-xs font-extrabold tracking-[0.2em] text-[#171c24] uppercase">
              PROGRESO
            </span>
            <span className="font-mono-tech text-[11px] font-bold text-[#343c48]">
              {formatTime(effectiveDuration)}
            </span>
          </div>

          <div className="relative flex items-center py-0.5">
            {/* Upper & Lower Engraved Scale Tick Marks on Aluminum Plate */}
            <div
              aria-hidden="true"
              className="pointer-events-none absolute inset-x-3 top-0 h-1.5 opacity-75"
              style={{
                backgroundImage:
                  'repeating-linear-gradient(90deg, #1b2029 0px, #1b2029 1.5px, transparent 1.5px, transparent 22px)',
              }}
            />
            <div
              aria-hidden="true"
              className="pointer-events-none absolute inset-x-3 bottom-0 h-1.5 opacity-75"
              style={{
                backgroundImage:
                  'repeating-linear-gradient(90deg, #1b2029 0px, #1b2029 1.5px, transparent 1.5px, transparent 22px)',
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
              className="retro-slider-lg relative z-10 w-full h-7"
            />
          </div>
        </div>
      </div>

      {/* RIGHT STAGE: Dual Amber VU Meters + Engraved Wood Labels + Tactile Brushed-Silver Deck Controls */}
      <div className="md:col-span-6 flex flex-col justify-between gap-2 sm:gap-2.5 min-h-0">
        {/* 1. Dual Analog Needle VU Meters Inset */}
        <div className="bg-[#0c0e12] border-2 border-[#231206] rounded-lg p-1.5 sm:p-2 shrink-0 shadow-[inset_0_2px_8px_rgba(0,0,0,0.9),0_2px_6px_rgba(0,0,0,0.55)]">
          <AmberVuMeter isPlaying={isPlaying} nightBrightness={nightBrightness} />
        </div>

        {/* 2. Primary Transport Keys with Engraved Labels Above & Glowing Play LED Below */}
        <div className="flex flex-col gap-1.5 shrink-0">
          <div className="grid grid-cols-3 gap-2.5">
            {/* REW */}
            <div className="flex flex-col items-center gap-1">
              <span className="font-display text-[11px] font-bold tracking-[0.18em] text-[#efe0c6] drop-shadow-[0_1px_2px_rgba(0,0,0,0.9)]">
                « REW
              </span>
              <button
                type="button"
                onClick={onPrev}
                aria-label="Pista anterior"
                className="deck-key w-full rounded-md h-12 sm:h-[52px] flex items-center justify-center text-[#1a1f28] cursor-pointer focus-visible:outline-2 focus-visible:outline-amber-400"
              >
                <SkipBack className="w-6 h-6 fill-[#1a1f28]" />
              </button>
            </div>

            {/* PLAY / PAUSE */}
            <div className="flex flex-col items-center gap-1">
              <span className="font-display text-[11px] font-bold tracking-[0.18em] text-[#efe0c6] drop-shadow-[0_1px_2px_rgba(0,0,0,0.9)]">
                {isPlaying ? 'PAUSE' : 'PLAY'}
              </span>
              <button
                type="button"
                onClick={onTogglePlay}
                aria-label={isPlaying ? 'Pausar reproducción' : 'Iniciar reproducción'}
                className="deck-key w-full rounded-md h-12 sm:h-[52px] flex items-center justify-center cursor-pointer focus-visible:outline-2 focus-visible:outline-amber-400"
              >
                {isPlaying ? (
                  <Pause className="w-6 h-6 text-[#d97706] fill-[#f59e0b]" />
                ) : (
                  <Play className="w-6 h-6 text-[#d97706] fill-[#f59e0b] ml-0.5" />
                )}
              </button>
            </div>

            {/* FF */}
            <div className="flex flex-col items-center gap-1">
              <span className="font-display text-[11px] font-bold tracking-[0.18em] text-[#efe0c6] drop-shadow-[0_1px_2px_rgba(0,0,0,0.9)]">
                FF »
              </span>
              <button
                type="button"
                onClick={onNext}
                aria-label="Siguiente pista"
                className="deck-key w-full rounded-md h-12 sm:h-[52px] flex items-center justify-center text-[#1a1f28] cursor-pointer focus-visible:outline-2 focus-visible:outline-amber-400"
              >
                <SkipForward className="w-6 h-6 fill-[#1a1f28]" />
              </button>
            </div>
          </div>

          {/* 3. Shuffle & Repeat Row with Center Glowing Amber Play Pilot LED */}
          <div className="grid grid-cols-[1fr_auto_1fr] items-center gap-2 pt-0.5">
            {/* SHUFFLE */}
            <button
              type="button"
              onClick={onToggleShuffle}
              aria-pressed={shuffle}
              className="flex items-center justify-start gap-2.5 min-h-[44px] px-1 cursor-pointer group focus-visible:outline-2 focus-visible:outline-amber-400 rounded"
            >
              <span
                aria-hidden="true"
                className="w-3 h-3 rounded-full shrink-0 transition-all duration-150"
                style={{
                  backgroundColor: shuffle ? '#22ff66' : '#182b1e',
                  border: shuffle ? '1px solid #b8ffd2' : '1px solid #2b352d',
                  boxShadow: shuffle
                    ? '0 0 10px rgba(34, 255, 102, 0.95), 0 0 16px rgba(16, 210, 76, 0.75), inset 0 1px 1px rgba(255, 255, 255, 0.85)'
                    : 'inset 0 1px 2px rgba(0, 0, 0, 0.85)',
                }}
              />
              <div className="flex flex-col items-center gap-0.5 flex-1">
                <span className="font-display text-[10px] font-bold tracking-[0.16em] text-[#efe0c6] drop-shadow-[0_1px_2px_rgba(0,0,0,0.9)]">
                  SHUFFLE
                </span>
                <span className="deck-key w-full h-7 rounded flex items-center justify-center gap-1.5 text-[#1a1f28]">
                  <Shuffle className="w-3.5 h-3.5" />
                </span>
              </div>
            </button>

            {/* Center Glowing Amber Play Status Pilot LED */}
            <div className="flex flex-col items-center justify-start self-start pt-0.5 px-1">
              <span
                aria-hidden="true"
                className="w-3.5 h-3.5 rounded-full transition-all duration-150"
                style={{
                  backgroundColor: isPlaying ? '#ff9d14' : '#3d2207',
                  border: isPlaying ? '1px solid #ffe0a3' : '1px solid #241305',
                  boxShadow: isPlaying
                    ? '0 0 12px rgba(255, 162, 0, 0.98), 0 0 20px rgba(255, 120, 0, 0.7), inset 0 1px 2px rgba(255, 255, 255, 0.8)'
                    : 'inset 0 1px 3px rgba(0, 0, 0, 0.9)',
                }}
              />
            </div>

            {/* REPEAT */}
            <button
              type="button"
              onClick={onCycleRepeat}
              aria-label="Modo repetición"
              aria-pressed={repeatMode !== 'off'}
              className="flex items-center justify-end gap-2.5 min-h-[44px] px-1 cursor-pointer group focus-visible:outline-2 focus-visible:outline-amber-400 rounded"
            >
              <div className="flex flex-col items-center gap-0.5 flex-1">
                <span className="font-display text-[10px] font-bold tracking-[0.16em] text-[#efe0c6] drop-shadow-[0_1px_2px_rgba(0,0,0,0.9)] whitespace-nowrap">
                  {repeatMode === 'off' ? 'REPEAT' : repeatMode === 'all' ? 'REP ALL' : 'REP 1'}
                </span>
                <span className="deck-key w-full h-7 rounded flex items-center justify-center gap-1.5 text-[#1a1f28]">
                  {repeatMode === 'one' ? (
                    <Repeat1 className="w-3.5 h-3.5" />
                  ) : (
                    <Repeat className="w-3.5 h-3.5" />
                  )}
                </span>
              </div>
              <span
                aria-hidden="true"
                className="w-3 h-3 rounded-full shrink-0 transition-all duration-150"
                style={{
                  backgroundColor: repeatMode !== 'off' ? '#22ff66' : '#182b1e',
                  border: repeatMode !== 'off' ? '1px solid #b8ffd2' : '1px solid #2b352d',
                  boxShadow:
                    repeatMode !== 'off'
                      ? '0 0 10px rgba(34, 255, 102, 0.95), 0 0 16px rgba(16, 210, 76, 0.75), inset 0 1px 1px rgba(255, 255, 255, 0.85)'
                      : 'inset 0 1px 2px rgba(0, 0, 0, 0.85)',
                }}
              />
            </button>
          </div>
        </div>

        {/* 4. Master Volume Housing with Engraved Header & Wide Square Aluminum Fader */}
        <div className="flex flex-col gap-1 shrink-0">
          <div className="flex items-center justify-center">
            <span className="font-display text-[11px] font-bold tracking-[0.22em] text-[#efe0c6] drop-shadow-[0_1px_2px_rgba(0,0,0,0.9)]">
              VOLUME
            </span>
          </div>
          <div className="flex items-center gap-2.5 bg-[#0c0e12] border-2 border-[#231206] rounded-md px-2.5 py-2 min-h-[62px] shadow-[inset_0_2px_10px_rgba(0,0,0,0.92),0_1px_0_rgba(255,215,170,0.16)]">
            <button
              type="button"
              onClick={onToggleMute}
              aria-label={isMuted ? 'Activar sonido' : 'Silenciar'}
              className="min-w-[44px] min-h-[44px] flex items-center justify-center text-amber-400/90 hover:text-amber-300 cursor-pointer shrink-0 rounded"
            >
              {isMuted || volume === 0 ? <VolumeX className="w-5 h-5" /> : <Volume2 className="w-5 h-5" />}
            </button>

            <div className="relative flex-1 flex items-center py-2 px-1">
              <div
                aria-hidden="true"
                className="pointer-events-none absolute inset-x-2 top-0.5 h-2 opacity-55"
                style={{
                  backgroundImage:
                    'repeating-linear-gradient(90deg, #9aa3b2 0px, #9aa3b2 1px, transparent 1px, transparent 12px)',
                }}
              />
              <div
                aria-hidden="true"
                className="pointer-events-none absolute inset-x-2 bottom-0.5 h-2 opacity-55"
                style={{
                  backgroundImage:
                    'repeating-linear-gradient(90deg, #9aa3b2 0px, #9aa3b2 1px, transparent 1px, transparent 12px)',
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
                className="retro-slider-lg retro-slider-vol relative z-10 w-full h-10"
              />
            </div>

            <span className="font-mono-tech text-xs sm:text-sm font-semibold text-amber-300/90 w-10 text-right shrink-0">
              {Math.round((isMuted ? 0 : volume) * 100)}%
            </span>
          </div>
        </div>

        {/* 5. Navigation Cassette Deck Keys (2 equal aligned columns) */}
        <div className="grid grid-cols-2 gap-2.5 shrink-0">
          <button
            type="button"
            onClick={() => onNavigate('library')}
            className="deck-key rounded-md min-h-[50px] sm:min-h-[52px] px-3 flex items-center justify-center gap-2 text-[#1a1f28] cursor-pointer whitespace-nowrap focus-visible:outline-2 focus-visible:outline-amber-400"
          >
            <Library className="w-4 h-4 text-[#222834] shrink-0" />
            <span className="font-display text-sm font-bold tracking-wider">BIBLIOTECA</span>
          </button>

          <button
            type="button"
            onClick={() => onNavigate('eq')}
            className="deck-key rounded-md min-h-[50px] sm:min-h-[52px] px-3 flex items-center justify-center gap-2 text-[#1a1f28] cursor-pointer whitespace-nowrap focus-visible:outline-2 focus-visible:outline-amber-400"
          >
            <SlidersHorizontal className="w-4 h-4 text-[#222834] shrink-0" />
            <span className="font-display text-sm font-bold tracking-wider">EQ &amp; FX</span>
          </button>
        </div>
      </div>
    </div>
  );
};
