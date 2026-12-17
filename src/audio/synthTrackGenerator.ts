import { Track } from '../types/audio';

const generatedUrlCache = new Map<string, string>();

function midiToFreq(midi: number): number {
  return 440 * Math.pow(2, (midi - 69) / 12);
}

function encodeWavStereo(left: Float32Array, right: Float32Array, sampleRate: number): Blob {
  const length = left.length;
  const buffer = new ArrayBuffer(44 + length * 4);
  const view = new DataView(buffer);

  const writeStr = (offset: number, str: string) => {
    for (let i = 0; i < str.length; i++) {
      view.setUint8(offset + i, str.charCodeAt(i));
    }
  };

  writeStr(0, 'RIFF');
  view.setUint32(4, 36 + length * 4, true);
  writeStr(8, 'WAVE');
  writeStr(12, 'fmt ');
  view.setUint32(16, 16, true); // PCM chunk size
  view.setUint16(20, 1, true); // PCM format
  view.setUint16(22, 2, true); // Stereo
  view.setUint32(24, sampleRate, true);
  view.setUint32(28, sampleRate * 4, true);
  view.setUint16(32, 4, true);
  view.setUint16(34, 16, true);
  writeStr(36, 'data');
  view.setUint32(40, length * 4, true);

  let offset = 44;
  for (let i = 0; i < length; i++) {
    const l = Math.max(-0.98, Math.min(0.98, left[i]));
    const r = Math.max(-0.98, Math.min(0.98, right[i]));
    view.setInt16(offset, l < 0 ? l * 0x8000 : l * 0x7fff, true);
    view.setInt16(offset + 2, r < 0 ? r * 0x8000 : r * 0x7fff, true);
    offset += 4;
  }

  return new Blob([buffer], { type: 'audio/wav' });
}

/**
 * Generates an authentic, musical 1980s stereo synthesizer track into an in-memory WAV Blob URL.
 * Playing via HTMLAudioElement + Blob URL ensures full Android MediaSession background playback
 * while feeding real stereo audio into Web Audio EQ, Analog FX, and dual VU meters.
 */
