import { EQ_FREQUENCIES } from '../data/presetsAndTracks';
import { AnalogEffectsState, StereoVuLevels, Track } from '../types/audio';
import { getOrCreateSynthTrackUrl } from './synthTrackGenerator';

interface BoundListener {
  type: string;
  fn: EventListenerOrEventListenerObject;
}

/**
 * Full Web Audio + HTMLAudioElement Retro Car Deck Engine.
 * Hardened against Rockchip / Android car head-unit sleep/wake cycles:
 * - Single shared AudioContext with latencyHint: 'playback'
 * - Full teardown & rebuild of AudioContext + HTMLAudioElement across hardware sleep
 *   so stale AudioTrack/HAL buffers never stutter on ignition ON.
 */
export class RetroAudioEngine {
  private audioEl: HTMLAudioElement;
  private ctx: AudioContext | null = null;
  private sourceNode: MediaElementAudioSourceNode | null = null;
  private eqFilters: BiquadFilterNode[] = [];
  private shaperNode: WaveShaperNode | null = null;
  private dryGain: GainNode | null = null;
  private wetGain: GainNode | null = null;
  private delayNode: DelayNode | null = null;
  private flutterLfo: OscillatorNode | null = null;
  private flutterDepth: GainNode | null = null;
  private hissSrc: AudioBufferSourceNode | null = null;
  private hissGain: GainNode | null = null;
  private wideDelay: DelayNode | null = null;
  private wideGain: GainNode | null = null;
  private masterGain: GainNode | null = null;
  private analyserL: AnalyserNode | null = null;
  private analyserR: AnalyserNode | null = null;
  private timeDataL = new Float32Array(2048);
  private timeDataR = new Float32Array(2048);

  private needleL = 0;
  private needleR = 0;
  private smoothTargetL = 0;
  private smoothTargetR = 0;
  private peakHoldUntilL = 0;
  private peakHoldUntilR = 0;
  private vuHistory: Array<{ time: number; left: number; right: number }> = [];
  private lastVuSampleTime = 0;
  private retryDecodePromise: Promise<boolean> | null = null;
  private retryDecodeSourceKey: string | null = null;

  private isGraphReady = false;
  private currentEq: number[] = [0, 0, 0, 0, 0, 0, 0];
  private currentFx: AnalogEffectsState = {
    saturation: 0.35,
    hiss: 0.18,
    flutter: 0.12,
    stereoWide: 0.25,
    mechanicalSounds: true,
  };
  private currentVolume = 0.85;
  private isMuted = false;

  private pauseSuspendTimer: number | null = null;
  private wakeResumeTimer: number | null = null;
  private boundListeners: BoundListener[] = [];

  private activeTrack: Track | null = null;
  private resumeTrackAfterWake: Track | null = null;
  private resumeTimeAfterWake = 0;
  private pendingInitialSeek: number | null = null;
  private initialSeekToken = 0;
  private cleanupPendingSeekListeners: (() => void) | null = null;

  constructor() {
    this.audioEl = this.createFreshAudioElement();
  }

  private createFreshAudioElement(): HTMLAudioElement {
    const el = new Audio();
    el.preload = 'auto';
    el.setAttribute('playsinline', 'true');
    for (const item of this.boundListeners) {
      el.addEventListener(item.type, item.fn);
    }
    return el;
  }

  public get element(): HTMLAudioElement {
    return this.audioEl;
  }

  public getPendingSeekSeconds(): number | null {
    return this.pendingInitialSeek;
  }

  public getWakeResumeSnapshot(): { track: Track; position: number } | null {
    if (!this.resumeTrackAfterWake) return null;
    return {
      track: this.resumeTrackAfterWake,
      position: this.resumeTimeAfterWake,
    };
  }

  private clearPendingSeekHandlers(): void {
    this.initialSeekToken++;
    if (this.cleanupPendingSeekListeners) {
      this.cleanupPendingSeekListeners();
      this.cleanupPendingSeekListeners = null;
    }
    this.pendingInitialSeek = null;
  }

