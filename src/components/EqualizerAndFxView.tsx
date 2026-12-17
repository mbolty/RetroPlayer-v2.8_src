import React from 'react';
import { ArrowLeft, RotateCcw, Sun, Volume2 } from 'lucide-react';
import { CLASSIC_80S_PRESETS, EQ_FREQUENCIES } from '../data/presetsAndTracks';
import { AnalogEffectsState } from '../types/audio';

interface EqualizerAndFxViewProps {
  eqBands: number[];
  activePresetId: string;
  effects: AnalogEffectsState;
  nightBrightness: number;
  onChangeBand: (index: number, db: number) => void;
  onSelectPreset: (presetId: string) => void;
  onResetEq: () => void;
  onChangeEffects: (next: AnalogEffectsState) => void;
  onChangeNightBrightness: (val: number) => void;
  onBack: () => void;
}

export const EqualizerAndFxView: React.FC<EqualizerAndFxViewProps> = ({
  eqBands,
  activePresetId,
  effects,
  nightBrightness,
  onChangeBand,
  onSelectPreset,
  onResetEq,
  onChangeEffects,
  onChangeNightBrightness,
  onBack,
}) => {
  const activePreset = CLASSIC_80S_PRESETS.find((p) => p.id === activePresetId);

  return (
    <div className="flex flex-col h-full w-full p-3 sm:p-5 gap-3 sm:gap-4 overflow-y-auto deck-scroll">
      {/* Header Action Row */}
      <div className="flex flex-wrap items-center justify-between gap-2.5 shrink-0">
        <div className="flex items-center gap-3">
          <button
            type="button"
            onClick={onBack}
            className="deck-key rounded-md min-h-[48px] px-4 flex items-center gap-2 text-[#1a1f28] cursor-pointer whitespace-nowrap focus-visible:outline-2 focus-visible:outline-amber-400"
          >
            <ArrowLeft className="w-4 h-4 text-[#232934]" />
            <span className="font-display text-xs sm:text-sm font-bold tracking-wider">VOLVER AL DECK</span>
          </button>

          <div>
            <h2 className="font-display text-lg sm:text-xl font-bold tracking-wide text-[#fbf3e4] drop-shadow-[0_1px_2px_rgba(20,10,2,0.85)]">
              ECUALIZADOR GRÁFICO &amp; FX ANALÓGICOS
            </h2>
            <p className="text-xs text-[#ead4b0] font-medium drop-shadow-[0_1px_1px_rgba(20,10,2,0.75)]">
              {activePreset ? `${activePreset.name} · ${activePreset.subtitle}` : 'Curva personalizada de usuario'}
            </p>
          </div>
        </div>

        <button
          type="button"
          onClick={onResetEq}
          className="deck-key rounded-md min-h-[44px] px-3.5 flex items-center gap-2 text-[#1a1f28] cursor-pointer whitespace-nowrap focus-visible:outline-2 focus-visible:outline-amber-400"
        >
          <RotateCcw className="w-4 h-4 text-[#232934]" />
          <span className="font-display text-xs font-bold tracking-wider">PLANO 0 dB</span>
        </button>
      </div>

      {/* Main 2-Column Hardware Layout */}
      <div className="grid grid-cols-1 lg:grid-cols-12 gap-4 flex-1 min-h-0">
        {/* LEFT: 7-Band Graphic EQ + 1980s Classic Presets */}
        <div className="lg:col-span-7 flex flex-col gap-3 bg-[#101216] border-2 border-[#331c0a] rounded-lg p-3 sm:p-4 shadow-[inset_0_2px_8px_rgba(0,0,0,0.85),0_1px_0_rgba(255,235,205,0.3)]">
          {/* 80s Presets Selector */}
          <div className="flex flex-wrap gap-1.5">
            {CLASSIC_80S_PRESETS.map((preset) => {
              const selected = activePresetId === preset.id;
              return (
                <button
                  key={preset.id}
                  type="button"
                  onClick={() => onSelectPreset(preset.id)}
                  className={`min-h-[42px] px-3 rounded-md font-display text-xs font-bold tracking-wider cursor-pointer whitespace-nowrap transition-colors ${
                    selected
                      ? 'deck-key deck-key-active text-[#151922]'
                      : 'deck-key text-[#1f2632]'
                  }`}
                >
                  {preset.name}
                </button>
              );
            })}
          </div>

          {/* 7-Band Vertical Faders */}
          <div className="grid grid-cols-7 gap-1.5 sm:gap-3 flex-1 items-center bg-[#0a0b0e] border border-[#222630] rounded-md p-2.5 sm:p-4 min-h-[210px]">
            {EQ_FREQUENCIES.map((freq, idx) => {
              const val = eqBands[idx] ?? 0;
              const pct = ((val + 12) / 24) * 100;
              return (
                <div key={freq.hz} className="flex flex-col items-center justify-between h-full gap-2">
                  <span className="font-mono-tech text-[11px] font-bold amber-glow-text">
                    {val > 0 ? `+${val.toFixed(0)}` : val.toFixed(0)}
                  </span>

                  {/* Vertical Track Container */}
                  <div className="relative flex-1 w-full max-w-[36px] flex items-center justify-center py-1">
                    {/* Visual Track & Amber Fill */}
                    <div className="relative w-2 h-full min-h-[120px] rounded-full bg-[#161920] border border-[#2a2f3a] overflow-hidden pointer-events-none">
                      <div className="absolute inset-x-0 top-1/2 h-px bg-[#4a5262]" />
                      <div
                        className="absolute inset-x-0 bottom-0 bg-amber-500/80 transition-all duration-75"
                        style={{
                          height: `${pct}%`,
                          opacity: 0.35 + nightBrightness * 0.65,
                        }}
                      />
                    </div>

                    {/* Rotated Range Input for smooth touch dragging */}
                    <input
                      type="range"
                      min={-12}
                      max={12}
                      step={0.5}
                      value={val}
                      onChange={(e) => onChangeBand(idx, Number(e.target.value))}
                      aria-label={`Banda ${freq.label} Hz`}
                      className="retro-slider absolute w-[124px] h-8 -rotate-90 origin-center opacity-90"
                    />
                  </div>

                  <span className="font-display text-[11px] font-semibold tracking-wider text-[#9ea6b5]">
                    {freq.label}
                  </span>
                </div>
              );
            })}
          </div>
        </div>

        {/* RIGHT: Analog Tape Effects + Mechanical Sounds + Adjustable Night Illumination */}
        <div className="lg:col-span-5 flex flex-col justify-between gap-3 bg-[#101216] border-2 border-[#331c0a] rounded-lg p-3 sm:p-4 shadow-[inset_0_2px_8px_rgba(0,0,0,0.85),0_1px_0_rgba(255,235,205,0.3)]">
          <div className="space-y-3">
            <h3 className="font-display text-sm font-bold tracking-wider text-amber-400/90">
              PROCESADO ANALÓGICO DE CINTA
            </h3>

            {[
              {
                key: 'saturation' as const,
                label: 'Saturación Magnética',
                hint: 'Calidez armónica de cinta',
                value: effects.saturation,
              },
              {
                key: 'hiss' as const,
                label: 'Ruido de Cinta (Hiss)',
                hint: 'Soplado sutil CrO2 / Ferric',
                value: effects.hiss,
              },
              {
                key: 'flutter' as const,
                label: 'Wow & Flutter',
                hint: 'Oscilación mecánica del cabrestante',
                value: effects.flutter,
              },
              {
                key: 'stereoWide' as const,
                label: 'Amplitud Estéreo',
                hint: 'Espacialidad de cabina años 80',
                value: effects.stereoWide,
              },
            ].map((fx) => {
              const activeLevel =
                fx.value < 0.08
                  ? 'OFF'
                  : fx.value < 0.4
                    ? 'LOW'
                    : fx.value < 0.72
                      ? 'MEDIUM'
                      : 'HIGH';
              const levels = [
                { id: 'OFF', value: 0 },
                { id: 'LOW', value: 0.25 },
                { id: 'MEDIUM', value: 0.55 },
                { id: 'HIGH', value: 0.9 },
              ] as const;

              return (
                <div key={fx.key} className="bg-[#0b0d10] border border-[#222630] rounded-md px-3 py-2 space-y-2">
                  <div className="flex items-center justify-between gap-2">
                    <div>
                      <span className="text-xs sm:text-sm font-medium text-[#ece4d4]">{fx.label}</span>
                      <span className="hidden sm:inline text-xs text-[#798292] ml-2">· {fx.hint}</span>
                    </div>
                    <span className="font-mono-tech text-[11px] font-bold amber-glow-text">
                      {activeLevel}
                    </span>
                  </div>
                  <div className="grid grid-cols-4 gap-1.5">
                    {levels.map((lvl) => {
                      const isSelected = activeLevel === lvl.id;
                      const isOn = lvl.id !== 'OFF';
                      return (
                        <button
                          key={lvl.id}
                          type="button"
                          aria-pressed={isSelected}
                          onClick={() =>
                            onChangeEffects({
                              ...effects,
                              [fx.key]: lvl.value,
                            })
                          }
                          className="deck-key min-h-[38px] px-1.5 rounded flex items-center justify-center gap-1.5 cursor-pointer whitespace-nowrap focus-visible:outline-2 focus-visible:outline-amber-400"
                        >
                          <span
                            aria-hidden="true"
                            className="w-2 h-2 rounded-full shrink-0 transition-all duration-150"
                            style={{
                              backgroundColor: isSelected
                                ? isOn
                                  ? '#22ff66'
                                  : '#ef4444'
                                : '#222831',
                              border: isSelected
                                ? isOn
                                  ? '1px solid #b4ffd0'
                                  : '1px solid #fca5a5'
                                : '1px solid #414954',
                              boxShadow: isSelected
                                ? isOn
                                  ? '0 0 7px rgba(34, 255, 102, 0.92)'
                                  : '0 0 6px rgba(239, 68, 68, 0.75)'
                                : 'inset 0 1px 1px rgba(0, 0, 0, 0.7)',
                            }}
                          />
                          <span className="font-display text-[11px] font-bold tracking-wider text-[#181c24]">
                            {lvl.id}
                          </span>
                        </button>
                      );
                    })}
                  </div>
                </div>
              );
            })}

            {/* Mechanical Cassette Sounds Toggle */}
            <button
              type="button"
              onClick={() =>
                onChangeEffects({
                  ...effects,
                  mechanicalSounds: !effects.mechanicalSounds,
                })
              }
              aria-pressed={effects.mechanicalSounds}
              className={`w-full min-h-[48px] px-3.5 rounded-md flex items-center justify-between gap-2 cursor-pointer ${
                effects.mechanicalSounds ? 'deck-key deck-key-active' : 'deck-key'
              }`}
            >
              <div className="flex items-center gap-2.5 text-left">
                <Volume2 className="w-4 h-4 text-[#232934] shrink-0" />
                <div>
                  <div className="font-display text-xs sm:text-sm font-bold tracking-wider text-[#181c24]">
                    SONIDOS MECÁNICOS DE CASETE
                  </div>
                  <div className="text-[11px] text-[#3d4654]">
                    Clics de solenoide, arrastre de motor y carga de cinta
                  </div>
                </div>
              </div>
              <span className="font-mono-tech text-xs font-extrabold text-[#9a5500] shrink-0">
                {effects.mechanicalSounds ? 'ON' : 'OFF'}
              </span>
            </button>
          </div>

          {/* Adjustable Night Illumination Control */}
          <div className="bg-[#0b0d10] border border-[#2a2418] rounded-md p-3 space-y-2.5">
            <div className="flex items-center justify-between gap-2">
              <div className="flex items-center gap-2">
                <Sun className="w-4 h-4 text-amber-400" />
                <span className="font-display text-xs sm:text-sm font-bold tracking-wider text-[#f3ebda]">
                  ILUMINACIÓN NOCTURNA ÁMBAR
                </span>
              </div>
              <span className="font-mono-tech text-xs font-bold amber-glow-text">
                {Math.round(nightBrightness * 100)}%
              </span>
            </div>

            <input
              type="range"
              min={0.18}
              max={1}
              step={0.02}
              value={nightBrightness}
              onChange={(e) => onChangeNightBrightness(Number(e.target.value))}
              aria-label="Intensidad de iluminación nocturna ámbar"
              className="retro-slider w-full"
            />

            <div className="grid grid-cols-3 gap-2">
              {[
                { label: 'NOCHE', value: 0.28 },
                { label: 'CRUCERO', value: 0.62 },
                { label: 'DÍA 100%', value: 1.0 },
              ].map((preset) => (
                <button
                  key={preset.label}
                  type="button"
                  onClick={() => onChangeNightBrightness(preset.value)}
                  className={`min-h-[40px] rounded font-display text-[11px] font-bold tracking-wider cursor-pointer ${
                    Math.abs(nightBrightness - preset.value) < 0.08
                      ? 'deck-key deck-key-active text-[#181c24]'
                      : 'deck-key text-[#1f2632]'
                  }`}
                >
                  {preset.label}
                </button>
              ))}
            </div>
          </div>
        </div>
      </div>
    </div>
  );
};
