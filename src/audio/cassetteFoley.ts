/**
 * Realistic 1980s Car Cassette Deck Mechanical Foley Synthesizer
 * Generates solenoid clunks, spring latch snaps, tray load clicks, and DC motor whirs
 * purely via Web Audio API with zero external audio asset latency.
 */

import { retroAudioEngine } from './retroAudioEngine';

function getFoleyContext(): AudioContext | null {
  return retroAudioEngine.getSharedAudioContext();
}

function createNoiseBurst(ctx: AudioContext, durationSec: number): AudioBuffer {
  const len = Math.floor(ctx.sampleRate * durationSec);
  const buf = ctx.createBuffer(1, len, ctx.sampleRate);
  const data = buf.getChannelData(0);
  for (let i = 0; i < len; i++) {
    data[i] = Math.random() * 2 - 1;
  }
  return buf;
}

export function playMechanicalPlayClunk(enabled: boolean) {
  if (!enabled) return;
  const ctx = getFoleyContext();
  if (!ctx) return;
  const now = ctx.currentTime;

  // 1. Heavy pinch-roller solenoid engagement thump
  const osc = ctx.createOscillator();
  const gain = ctx.createGain();
  osc.type = 'triangle';
  osc.frequency.setValueAtTime(145, now);
  osc.frequency.exponentialRampToValueAtTime(42, now + 0.065);
  gain.gain.setValueAtTime(0.45, now);
  gain.gain.exponentialRampToValueAtTime(0.001, now + 0.075);
  osc.connect(gain).connect(ctx.destination);
  osc.start(now);
  osc.stop(now + 0.08);

  // 2. Plastic/metal mechanical latch snap
  const noise = ctx.createBufferSource();
  noise.buffer = createNoiseBurst(ctx, 0.035);
  const bp = ctx.createBiquadFilter();
  bp.type = 'bandpass';
  bp.frequency.setValueAtTime(2400, now);
  bp.Q.setValueAtTime(2.8, now);
  const nGain = ctx.createGain();
  nGain.gain.setValueAtTime(0.32, now);
  nGain.gain.exponentialRampToValueAtTime(0.001, now + 0.03);
  noise.connect(bp).connect(nGain).connect(ctx.destination);
  noise.start(now + 0.012);

  // 3. Capstan DC motor spin-up hum
  const motor = ctx.createOscillator();
  const mGain = ctx.createGain();
  motor.type = 'sawtooth';
  motor.frequency.setValueAtTime(85, now + 0.02);
  motor.frequency.exponentialRampToValueAtTime(165, now + 0.18);
  const mLp = ctx.createBiquadFilter();
  mLp.type = 'lowpass';
  mLp.frequency.setValueAtTime(420, now);
  mGain.gain.setValueAtTime(0.001, now);
  mGain.gain.linearRampToValueAtTime(0.06, now + 0.05);
  mGain.gain.exponentialRampToValueAtTime(0.001, now + 0.22);
  motor.connect(mLp).connect(mGain).connect(ctx.destination);
  motor.start(now + 0.015);
  motor.stop(now + 0.23);
}

export function playMechanicalStopClack(enabled: boolean) {
  if (!enabled) return;
  const ctx = getFoleyContext();
  if (!ctx) return;
  const now = ctx.currentTime;

  // Sharp spring release snap
  const noise = ctx.createBufferSource();
  noise.buffer = createNoiseBurst(ctx, 0.045);
  const bp = ctx.createBiquadFilter();
  bp.type = 'bandpass';
  bp.frequency.setValueAtTime(3100, now);
  bp.Q.setValueAtTime(3.2, now);
  const nGain = ctx.createGain();
  nGain.gain.setValueAtTime(0.36, now);
  nGain.gain.exponentialRampToValueAtTime(0.001, now + 0.04);
  noise.connect(bp).connect(nGain).connect(ctx.destination);
  noise.start(now);

  // Secondary damped body thud
  const osc = ctx.createOscillator();
  const gain = ctx.createGain();
  osc.type = 'sine';
  osc.frequency.setValueAtTime(110, now + 0.01);
  osc.frequency.exponentialRampToValueAtTime(38, now + 0.06);
  gain.gain.setValueAtTime(0.28, now + 0.01);
  gain.gain.exponentialRampToValueAtTime(0.001, now + 0.065);
  osc.connect(gain).connect(ctx.destination);
  osc.start(now + 0.01);
  osc.stop(now + 0.07);
}