  private attachPendingSeekHandlers(targetSeconds: number): void {
    this.clearPendingSeekHandlers();
    if (!Number.isFinite(targetSeconds) || targetSeconds <= 0.25) return;

    const token = this.initialSeekToken;
    this.pendingInitialSeek = targetSeconds;
    const targetEl = this.audioEl;
    const events = ['loadedmetadata', 'loadeddata', 'canplay', 'playing'] as const;

    const detach = () => {
      for (const ev of events) {
        targetEl.removeEventListener(ev, handleEvent);
      }
      if (this.cleanupPendingSeekListeners === detach) {
        this.cleanupPendingSeekListeners = null;
      }
    };

    const handleEvent = (ev: Event) => {
      if (token !== this.initialSeekToken || this.audioEl !== targetEl || this.pendingInitialSeek === null) {
        detach();
        return;
      }
      if (targetEl.readyState < 1) return;

      const dur = targetEl.duration;
      const bounded =
        Number.isFinite(dur) && dur > 0
          ? Math.max(0, Math.min(targetSeconds, Math.max(0, dur - 0.35)))
          : Math.max(0, targetSeconds);

      if (Math.abs(targetEl.currentTime - bounded) > 0.9) {
        try {
          targetEl.currentTime = bounded;
        } catch {
          return;
        }
      }

      const landed = Math.abs(targetEl.currentTime - bounded) <= 1.5;
      const shouldFinalize =
        ev.type === 'playing' || (ev.type === 'canplay' && targetEl.paused);

      if (landed && shouldFinalize) {
        this.pendingInitialSeek = null;
        detach();
      }
    };

    this.cleanupPendingSeekListeners = detach;
    for (const ev of events) {
      targetEl.addEventListener(ev, handleEvent);
    }

    if (targetEl.readyState >= 1) {
      handleEvent(new Event(targetEl.paused ? 'canplay' : 'playing'));
    }
  }

  public onElementEvent(type: string, fn: EventListenerOrEventListenerObject): void {
    this.boundListeners.push({ type, fn });
    this.audioEl.addEventListener(type, fn);
  }

  public offElementEvent(type: string, fn: EventListenerOrEventListenerObject): void {
    this.boundListeners = this.boundListeners.filter((b) => !(b.type === type && b.fn === fn));
    this.audioEl.removeEventListener(type, fn);
  }

  public getSharedAudioContext(): AudioContext | null {
    if (typeof window === 'undefined') return null;
    if (!this.ctx || this.ctx.state === 'closed') {
      this.ensureGraph();
    } else if (this.ctx.state === 'suspended') {
      this.ctx.resume().catch(() => {});
    }
    return this.ctx;
  }

  private makeSaturationCurve(amount: number): Float32Array<ArrayBuffer> {
    const samples = 512;
    const buffer = new ArrayBuffer(samples * 4);
    const curve = new Float32Array(buffer);
    const k = amount * 14;
    for (let i = 0; i < samples; i++) {
      const x = (i * 2) / samples - 1;
      curve[i] = k < 0.05 ? x : ((1 + k) * x) / (1 + k * Math.abs(x));
    }
    return curve;
  }

