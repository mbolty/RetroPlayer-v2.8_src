import { EqPreset, Track } from '../types/audio';

export const EQ_FREQUENCIES = [
  { hz: 60, label: '60' },
  { hz: 150, label: '150' },
  { hz: 400, label: '400' },
  { hz: 1000, label: '1K' },
  { hz: 2400, label: '2.4K' },
  { hz: 6000, label: '6K' },
  { hz: 15000, label: '15K' },
] as const;

export const CLASSIC_80S_PRESETS: EqPreset[] = [
  {
    id: 'flat',
    name: 'FLAT STUDIO',
    subtitle: 'Bypass lineal sin coloración',
    bands: [0, 0, 0, 0, 0, 0, 0],
  },
  {
    id: 'loudness84',
    name: "LOUDNESS '84",
    subtitle: 'Curva clásica de autorradio años 80',
    bands: [6, 4.5, -1.5, -2, 1.5, 4.5, 6.5],
  },
  {
    id: 'synthwave',
    name: 'SYNTHWAVE',
    subtitle: 'Subgrave profundo y brillo analógico',
    bands: [7, 5, 0, -2.5, 2, 5.5, 7],
  },
  {
    id: 'rock_arena',
    name: 'ROCK ARENA',
    subtitle: 'Pegada en medios y guitarras definidas',
    bands: [4.5, 3, -1, 1.5, 4, 3.5, 2],
  },
  {
    id: 'city_pop',
    name: 'CITY POP',
    subtitle: 'Voces sedosas y bajos funk',
    bands: [3.5, 4.5, 1, 2, 3, 4, 5],
  },
  {
    id: 'car_bass',
    name: 'CAR SUBWOOFER',
    subtitle: 'Refuerzo cabina frente al ruido de marcha',
    bands: [9, 6.5, 2, -1, 1, 3, 4],
  },
  {
    id: 'dolby_warm',
    name: 'DOLBY B WARM',
    subtitle: 'Calidez de cinta de cromo y agudos suaves',
    bands: [3, 2, 1.5, 0.5, -1.5, -3.5, -5],
  },
];

export const BUILTIN_80S_TRACKS: Track[] = [
  {
    id: 'track-midnight-autobahn',
    title: 'Midnight Autobahn',
    artist: 'Kraftwagen 84',
    album: 'Nachtfahrt',
    year: '1984',
    tapeType: 'CrO2 70μs',
    fileExt: 'WAV',
    duration: 36,
    coverUrl: '/src/assets/images/cover_midnight_autobahn_1796825548653.jpg',
    synthProfile: {
      bpm: 118,
      rootMidi: 45, // A2
      scale: [0, 2, 3, 5, 7, 8, 10],
      chords: [
        [57, 60, 64], // Am
        [53, 57, 60], // F
        [55, 59, 62], // G
        [52, 55, 59], // Em
      ],
      style: 'autobahn',
    },
  },
  {
    id: 'track-tokyo-cassette',
    title: 'Tokyo Cassette',
    artist: 'Pacific Breeze FM',
    album: 'Aoyama Sunset',
    year: '1983',
    tapeType: 'METAL IV',
    fileExt: 'WAV',
    duration: 38,
    coverUrl: '/src/assets/images/cover_tokyo_cassette_1796825548985.jpg',
    synthProfile: {
      bpm: 112,
      rootMidi: 48, // C3
      scale: [0, 2, 4, 5, 7, 9, 11],
      chords: [
        [60, 64, 67, 71], // Cmaj7
        [57, 60, 64, 67], // Am7
        [53, 57, 60, 64], // Fmaj7
        [55, 59, 62, 65], // G7
      ],
      style: 'citypop',
    },
  },
  {
    id: 'track-neon-palms',
    title: 'Neon Palms',
    artist: 'Ocean Drive 83',
    album: 'Coastline Tape',
    year: '1983',
    tapeType: 'CrO2 70μs',
    fileExt: 'WAV',
    duration: 34,
    coverUrl: '/src/assets/images/cover_neon_palms_1796825548826.jpg',
    synthProfile: {
      bpm: 104,
      rootMidi: 41, // F2
      scale: [0, 2, 3, 5, 7, 8, 10],
      chords: [
        [53, 56, 60], // Fm
        [49, 53, 56], // Db
        [51, 55, 58], // Eb
        [48, 52, 55], // C
      ],
      style: 'miami',
    },
  },
  {
    id: 'track-chrome-horizon',
    title: 'Chrome Horizon',
    artist: 'Analogwerk',
    album: 'Oscillator Vol. 1',
    year: '1985',
    tapeType: 'METAL IV',
    fileExt: 'WAV',
    duration: 36,
    coverUrl: '/src/assets/images/cover_chrome_horizon_1796825549529.jpg',
    synthProfile: {
      bpm: 124,
      rootMidi: 43, // G2
      scale: [0, 2, 3, 5, 7, 8, 10],
      chords: [
        [55, 58, 62], // Gm
        [51, 55, 58], // Eb
        [53, 57, 60], // F
        [50, 53, 57], // Dm
      ],
      style: 'synthpop',
    },
  },
  {
    id: 'track-sunset-boulevard',
    title: 'Sunset Boulevard',
    artist: 'West Coast Cruisers',
    album: 'Sodium Nights',
    year: '1985',
    tapeType: 'NORMAL I',
    fileExt: 'WAV',
    duration: 37,
    coverUrl: '/src/assets/images/cover_sunset_boulevard_1796825550321.jpg',
    synthProfile: {
      bpm: 108,
      rootMidi: 40, // E2
      scale: [0, 2, 4, 5, 7, 9, 11],
      chords: [
        [52, 56, 59], // E
        [57, 61, 64], // A
        [54, 57, 61], // F#m
        [59, 63, 66], // B
      ],
      style: 'cruiser',
    },
  },
];