export function getOrCreateSynthTrackUrl(track: Track): string {
  const cached = generatedUrlCache.get(track.id);
  if (cached) return cached;

  const profile = track.synthProfile ?? {
    bpm: 116,
    rootMidi: 45,
    scale: [0, 2, 3, 5, 7, 8, 10],
    chords: [
      [57, 60, 64],
      [53, 57, 60],
      [55, 59, 62],
      [52, 55, 59],
    ],
    style: 'autobahn' as const,
  };

  const sampleRate = 22050; // Crisp, fast generation (~1.5MB stereo WAV)
  const beatDur = 60 / profile.bpm;
  const barDur = beatDur * 4;
  const numBars = 16;
  const totalDur = Math.round(numBars * barDur);
  const totalSamples = Math.floor(totalDur * sampleRate);

  const left = new Float32Array(totalSamples);
  const right = new Float32Array(totalSamples);

  const stepDur = beatDur / 4; // 16th note
  let noiseState = 1337;
  const nextNoise = () => {
    noiseState = (noiseState * 16807) % 2147483647;
    return (noiseState / 2147483647) * 2 - 1;
  };

  // Precompute simple 80s stereo delay tap buffer for spatial depth
  const delaySamplesL = Math.floor(stepDur * 3 * sampleRate);
  const delaySamplesR = Math.floor(stepDur * 4 * sampleRate);

  // Melody patterns by style
  const arpPatterns: Record<string, number[]> = {
    autobahn: [0, 2, 1, 2, 0, 2, 3, 2],
    citypop: [0, 1, 2, 3, 2, 1, 3, 2],
    miami: [0, 0, 2, 1, 0, 2, 1, 2],
    synthpop: [0, 2, 0, 2, 1, 2, 0, 2],
    cruiser: [0, 1, 2, 1, 0, 2, 1, 0],
  };
  const arp = arpPatterns[profile.style] || arpPatterns.autobahn;

  // Low-pass filter state for warm analog pad & bass
  let padFilterL = 0;
  let padFilterR = 0;
  let bassFilter = 0;

  for (let i = 0; i < totalSamples; i++) {
    const t = i / sampleRate;
    const barIdx = Math.floor(t / barDur);
    const chord = profile.chords[barIdx % profile.chords.length];
    const barTime = t - barIdx * barDur;
    const beatIdx = Math.floor(barTime / beatDur);
    const beatTime = barTime - beatIdx * beatDur;
    const stepIdx = Math.floor(barTime / stepDur);
    const stepTime = barTime - stepIdx * stepDur;

    // 1. Warm Analog Juno-style Stereo Pad
    let padL = 0;
    let padR = 0;
    const padFadeIn = Math.min(1, barTime / 0.08);
    const padFadeOut = Math.min(1, (barDur - barTime) / 0.08);
    const padEnv = padFadeIn * padFadeOut * 0.16;

    for (let c = 0; c < chord.length; c++) {
      const freq = midiToFreq(chord[c]);
      const detune = 1 + (c % 2 === 0 ? 0.0032 : -0.0028);
      // Sawtooth-like warm harmonic wave
      const phase1 = (t * freq) % 1;
      const phase2 = (t * freq * detune) % 1;
      const saw1 = phase1 * 2 - 1;
      const saw2 = phase2 * 2 - 1;
      if (c % 2 === 0) {
        padL += saw1 * 0.7 + saw2 * 0.3;
        padR += saw2 * 0.7 + saw1 * 0.3;
      } else {
        padL += saw2 * 0.65 + saw1 * 0.35;
        padR += saw1 * 0.65 + saw2 * 0.35;
      }
    }
    const padCutoff = 0.14 + 0.07 * Math.sin(t * 0.6);
    padFilterL += padCutoff * (padL * padEnv - padFilterL);
    padFilterR += padCutoff * (padR * padEnv - padFilterR);

    // 2. Driving 1980s 8th/16th Octave Analog Bass
    const eighthIdx = Math.floor(barTime / (beatDur / 2));
    const eighthTime = barTime - eighthIdx * (beatDur / 2);
    const bassRoot = chord[0] - 12;
    const bassMidi = eighthIdx % 2 === 1 && profile.style !== 'miami' ? bassRoot + 12 : bassRoot;
    const bassFreq = midiToFreq(bassMidi);
    const bassEnv = Math.exp(-eighthTime * 7.5) * 0.36;
    const bassRaw = ((t * bassFreq) % 1) * 2 - 1 + (((t * bassFreq * 0.5) % 1) > 0.5 ? 0.45 : -0.45);
    bassFilter += 0.24 * (bassRaw * bassEnv - bassFilter);

    // 3. Stereo Arpeggiated Lead Synth (with gentle dynamic stereo panning)
    const noteInChord = chord[arp[stepIdx % arp.length] % chord.length] + 12;
    const leadFreq = midiToFreq(noteInChord);
    const leadEnv = Math.exp(-stepTime * 11) * (barIdx >= 2 ? 0.22 : 0.12);
    const pw = 0.35 + 0.15 * Math.sin(t * 1.4);
    const leadOsc = ((t * leadFreq) % 1) < pw ? 1 : -1;
    const pan = 0.5 + 0.38 * Math.sin(stepIdx * 0.85);
    const leadL = leadOsc * leadEnv * (1 - pan * 0.55);
    const leadR = leadOsc * leadEnv * (0.45 + pan * 0.55);

    // 4. 80s Gated Kick & Snare + Crisp Hi-Hat
    let drumL = 0;
    let drumR = 0;

    // Kick on beats 0, 1, 2, 3 (four-on-the-floor or syncopated depending on style)
    const isKickBeat = profile.style === 'miami' ? beatIdx === 0 || beatIdx === 2 : true;
    if (isKickBeat && beatTime < 0.18) {
      const kickFreq = 46 + 135 * Math.exp(-beatTime * 34);
      const kickEnv = Math.exp(-beatTime * 14) * 0.48;
      const kick = Math.sin(2 * Math.PI * kickFreq * beatTime) * kickEnv;
      drumL += kick;
      drumR += kick;
    }

    // Gated 80s Snare on beats 1 and 3
    if ((beatIdx === 1 || beatIdx === 3) && beatTime < 0.22) {
      const snareBody = Math.sin(2 * Math.PI * 185 * beatTime) * Math.exp(-beatTime * 22) * 0.24;
      const gatedNoise = nextNoise() * (beatTime < 0.12 ? 0.28 : Math.exp(-(beatTime - 0.12) * 35) * 0.28);
      drumL += snareBody + gatedNoise * 0.92;
      drumR += snareBody + gatedNoise * 1.05;
    }

    // 16th Hi-Hat (subtle stereo offset)
    if (stepTime < 0.045) {
      const hat = nextNoise() * Math.exp(-stepTime * 85) * (stepIdx % 2 === 1 ? 0.11 : 0.05);
      drumL += hat * 0.7;
      drumR += hat * 1.1;
    }

    // Mix with smooth overall fade-in/fade-out at track ends for seamless looping
    const endFade = Math.min(1, t / 0.25) * Math.min(1, (totalDur - t) / 0.5);
    let mixL = (padFilterL + bassFilter + leadL + drumL) * endFade;
    let mixR = (padFilterR + bassFilter + leadR + drumR) * endFade;

    // Add gentle stereo ping-pong echo from previous samples
    if (i > delaySamplesL) {
      mixL += right[i - delaySamplesL] * 0.18;
    }
    if (i > delaySamplesR) {
      mixR += left[i - delaySamplesR] * 0.16;
    }

    left[i] = Math.tanh(mixL * 0.9);
    right[i] = Math.tanh(mixR * 0.9);
  }

  const blob = encodeWavStereo(left, right, sampleRate);
  const url = URL.createObjectURL(blob);
  generatedUrlCache.set(track.id, url);
  return url;
}