  private createAudioContext(): AudioContext | null {
    const AudioCtx =
      window.AudioContext ||
      (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
    if (!AudioCtx) return null;
    try {
      return new AudioCtx({ latencyHint: 'playback' });
    } catch {
      return new AudioCtx();
    }
  }

  public ensureGraph(): void {
    if (this.isGraphReady && this.ctx && this.ctx.state !== 'closed') {
      if (this.ctx.state === 'suspended') {
        this.ctx.resume().catch(() => {});
      }
      return;
    }

    const ctx = this.createAudioContext();
    if (!ctx) return;
    this.ctx = ctx;
    this.sourceNode = this.ctx.createMediaElementSource(this.audioEl);

    // 7-Band EQ chain
    this.eqFilters = EQ_FREQUENCIES.map((f, idx) => {
      const filter = this.ctx!.createBiquadFilter();
      filter.type = idx === 0 ? 'lowshelf' : idx === EQ_FREQUENCIES.length - 1 ? 'highshelf' : 'peaking';
      filter.frequency.value = f.hz;
      filter.Q.value = idx === 0 || idx === EQ_FREQUENCIES.length - 1 ? 0.7 : 1.4;
      filter.gain.value = this.currentEq[idx] ?? 0;
      return filter;
    });

    // Analog Saturation (dry/wet parallel blend, no oversampling for clean ARM head-unit CPU usage)
    this.shaperNode = this.ctx.createWaveShaper();
    this.shaperNode.curve = this.makeSaturationCurve(this.currentFx.saturation);
    this.shaperNode.oversample = 'none';
    this.dryGain = this.ctx.createGain();
    this.wetGain = this.ctx.createGain();

    // Wow & Flutter tape capstan modulation
    this.delayNode = this.ctx.createDelay(0.1);
    this.delayNode.delayTime.value = 0.015;
    this.flutterLfo = this.ctx.createOscillator();
    this.flutterLfo.type = 'sine';
    this.flutterLfo.frequency.value = 1.8;
    this.flutterDepth = this.ctx.createGain();
    this.flutterDepth.gain.value = this.currentFx.flutter * 0.0022;
    this.flutterLfo.connect(this.flutterDepth);
    this.flutterDepth.connect(this.delayNode.delayTime);
    this.flutterLfo.start();

    // Stereo Wide (Haas ambience cross-blend)
    const wideSplitter = this.ctx.createChannelSplitter(2);
    const wideMerger = this.ctx.createChannelMerger(2);
    this.wideDelay = this.ctx.createDelay(0.05);
    this.wideDelay.delayTime.value = 0.011;
    this.wideGain = this.ctx.createGain();

    // Tape Hiss Noise Generator (1.5s loop saves RAM & startup CPU)
    const hissLen = Math.floor(this.ctx.sampleRate * 1.5);
    const hissBuf = this.ctx.createBuffer(2, hissLen, this.ctx.sampleRate);
    for (let ch = 0; ch < 2; ch++) {
      const data = hissBuf.getChannelData(ch);
      let b0 = 0, b1 = 0, b2 = 0;
      for (let i = 0; i < hissLen; i++) {
        const white = Math.random() * 2 - 1;
        b0 = 0.997 * b0 + white * 0.029;
        b1 = 0.985 * b1 + white * 0.032;
        b2 = 0.95 * b2 + white * 0.048;
        data[i] = (b0 + b1 + b2 + white * 0.06) * 0.25;
      }
    }
    this.hissSrc = this.ctx.createBufferSource();
    this.hissSrc.buffer = hissBuf;
    this.hissSrc.loop = true;
    const hissFilter = this.ctx.createBiquadFilter();
    hissFilter.type = 'bandpass';
    hissFilter.frequency.value = 3400;
    hissFilter.Q.value = 0.7;
    this.hissGain = this.ctx.createGain();
    this.hissGain.gain.value = 0;
    this.hissSrc.connect(hissFilter).connect(this.hissGain);
    this.hissSrc.start();

    // Master Gain & Pre-Fader Stereo VU Analysers (2048 samples = ~42ms window for stable bass RMS)
    this.masterGain = this.ctx.createGain();
    const vuSplitter = this.ctx.createChannelSplitter(2);
    this.analyserL = this.ctx.createAnalyser();
    this.analyserR = this.ctx.createAnalyser();
    this.analyserL.fftSize = 2048;
    this.analyserR.fftSize = 2048;

    // Connect chain: source -> EQ filters
    let node: AudioNode = this.sourceNode;
    for (const f of this.eqFilters) {
      node.connect(f);
      node = f;
    }

    const satSum = this.ctx.createGain();
    node.connect(this.dryGain);
    node.connect(this.shaperNode);
    this.shaperNode.connect(this.wetGain);
    this.dryGain.connect(satSum);
    this.wetGain.connect(satSum);

    satSum.connect(this.delayNode);

    this.delayNode.connect(wideSplitter);
    wideSplitter.connect(wideMerger, 0, 0);
    wideSplitter.connect(wideMerger, 1, 1);
    wideSplitter.connect(this.wideDelay, 0);
    this.wideDelay.connect(this.wideGain);
    this.wideGain.connect(wideMerger, 0, 1);

    // Tap VU meters PRE-fader so needles remain responsive at any cabin volume
    wideMerger.connect(vuSplitter);
    vuSplitter.connect(this.analyserL, 0);
    vuSplitter.connect(this.analyserR, 1);

    wideMerger.connect(this.masterGain);
    this.hissGain.connect(this.masterGain);
    this.masterGain.connect(this.ctx.destination);

    this.isGraphReady = true;
    this.applyEffects(this.currentFx);
    this.applyVolume(this.currentVolume, this.isMuted);
  }

  private clearTimers(): void {
    if (this.pauseSuspendTimer !== null) {
      window.clearTimeout(this.pauseSuspendTimer);
      this.pauseSuspendTimer = null;
    }
    if (this.wakeResumeTimer !== null) {
      window.clearTimeout(this.wakeResumeTimer);
      this.wakeResumeTimer = null;
    }
  }

  /**
   * Completely destroys the current AudioContext + HTMLAudioElement and creates a fresh
   * audio element so stale Android AudioHAL / AudioFlinger ring-buffers are flushed.
   */
  private async teardownAudioPipeline(): Promise<void> {
    this.clearPendingSeekHandlers();
    const oldEl = this.audioEl;
    // Remove listeners BEFORE pause/src-clear so teardown doesn't emit spurious 'pause'/'error' events to React
    for (const item of this.boundListeners) {
      oldEl.removeEventListener(item.type, item.fn);
    }
    try {
      oldEl.pause();
      oldEl.removeAttribute('src');
      oldEl.load();
    } catch {
      // Ignore
    }

    try {
      this.flutterLfo?.stop();
    } catch {
      // Ignore
    }
    try {
      this.hissSrc?.stop();
    } catch {
      // Ignore
    }
    try {
      this.sourceNode?.disconnect();
    } catch {
      // Ignore
    }
    try {
      this.masterGain?.disconnect();
    } catch {
      // Ignore
    }

    const oldCtx = this.ctx;
    this.ctx = null;
    this.sourceNode = null;
    this.eqFilters = [];
    this.shaperNode = null;
    this.dryGain = null;
    this.wetGain = null;
    this.delayNode = null;
    this.flutterLfo = null;
    this.flutterDepth = null;
    this.hissSrc = null;
    this.hissGain = null;
    this.wideDelay = null;
    this.wideGain = null;
    this.masterGain = null;
    this.analyserL = null;
    this.analyserR = null;
    this.isGraphReady = false;
    this.needleL = 0;
    this.needleR = 0;
    this.smoothTargetL = 0;
    this.smoothTargetR = 0;
    this.peakHoldUntilL = 0;
    this.peakHoldUntilR = 0;
    this.vuHistory = [];

    if (oldCtx && oldCtx.state !== 'closed') {
      try {
        await oldCtx.close();
      } catch {
        // Ignore
      }
    }

    this.audioEl = this.createFreshAudioElement();
  }

  private resolvePlayableSrc(track: Track): string {
    const baseSrc = track.audioUrl || getOrCreateSynthTrackUrl(track);
    if (
      track.fileExt?.toUpperCase() === 'OPUS' &&
      baseSrc.includes('/local-audio?') &&
      !baseSrc.includes('decode=wav') &&
      this.audioEl.canPlayType('audio/ogg; codecs="opus"') === ''
    ) {
      return `${baseSrc}&decode=wav`;
    }
    return baseSrc;
  }

  public async retryWithNativeDecode(): Promise<boolean> {
    const currentSrc = this.audioEl.src;
    if (!currentSrc || !currentSrc.includes('/local-audio?')) {
      return false;
    }

    const baseKey = currentSrc.replace(/&decode=wav\b/g, '');
    if (this.retryDecodePromise && this.retryDecodeSourceKey === baseKey) {
      return this.retryDecodePromise;
    }

    if (currentSrc.includes('decode=wav')) {
      return !this.audioEl.error && !this.audioEl.paused;
    }

    const runRetry = (async () => {
      const savedPending = this.pendingInitialSeek;
      this.ensureGraph();
      if (this.ctx && this.ctx.state === 'suspended') {
        await this.ctx.resume().catch(() => {});
      }
      this.audioEl.src = `${currentSrc}&decode=wav`;
      if (savedPending !== null && savedPending > 0.25) {
        this.attachPendingSeekHandlers(savedPending);
      }
      try {
        await this.audioEl.play();
        const ok = !this.audioEl.error;
        this.syncHissState();
        return ok;
      } catch {
        this.syncHissState();
        return false;
      }
    })();

    this.retryDecodeSourceKey = baseKey;
    this.retryDecodePromise = runRetry;
    try {
      return await runRetry;
    } finally {
      if (this.retryDecodePromise === runRetry) {
        this.retryDecodePromise = null;
        this.retryDecodeSourceKey = null;
      }
    }
  }

  public async loadAndPlay(track: Track, autoPlay: boolean, startAtSeconds = 0): Promise<boolean> {
    this.clearTimers();
    this.retryDecodePromise = null;
    this.retryDecodeSourceKey = null;
    this.vuHistory = [];
    this.activeTrack = track;
    this.resumeTrackAfterWake = null;
    this.ensureGraph();
    const src = this.resolvePlayableSrc(track);
    if (this.audioEl.src !== src) {
      this.audioEl.src = src;
    }

    if (startAtSeconds > 0.25) {
      this.attachPendingSeekHandlers(startAtSeconds);
    } else {
      this.clearPendingSeekHandlers();
    }

    this.updateMediaSession(track);
    let started = !autoPlay;
    if (autoPlay) {
      if (this.ctx && this.ctx.state === 'suspended') {
        await this.ctx.resume().catch(() => {});
      }
      try {
        await this.audioEl.play();
        started = !this.audioEl.error;
      } catch {
        started = await this.retryWithNativeDecode();
      }
    }
    this.syncHissState();
    return started;
  }

  public async play(fallbackTrack?: Track): Promise<boolean> {
    this.clearTimers();
    if (!this.audioEl.src && (fallbackTrack || this.activeTrack)) {
      const targetTrack = fallbackTrack ?? this.activeTrack!;
      const resumePos =
        this.resumeTrackAfterWake?.id === targetTrack.id
          ? this.resumeTimeAfterWake
          : this.pendingInitialSeek ?? 0;
      return this.loadAndPlay(targetTrack, true, resumePos);
    }
    this.ensureGraph();
    if (this.ctx && this.ctx.state === 'suspended') {
      await this.ctx.resume().catch(() => {});
    }
    let started = false;
    try {
      await this.audioEl.play();
      started = !this.audioEl.error;
    } catch {
      started = await this.retryWithNativeDecode();
    }
    this.syncHissState();
    return started;
  }

  public pause(): void {
    this.resumeTrackAfterWake = null;
    this.audioEl.pause();
    this.syncHissState();
    if (this.pauseSuspendTimer !== null) {
      window.clearTimeout(this.pauseSuspendTimer);
    }
    this.pauseSuspendTimer = window.setTimeout(() => {
      if (this.audioEl.paused && this.ctx && this.ctx.state === 'running') {
        this.ctx.suspend().catch(() => {});
      }
    }, 350);
  }

  public async suspendForHardwareSleep(): Promise<void> {
    this.clearTimers();
    const wasPlaying = !this.audioEl.paused && !this.audioEl.ended && Boolean(this.audioEl.src);
    const livePos = Math.max(
      Number.isFinite(this.audioEl.currentTime) ? this.audioEl.currentTime : 0,
      this.pendingInitialSeek ?? 0
    );
    if (wasPlaying && this.activeTrack) {
      this.resumeTrackAfterWake = this.activeTrack;
      this.resumeTimeAfterWake = livePos;
    } else if (!this.resumeTrackAfterWake) {
      this.resumeTrackAfterWake = null;
      this.resumeTimeAfterWake = 0;
    }

    await this.teardownAudioPipeline();
    if ('mediaSession' in navigator) {
      try {
        navigator.mediaSession.playbackState = 'paused';
      } catch {
        // Ignore
      }
    }
  }

  /**
   * Called after Rockchip head-unit ACC ON / screen wake (or deep sleep wall-clock gap).
   * Guarantees any old stale AudioContext/AudioElement is torn down, waits for AudioHAL to settle,
   * and cleanly resumes playback on a fresh buffer if audio was playing before sleep.
   */
  public async wakeFromHardwareSleep(
    onResumed?: (track: Track, pos: number, playing: boolean) => void
  ): Promise<void> {
    const wasPlayingNow = !this.audioEl.paused && !this.audioEl.ended && Boolean(this.audioEl.src);
    const livePos = Math.max(
      Number.isFinite(this.audioEl.currentTime) ? this.audioEl.currentTime : 0,
      this.pendingInitialSeek ?? 0
    );
    if (wasPlayingNow && this.activeTrack && !this.resumeTrackAfterWake) {
      this.resumeTrackAfterWake = this.activeTrack;
      this.resumeTimeAfterWake = livePos;
    }

    if (this.isGraphReady || this.ctx || this.audioEl.src) {
      await this.teardownAudioPipeline();
    }

    const trackToResume = this.resumeTrackAfterWake;
    const savedPos = this.resumeTimeAfterWake;
    if (!trackToResume) return;

    this.clearTimers();
    this.wakeResumeTimer = window.setTimeout(() => {
      this.wakeResumeTimer = null;
      const track = this.resumeTrackAfterWake;
      if (!track) return;
      this.resumeTrackAfterWake = null;
      void this.loadAndPlay(track, true, savedPos).then((started) => {
        onResumed?.(track, savedPos, started);
      });
    }, 450);
  }

  public seek(seconds: number): void {
    if (!Number.isFinite(seconds)) return;
    const clamped = Math.max(0, seconds);
    if (this.audioEl.readyState < 1) {
      if (clamped > 0.25) {
        this.attachPendingSeekHandlers(clamped);
      } else {
        this.clearPendingSeekHandlers();
      }
      return;
    }
    this.clearPendingSeekHandlers();
    const dur = this.audioEl.duration;
    const bounded = Number.isFinite(dur) && dur > 0 ? Math.min(dur, clamped) : clamped;
    this.audioEl.currentTime = bounded;
  }

  public applyEq(bands: number[]): void {
    this.currentEq = [...bands];
    this.eqFilters.forEach((f, idx) => {
      if (this.ctx) {
        f.gain.setTargetAtTime(bands[idx] ?? 0, this.ctx.currentTime, 0.02);
      } else {
        f.gain.value = bands[idx] ?? 0;
      }
    });
  }

  public applyEffects(fx: AnalogEffectsState): void {
    this.currentFx = { ...fx };
    if (!this.ctx || !this.isGraphReady) return;
    const now = this.ctx.currentTime;

    if (this.shaperNode && this.dryGain && this.wetGain) {
      this.shaperNode.curve = this.makeSaturationCurve(fx.saturation);
      this.wetGain.gain.setTargetAtTime(fx.saturation * 0.65, now, 0.03);
      this.dryGain.gain.setTargetAtTime(1 - fx.saturation * 0.35, now, 0.03);
    }
    if (this.flutterDepth) {
      this.flutterDepth.gain.setTargetAtTime(fx.flutter * 0.0024, now, 0.04);
    }
    if (this.wideGain) {
      this.wideGain.gain.setTargetAtTime(fx.stereoWide * 0.32, now, 0.03);
    }
    this.syncHissState();
  }

  public syncHissState(): void {
    if (!this.ctx || !this.hissGain) return;
    const isPlaying = !this.audioEl.paused && !this.audioEl.ended;
    const target = isPlaying ? this.currentFx.hiss * 0.048 : 0;
    this.hissGain.gain.setTargetAtTime(target, this.ctx.currentTime, 0.08);
  }

  public applyVolume(volume: number, muted: boolean): void {
    this.currentVolume = volume;
    this.isMuted = muted;
    const effective = muted ? 0 : volume;
    this.audioEl.volume = 1;
    if (this.masterGain && this.ctx) {
      this.masterGain.gain.setTargetAtTime(effective, this.ctx.currentTime, 0.02);
    } else {
      this.audioEl.volume = effective;
    }
  }

  private mapVuDbToDialNorm(vuDb: number): number {
    // Matches the exact physical tick positions on AmberVuMeter:
    // -20 dB => 0.00, -10 => 0.15, -7 => 0.27, -5 => 0.39, -3 => 0.515, 0 => 0.64, +3 => 1.00
    if (vuDb <= -22) return 0;
    if (vuDb <= -20) return ((vuDb + 22) / 2) * 0.02;
    if (vuDb <= -10) return 0.02 + ((vuDb + 20) / 10) * 0.13;
    if (vuDb <= -7) return 0.15 + ((vuDb + 10) / 3) * 0.12;
    if (vuDb <= -5) return 0.27 + ((vuDb + 7) / 2) * 0.12;
    if (vuDb <= -3) return 0.39 + ((vuDb + 5) / 2) * 0.125;
    if (vuDb <= 0) return 0.515 + ((vuDb + 3) / 3) * 0.125;
    if (vuDb <= 3) return 0.64 + (vuDb / 3) * 0.36;
    return 1.0;
  }

  public getStereoVuLevels(): StereoVuLevels {
    const now = typeof performance !== 'undefined' ? performance.now() : Date.now();
    const dt =
      this.lastVuSampleTime > 0
        ? Math.min(0.05, Math.max(0.004, (now - this.lastVuSampleTime) / 1000))
        : 0.016;
    this.lastVuSampleTime = now;

    if (!this.analyserL || !this.analyserR || this.audioEl.paused || this.isMuted || this.currentVolume <= 0.01) {
      this.vuHistory = [];
      const decayFactor = Math.exp(-9.5 * dt);
      this.smoothTargetL *= decayFactor;
      this.smoothTargetR *= decayFactor;
      this.needleL += (this.smoothTargetL - this.needleL) * (1 - Math.exp(-10 * dt));
      this.needleR += (this.smoothTargetR - this.needleR) * (1 - Math.exp(-10 * dt));
      if (this.needleL < 0.002) this.needleL = 0;
      if (this.needleR < 0.002) this.needleR = 0;
      return {
        leftNorm: this.needleL,
        rightNorm: this.needleR,
        leftPeak: false,
        rightPeak: false,
      };
    }

    this.analyserL.getFloatTimeDomainData(this.timeDataL);
    this.analyserR.getFloatTimeDomainData(this.timeDataR);

    let sumL = 0;
    let sumR = 0;
    let peakL = 0;
    let peakR = 0;
    for (let i = 0; i < this.timeDataL.length; i++) {
      const l = this.timeDataL[i];
      const r = this.timeDataR[i];
      sumL += l * l;
      sumR += r * r;
      const al = l < 0 ? -l : l;
      const ar = r < 0 ? -r : r;
      if (al > peakL) peakL = al;
      if (ar > peakR) peakR = ar;
    }

    const rmsL = Math.sqrt(sumL / this.timeDataL.length);
    const rmsR = Math.sqrt(sumR / this.timeDataR.length);

    // Weighted RMS envelope so true loudness drives the meter without pinning on micro-transients
    const driveL = rmsL * 0.88 + peakL * 0.12;
    const driveR = rmsR * 0.88 + peakR * 0.12;

    // Gentle volume scaling so turning down cabin volume drops needles cleanly out of the peak zone
    const volScale = 0.22 + 0.78 * Math.pow(this.currentVolume, 0.75);
    const levelL = driveL * volScale;
    const levelR = driveR * volScale;

    // 0 VU calibrated around -11.5 dBFS RMS for modern mastered music
    const vuDbL = 20 * Math.log10(Math.max(1e-5, levelL)) + 11.5;
    const vuDbR = 20 * Math.log10(Math.max(1e-5, levelR)) + 11.5;

    const rawNormL = this.mapVuDbToDialNorm(vuDbL);
    const rawNormR = this.mapVuDbToDialNorm(vuDbR);

    // Compensate Android/WebView audio output ring-buffer delay so needles move in sync with speakers
    this.vuHistory.push({ time: now, left: rawNormL, right: rawNormR });
    const rawOutLatencySec =
      this.ctx && 'outputLatency' in this.ctx && typeof (this.ctx as AudioContext & { outputLatency?: number }).outputLatency === 'number'
        ? (this.ctx as AudioContext & { outputLatency?: number }).outputLatency!
        : 0;
    const delayMs =
      rawOutLatencySec > 0.02
        ? Math.min(180, Math.max(40, rawOutLatencySec * 1000))
        : 90;
    const targetSampleTime = now - delayMs;
    while (this.vuHistory.length > 2 && this.vuHistory[1].time <= targetSampleTime) {
      this.vuHistory.shift();
    }
    const delayedSample = this.vuHistory[0] ?? { left: rawNormL, right: rawNormR };

    // 2nd-order critically damped IEC-60268 analog moving-coil ballistics (zero sudden jerks)
    const riseRate = 11.5;
    const fallRate = 6.2;
    const a1L = 1 - Math.exp(-(delayedSample.left > this.smoothTargetL ? riseRate : fallRate) * dt);
    const a1R = 1 - Math.exp(-(delayedSample.right > this.smoothTargetR ? riseRate : fallRate) * dt);
    this.smoothTargetL += (delayedSample.left - this.smoothTargetL) * a1L;
    this.smoothTargetR += (delayedSample.right - this.smoothTargetR) * a1R;

    const coilFollow = 1 - Math.exp(-15.5 * dt);
    this.needleL += (this.smoothTargetL - this.needleL) * coilFollow;
    this.needleR += (this.smoothTargetR - this.needleR) * coilFollow;

    if (this.needleL >= 0.72) this.peakHoldUntilL = now + 140;
    if (this.needleR >= 0.72) this.peakHoldUntilR = now + 140;

    return {
      leftNorm: this.needleL,
      rightNorm: this.needleR,
      leftPeak: now < this.peakHoldUntilL,
      rightPeak: now < this.peakHoldUntilR,
    };
  }

  public updateMediaSession(track: Track): void {
    if (!('mediaSession' in navigator)) return;
    try {
      navigator.mediaSession.metadata = new MediaMetadata({
        title: track.title,
        artist: track.artist,
        album: `${track.album} (${track.year})`,
        artwork: [
          { src: track.coverUrl, sizes: '384x384', type: 'image/jpeg' },
        ],
      });
    } catch {
      // Ignore environments without full MediaMetadata artwork support
    }
  }

  public updateMediaPositionState(): void {
    if (!('mediaSession' in navigator) || !('setPositionState' in navigator.mediaSession)) return;
    const dur = this.audioEl.duration;
    const pos = this.audioEl.currentTime;
    if (Number.isFinite(dur) && dur > 0 && Number.isFinite(pos)) {
      try {
        navigator.mediaSession.setPositionState({
          duration: dur,
          playbackRate: this.audioEl.playbackRate || 1,
          position: Math.min(pos, dur),
        });
      } catch {
        // Ignore invalid state during track transitions
      }
    }
  }
}

export const retroAudioEngine = new RetroAudioEngine();
