export type RepeatMode = 'off' | 'all' | 'one';

export type DeckView = 'player' | 'library' | 'eq';

export type TapeFormulation = 'CrO2 70μs' | 'METAL IV' | 'NORMAL I' | 'HI-FI DIGITAL';

export interface Track {
  id: string;
  title: string;
  artist: string;
  album: string;
  year: string;
  tapeType: TapeFormulation;
  fileExt?: string;
  duration: number; // seconds
  coverUrl: string;
  audioUrl?: string;
  isCustom?: boolean;
  synthProfile?: {
    bpm: number;
    rootMidi: number;
    scale: number[];
    chords: number[][];
    style: 'autobahn' | 'citypop' | 'miami' | 'synthpop' | 'cruiser';
  };
}

export interface EqPreset {
  id: string;
  name: string;
  subtitle: string;
  bands: [number, number, number, number, number, number, number];
}

export interface AnalogEffectsState {
  saturation: number; // 0 to 1
  hiss: number; // 0 to 1
  flutter: number; // 0 to 1
  stereoWide: number; // 0 to 1
  mechanicalSounds: boolean;
}

export interface StereoVuLevels {
  leftNorm: number; // 0..1.15 needle deflection
  rightNorm: number; // 0..1.15 needle deflection
  leftPeak: boolean;
  rightPeak: boolean;
}

export interface NativeStorageRoot {
  label: string;
  path: string;
}

export interface NativeStorageEntry {
  name: string;
  path: string;
  isDirectory: boolean;
  size: number;
}

export interface NativeStorageListing {
  hasAccess: boolean;
  hasBasicPermission?: boolean;
  needsRestart?: boolean;
  canList: boolean;
  currentPath: string;
  parentPath: string;
  roots: NativeStorageRoot[];
  entries: NativeStorageEntry[];
}