export function playCassetteInsertSound(enabled: boolean) {
  if (!enabled) return;
  const ctx = getFoleyContext();
  if (!ctx) return;
  const now = ctx.currentTime;

  // Stage 1: Tray slide plastic friction
  const slide = ctx.createBufferSource();
  slide.buffer = createNoiseBurst(ctx, 0.14);
  const bp = ctx.createBiquadFilter();
  bp.type = 'bandpass';
  bp.frequency.setValueAtTime(1400, now);
  bp.frequency.linearRampToValueAtTime(900, now + 0.14);
  const sGain = ctx.createGain();
  sGain.gain.setValueAtTime(0.14, now);
  sGain.gain.exponentialRampToValueAtTime(0.001, now + 0.14);
  slide.connect(bp).connect(sGain).connect(ctx.destination);
  slide.start(now);

  // Stage 2: Cassette locking thunk
  const lockOsc = ctx.createOscillator();
  const lGain = ctx.createGain();
  lockOsc.type = 'triangle';
  lockOsc.frequency.setValueAtTime(170, now + 0.12);
  lockOsc.frequency.exponentialRampToValueAtTime(48, now + 0.21);
  lGain.gain.setValueAtTime(0.42, now + 0.12);
  lGain.gain.exponentialRampToValueAtTime(0.001, now + 0.22);
  lockOsc.connect(lGain).connect(ctx.destination);
  lockOsc.start(now + 0.12);
  lockOsc.stop(now + 0.23);
}

export function playMotorSeekWhir(enabled: boolean) {
  if (!enabled) return;
  const ctx = getFoleyContext();
  if (!ctx) return;
  const now = ctx.currentTime;

  // Mechanical relay click + brief high-speed spool motor
  const click = ctx.createBufferSource();
  click.buffer = createNoiseBurst(ctx, 0.025);
  const hp = ctx.createBiquadFilter();
  hp.type = 'highpass';
  hp.frequency.setValueAtTime(1900, now);
  const cGain = ctx.createGain();
  cGain.gain.setValueAtTime(0.26, now);
  cGain.gain.exponentialRampToValueAtTime(0.001, now + 0.024);
  click.connect(hp).connect(cGain).connect(ctx.destination);
  click.start(now);

  const motor = ctx.createOscillator();
  const mGain = ctx.createGain();
  motor.type = 'sawtooth';
  motor.frequency.setValueAtTime(220, now + 0.015);
  motor.frequency.exponentialRampToValueAtTime(440, now + 0.09);
  motor.frequency.exponentialRampToValueAtTime(260, now + 0.16);
  const lp = ctx.createBiquadFilter();
  lp.type = 'lowpass';
  lp.frequency.setValueAtTime(900, now);
  mGain.gain.setValueAtTime(0.001, now);
  mGain.gain.linearRampToValueAtTime(0.07, now + 0.04);
  mGain.gain.exponentialRampToValueAtTime(0.001, now + 0.17);
  motor.connect(lp).connect(mGain).connect(ctx.destination);
  motor.start(now + 0.015);
  motor.stop(now + 0.18);
}

export function playTactileButtonClick(enabled: boolean) {
  if (!enabled) return;
  const ctx = getFoleyContext();
  if (!ctx) return;
  const now = ctx.currentTime;

  const osc = ctx.createOscillator();
  const gain = ctx.createGain();
  osc.type = 'sine';
  osc.frequency.setValueAtTime(1650, now);
  osc.frequency.exponentialRampToValueAtTime(480, now + 0.014);
  gain.gain.setValueAtTime(0.14, now);
  gain.gain.exponentialRampToValueAtTime(0.001, now + 0.016);
  osc.connect(gain).connect(ctx.destination);
  osc.start(now);
  osc.stop(now + 0.018);
}
