import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  ArrowLeft,
  ArrowUp,
  Check,
  Disc3,
  Folder,
  FolderOpen,
  FolderPlus,
  HardDrive,
  Loader2,
  Music2,
  Play,
  RefreshCw,
  Search,
  ShieldAlert,
  Trash2,
  Volume2,
} from 'lucide-react';
import { NativeStorageListing, Track } from '../types/audio';

interface MusicLibraryViewProps {
  tracks: Track[];
  currentTrackId: string;
  isPlaying: boolean;
  isImporting: boolean;
  importNotice: string | null;
  hasNativeScanner?: boolean;
  hasNativeBrowser?: boolean;
  hasStorageAccess?: boolean;
  hasAltPicker?: boolean;
  onSelectTrack: (track: Track) => void;
  onRequestAddMusic: (fallbackTrigger: () => void) => void;
  onRequestAltPicker?: () => void;
  onScanDevice?: () => void;
  onRequestStorageAccess?: () => void;
  onRequestBasicAudioPermission?: () => void;
  onRestartForPermissions?: () => void;
  onPickMusicFolder?: () => void;
  onListDirectory?: (path: string) => NativeStorageListing | null;
  onImportPaths?: (paths: string[]) => void;
  onImportFiles: (files: FileList) => void;
  onDeleteCustomTrack: (trackId: string) => void;
  onBack: () => void;
}

function formatDuration(sec: number): string {
  if (!Number.isFinite(sec) || sec <= 0) return '00:00';
  const m = Math.floor(sec / 60);
  const s = Math.floor(sec % 60);
  return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
}

function formatFileSize(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return '';
  if (bytes < 1024 * 1024) return `${Math.max(1, Math.round(bytes / 1024))} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

export const MusicLibraryView: React.FC<MusicLibraryViewProps> = ({
  tracks,
  currentTrackId,
  isPlaying,
  isImporting,
  importNotice,
  hasNativeScanner = false,
  hasNativeBrowser = false,
  hasStorageAccess = true,
  hasAltPicker = false,
  onSelectTrack,
  onRequestAddMusic,
  onRequestAltPicker,
  onScanDevice,
  onRequestStorageAccess,
  onRequestBasicAudioPermission,
  onRestartForPermissions,
  onPickMusicFolder,
  onListDirectory,
  onImportPaths,
  onImportFiles,
  onDeleteCustomTrack,
  onBack,
}) => {
  const [query, setQuery] = useState('');
  const [filterSource, setFilterSource] = useState<'all' | 'builtin' | 'local'>('all');
  const [browserOpen, setBrowserOpen] = useState(false);
  const [dirData, setDirData] = useState<NativeStorageListing | null>(null);
  const [selectedPaths, setSelectedPaths] = useState<string[]>([]);
  const fileInputRef = useRef<HTMLInputElement>(null);

  const loadDir = useCallback(
    (path: string) => {
      if (!onListDirectory) return;
      const listing = onListDirectory(path);
      if (listing) {
        setDirData(listing);
        setSelectedPaths([]);
      }
    },
    [onListDirectory]
  );

  // Refresh current folder listing automatically when storage access permission changes
  useEffect(() => {
    if (browserOpen && onListDirectory) {
      loadDir(dirData?.currentPath || '');
    }
  }, [browserOpen, hasStorageAccess, onListDirectory, loadDir]); // eslint-disable-line react-hooks/exhaustive-deps

  const openBrowser = () => {
    setBrowserOpen(true);
    loadDir('');
  };

  const triggerAdd = () => {
    onRequestAddMusic(() => fileInputRef.current?.click());
  };

  const toggleSelectPath = (path: string) => {
    setSelectedPaths((prev) =>
      prev.includes(path) ? prev.filter((p) => p !== path) : [...prev, path]
    );
  };

  const filteredTracks = useMemo(() => {
    const q = query.trim().toLowerCase();
    return tracks.filter((t) => {
      if (filterSource === 'builtin' && t.isCustom) return false;
      if (filterSource === 'local' && !t.isCustom) return false;
      if (!q) return true;
      return (
        t.title.toLowerCase().includes(q) ||
        t.artist.toLowerCase().includes(q) ||
        t.album.toLowerCase().includes(q)
      );
    });
  }, [tracks, query, filterSource]);

  const effectiveHasAccess =
    hasStorageAccess &&
    (dirData ? dirData.hasAccess && dirData.hasBasicPermission !== false : true);
  const needsProcessRestart = Boolean(dirData?.needsRestart);

  return (
    <div className="flex flex-col h-full w-full p-3 sm:p-5 gap-3 sm:gap-4 overflow-hidden">
      {/* Deck Sub-View Action Strip */}
      <div className="flex flex-wrap items-center justify-between gap-2.5 shrink-0">
        <div className="flex items-center gap-3">
          <button
            type="button"
            onClick={browserOpen ? () => setBrowserOpen(false) : onBack}
            className="deck-key rounded-md min-h-[48px] px-4 flex items-center gap-2 text-[#1a1f28] cursor-pointer whitespace-nowrap focus-visible:outline-2 focus-visible:outline-amber-400"
          >
            <ArrowLeft className="w-4 h-4 text-[#232934]" />
            <span className="font-display text-xs sm:text-sm font-bold tracking-wider">
              {browserOpen ? 'VER BIBLIOTECA' : 'VOLVER AL DECK'}
            </span>
          </button>

          <div>
            <h2 className="font-display text-lg sm:text-xl font-bold tracking-wide text-[#fbf3e4] drop-shadow-[0_1px_2px_rgba(20,10,2,0.85)]">
              {browserOpen ? 'EXPLORADOR USB / MEMORIA' : 'BIBLIOTECA DE CINTAS'}
            </h2>
            <p className="text-xs text-[#ead4b0] font-mono-tech font-medium drop-shadow-[0_1px_1px_rgba(20,10,2,0.75)]">
              {browserOpen
                ? 'Selecciona carpetas o pistas MP3 / M4A / FLAC / OPUS directamente'
                : `${tracks.length} ${tracks.length === 1 ? 'pista disponible' : 'pistas disponibles'}`}
            </p>
          </div>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <input
            ref={fileInputRef}
            type="file"
            accept="audio/*,application/ogg,.mp3,.m4a,.m4b,.m4p,.mp4,.aac,.adts,.ogg,.oga,.opus,.flac,.wav,.wave,.webm,.weba,.mka,.wma,.aiff,.aif,.caf,.amr,.3gp,.alac"
            multiple
            className="hidden"
            onChange={(e) => {
              if (e.target.files && e.target.files.length > 0) {
                onImportFiles(e.target.files);
                e.target.value = '';
              }
            }}
          />

          {hasNativeBrowser && onListDirectory && (
            <button
              type="button"
              disabled={isImporting}
              onClick={browserOpen ? () => loadDir(dirData?.currentPath || '') : openBrowser}
              className={`deck-key rounded-md min-h-[48px] px-3.5 flex items-center gap-2 cursor-pointer whitespace-nowrap focus-visible:outline-2 focus-visible:outline-amber-400 disabled:opacity-60 ${
                browserOpen ? 'deck-key-active text-[#181c24]' : 'text-[#1a1f28]'
              }`}
            >
              {browserOpen ? (
                <RefreshCw className="w-4 h-4 text-[#9a5500]" />
              ) : (
                <FolderOpen className="w-4 h-4 text-[#232934]" />
              )}
              <span className="font-display text-xs sm:text-sm font-bold tracking-wider">
                {browserOpen ? 'ACTUALIZAR' : 'EXPLORAR CARPETAS'}
              </span>
            </button>
          )}

          {hasNativeScanner && onScanDevice && (
            <button
              type="button"
              disabled={isImporting}
              onClick={onScanDevice}
              className="deck-key rounded-md min-h-[48px] px-3.5 flex items-center gap-2 text-[#1a1f28] cursor-pointer whitespace-nowrap focus-visible:outline-2 focus-visible:outline-amber-400 disabled:opacity-60"
            >
              <HardDrive className="w-4 h-4 text-[#232934]" />
              <span className="font-display text-xs sm:text-sm font-bold tracking-wider">
                ESCANEAR USB / MEMORIA
              </span>
            </button>
          )}

          <button
            type="button"
            disabled={isImporting}
            onClick={triggerAdd}
            className="deck-key deck-key-active rounded-md min-h-[48px] px-4 flex items-center gap-2 text-[#181c24] cursor-pointer whitespace-nowrap focus-visible:outline-2 focus-visible:outline-amber-400 disabled:opacity-60"
          >
            {isImporting ? (
              <Loader2 className="w-4 h-4 animate-spin text-[#9a5500]" />
            ) : (
              <FolderPlus className="w-4 h-4 text-[#9a5500]" />
            )}
            <span className="font-display text-xs sm:text-sm font-bold tracking-wider">
              {isImporting ? 'CARGANDO...' : 'AÑADIR MÚSICA'}
            </span>
          </button>
        </div>
      </div>

      {/* All-Files / Audio Storage Permission Banner (Critical on Android 11+ / Rockchip head units) */}
      {hasNativeBrowser && (!effectiveHasAccess || needsProcessRestart) && (
        <div className="shrink-0 rounded-md bg-[#261608] border border-amber-500/60 px-3.5 py-2.5 text-xs sm:text-sm text-amber-100 flex flex-wrap items-center justify-between gap-2.5">
          <div className="flex items-center gap-2.5 min-w-0">
            <ShieldAlert className="w-5 h-5 text-amber-400 shrink-0" />
            <span className="leading-snug">
              {needsProcessRestart ? (
                <>
                  Permiso concedido. <strong>Reinicia la app</strong> una vez para que Android desbloquee las carpetas y el USB.
                </>
              ) : (
                <>
                  Android requiere permiso de <strong>Audio y Acceso a todos los archivos</strong> para leer memorias USB y carpetas del autoradio sin bloqueos.
                </>
              )}
            </span>
          </div>
          <div className="flex flex-wrap items-center gap-2 shrink-0">
            {needsProcessRestart && onRestartForPermissions ? (
              <button
                type="button"
                onClick={onRestartForPermissions}
                className="deck-key deck-key-active rounded-md px-3.5 min-h-[42px] text-xs font-display font-bold tracking-wider text-[#181c24] cursor-pointer whitespace-nowrap"
              >
                REINICIAR APP PARA ACTIVAR
              </button>
            ) : (
              <>
                {dirData?.hasBasicPermission === false && onRequestBasicAudioPermission && (
                  <button
                    type="button"
                    onClick={onRequestBasicAudioPermission}
                    className="deck-key rounded-md px-3.5 min-h-[42px] text-xs font-display font-bold tracking-wider text-[#1a1f28] cursor-pointer whitespace-nowrap"
                  >
                    PERMISO DE AUDIO
                  </button>
                )}
                {onRequestStorageAccess && (
                  <button
                    type="button"
                    onClick={onRequestStorageAccess}
                    className="deck-key deck-key-active rounded-md px-3.5 min-h-[42px] text-xs font-display font-bold tracking-wider text-[#181c24] cursor-pointer whitespace-nowrap"
                  >
                    CONCEDER ACCESO A ARCHIVOS
                  </button>
                )}
              </>
            )}
          </div>
        </div>
      )}

      {/* Inline Status / Feedback Notice when importing */}
      {importNotice && (
        <div className="shrink-0 rounded-md bg-[#1d170c] border border-[#331c0a] px-3.5 py-2 text-xs sm:text-sm text-amber-200 flex flex-wrap items-center justify-between gap-2">
          <span>{importNotice}</span>
          <div className="flex flex-wrap items-center gap-2">
            {!isImporting && !hasStorageAccess && onRequestStorageAccess && (
              <button
                type="button"
                onClick={onRequestStorageAccess}
                className="deck-key deck-key-active rounded px-3 min-h-[36px] text-xs font-display font-bold tracking-wider text-[#181c24] cursor-pointer whitespace-nowrap"
              >
                CONCEDER ACCESO
              </button>
            )}
            {!isImporting && hasNativeBrowser && !browserOpen && (
              <button
                type="button"
                onClick={openBrowser}
                className="deck-key rounded px-3 min-h-[36px] text-xs font-display font-bold tracking-wider text-[#1a1f28] cursor-pointer whitespace-nowrap"
              >
                EXPLORAR CARPETAS
              </button>
            )}
            {!isImporting && onPickMusicFolder && (
              <button
                type="button"
                onClick={onPickMusicFolder}
                className="deck-key rounded px-3 min-h-[36px] text-xs font-display font-bold tracking-wider text-[#1a1f28] cursor-pointer whitespace-nowrap"
              >
                ELEGIR CARPETA (ANDROID)
              </button>
            )}
            {!isImporting && hasAltPicker && onRequestAltPicker && (
              <button
                type="button"
                onClick={onRequestAltPicker}
                className="deck-key rounded px-3 min-h-[36px] text-xs font-display font-bold tracking-wider text-[#1a1f28] cursor-pointer whitespace-nowrap"
              >
                SELECTOR ALTERNATIVO
              </button>
            )}
          </div>
        </div>
      )}

      {browserOpen ? (
        /* Built-In Native Storage & USB Browser (Bypasses external ES File Explorer GenericFileProvider) */
        <div className="flex-1 min-h-0 flex flex-col gap-2.5 overflow-hidden">
          {/* Storage Roots Strip */}
          {dirData && dirData.roots.length > 0 && (
            <div className="flex flex-wrap items-center gap-2 shrink-0">
              {dirData.roots.map((root) => {
                const isRootActive =
                  dirData.currentPath === root.path ||
                  dirData.currentPath.startsWith(`${root.path}/`) ||
                  (root.path === 'mediastore://roots' && dirData.currentPath.startsWith('mediastore://'));
                return (
                  <button
                    key={root.path}
                    type="button"
                    onClick={() => loadDir(root.path)}
                    className={`deck-key rounded-md min-h-[44px] px-3.5 flex items-center gap-2 text-xs font-display font-bold tracking-wider cursor-pointer whitespace-nowrap ${
                      isRootActive ? 'deck-key-active text-[#181c24]' : 'text-[#1a1f28]'
                    }`}
                  >
                    <HardDrive className={`w-4 h-4 ${isRootActive ? 'text-[#9a5500]' : 'text-[#232934]'}`} />
                    <span>{root.label}</span>
                  </button>
                );
              })}
            </div>
          )}

          {/* Path Bar & Folder Bulk Actions */}
          <div className="flex flex-wrap items-center justify-between gap-2 rounded-md bg-[#0b0d10] border-2 border-[#331c0a] px-3 py-2 shrink-0">
            <div className="flex items-center gap-2 min-w-0 flex-1">
              {dirData?.parentPath && (
                <button
                  type="button"
                  onClick={() => loadDir(dirData.parentPath)}
                  className="deck-key rounded min-h-[42px] px-3 flex items-center gap-1.5 text-xs font-display font-bold tracking-wider text-[#1a1f28] cursor-pointer whitespace-nowrap shrink-0"
                >
                  <ArrowUp className="w-4 h-4 text-[#232934]" />
                  <span>SUBIR</span>
                </button>
              )}
              <span className="font-mono-tech text-xs text-[#9da6b5] truncate">
                {dirData?.currentPath || 'Almacenamiento'}
              </span>
            </div>

            <div className="flex flex-wrap items-center gap-2 shrink-0">
              {onPickMusicFolder && (
                <button
                  type="button"
                  disabled={isImporting}
                  onClick={onPickMusicFolder}
                  className="deck-key rounded-md min-h-[42px] px-3.5 flex items-center gap-2 text-xs font-display font-bold tracking-wider text-[#1a1f28] cursor-pointer whitespace-nowrap disabled:opacity-60"
                >
                  <FolderOpen className="w-4 h-4 text-[#232934]" />
                  <span>ELEGIR CARPETA (ANDROID)</span>
                </button>
              )}

              {selectedPaths.length > 0 && onImportPaths && (
                <button
                  type="button"
                  disabled={isImporting}
                  onClick={() => {
                    onImportPaths(selectedPaths);
                    setBrowserOpen(false);
                  }}
                  className="deck-key deck-key-active rounded-md min-h-[42px] px-3.5 flex items-center gap-2 text-xs font-display font-bold tracking-wider text-[#181c24] cursor-pointer whitespace-nowrap disabled:opacity-60"
                >
                  <Check className="w-4 h-4 text-[#9a5500]" />
                  <span>IMPORTAR SELECCIÓN ({selectedPaths.length})</span>
                </button>
              )}

              {dirData?.currentPath &&
                dirData.currentPath !== 'mediastore://roots' &&
                dirData.canList &&
                onImportPaths && (
                <button
                  type="button"
                  disabled={isImporting}
                  onClick={() => {
                    onImportPaths([dirData.currentPath]);
                    setBrowserOpen(false);
                  }}
                  className="deck-key rounded-md min-h-[42px] px-3.5 flex items-center gap-2 text-xs font-display font-bold tracking-wider text-[#1a1f28] cursor-pointer whitespace-nowrap disabled:opacity-60"
                >
                  <FolderPlus className="w-4 h-4 text-[#232934]" />
                  <span>AÑADIR TODA LA CARPETA</span>
                </button>
              )}
            </div>
          </div>

          {/* Directory & Audio File Entries */}
          <div className="flex-1 min-h-0 overflow-y-auto deck-scroll rounded-lg bg-[#0d0f13] border-2 border-[#331c0a] divide-y divide-[#1d2129]">
            {!dirData || !dirData.canList ? (
              <div className="h-full min-h-[180px] flex flex-col items-center justify-center p-6 text-center gap-3">
                <ShieldAlert className="w-10 h-10 text-amber-400" />
                <p className="text-sm font-medium text-[#d4ccb9] max-w-lg">
                  {dirData?.needsRestart
                    ? 'El acceso total ya está concedido, pero Android necesita reiniciar la aplicación para montar las carpetas en esta sesión.'
                    : dirData?.hasAccess && dirData?.hasBasicPermission === false
                      ? 'Falta conceder el permiso estándar de Audio y Multimedia para listar las carpetas del sistema.'
                      : 'No se puede listar esta carpeta todavía. Concede ambos permisos o usa el selector nativo de carpetas de Android.'}
                </p>
                <div className="flex flex-wrap items-center justify-center gap-2.5">
                  {dirData?.needsRestart && onRestartForPermissions && (
                    <button
                      type="button"
                      onClick={onRestartForPermissions}
                      className="deck-key deck-key-active rounded-md min-h-[48px] px-4 text-xs font-display font-bold tracking-wider text-[#181c24] cursor-pointer whitespace-nowrap"
                    >
                      REINICIAR APP PARA ACTIVAR
                    </button>
                  )}
                  {dirData?.hasBasicPermission === false && onRequestBasicAudioPermission && (
                    <button
                      type="button"
                      onClick={onRequestBasicAudioPermission}
                      className="deck-key deck-key-active rounded-md min-h-[48px] px-4 text-xs font-display font-bold tracking-wider text-[#181c24] cursor-pointer whitespace-nowrap"
                    >
                      CONCEDER PERMISO DE AUDIO
                    </button>
                  )}
                  {!dirData?.hasAccess && onRequestStorageAccess && (
                    <button
                      type="button"
                      onClick={onRequestStorageAccess}
                      className="deck-key deck-key-active rounded-md min-h-[48px] px-4 text-xs font-display font-bold tracking-wider text-[#181c24] cursor-pointer whitespace-nowrap"
                    >
                      CONCEDER ACCESO A ARCHIVOS
                    </button>
                  )}
                  {onPickMusicFolder && (
                    <button
                      type="button"
                      onClick={onPickMusicFolder}
                      className="deck-key rounded-md min-h-[48px] px-4 text-xs font-display font-bold tracking-wider text-[#1a1f28] cursor-pointer whitespace-nowrap"
                    >
                      ELEGIR CARPETA (ANDROID)
                    </button>
                  )}
                </div>
              </div>
            ) : dirData.entries.length === 0 ? (
              <div className="h-full min-h-[180px] flex flex-col items-center justify-center p-6 text-center">
                <Folder className="w-10 h-10 text-[#49505e] mb-2" />
                <p className="text-sm text-[#a5adbc]">
                  No hay subcarpetas ni pistas de audio compatibles en esta ubicación.
                </p>
              </div>
            ) : (
              dirData.entries.map((entry) => {
                const isSelected = selectedPaths.includes(entry.path);
                if (entry.isDirectory) {
                  return (
                    <div
                      key={entry.path}
                      className="flex items-center justify-between gap-2 p-2.5 sm:p-3 min-h-[56px] hover:bg-[#14171d] transition-colors"
                    >
                      <button
                        type="button"
                        onClick={() => loadDir(entry.path)}
                        className="flex items-center gap-3 flex-1 min-w-0 text-left cursor-pointer rounded focus-visible:outline-2 focus-visible:outline-amber-400"
                      >
                        <Folder className="w-5 h-5 text-amber-400 shrink-0" />
                        <span className="font-display text-sm sm:text-base font-semibold text-[#f2ead9] truncate">
                          {entry.name}
                        </span>
                      </button>

                      {onImportPaths && (
                        <button
                          type="button"
                          disabled={isImporting}
                          onClick={() => {
                            onImportPaths([entry.path]);
                            setBrowserOpen(false);
                          }}
                          className="deck-key rounded px-3 min-h-[42px] text-xs font-display font-bold tracking-wider text-[#1a1f28] cursor-pointer whitespace-nowrap shrink-0"
                        >
                          IMPORTAR CARPETA
                        </button>
                      )}
                    </div>
                  );
                }

                return (
                  <div
                    key={entry.path}
                    className={`flex items-center justify-between gap-2 p-2.5 sm:p-3 min-h-[56px] transition-colors ${
                      isSelected ? 'bg-[#1d170c]' : 'hover:bg-[#14171d]'
                    }`}
                  >
                    <button
                      type="button"
                      onClick={() => toggleSelectPath(entry.path)}
                      className="flex items-center gap-3 flex-1 min-w-0 text-left cursor-pointer rounded focus-visible:outline-2 focus-visible:outline-amber-400"
                    >
                      <span
                        className={`w-6 h-6 rounded border flex items-center justify-center shrink-0 ${
                          isSelected
                            ? 'bg-amber-400 border-amber-300 text-[#0c0e12]'
                            : 'bg-[#0b0d10] border-[#383e4a] text-transparent'
                        }`}
                      >
                        <Check className="w-4 h-4" />
                      </span>
                      <Music2 className="w-4 h-4 text-amber-400/80 shrink-0" />
                      <div className="flex-1 min-w-0">
                        <p className="font-display text-sm font-semibold text-[#f2ead9] truncate">
                          {entry.name}
                        </p>
                      </div>
                      <span className="font-mono-tech text-xs text-[#8d96a6] shrink-0">
                        {formatFileSize(entry.size)}
                      </span>
                    </button>

                    {onImportPaths && (
                      <button
                        type="button"
                        disabled={isImporting}
                        onClick={() => {
                          onImportPaths([entry.path]);
                          setBrowserOpen(false);
                        }}
                        className="deck-key rounded px-3 min-h-[42px] text-xs font-display font-bold tracking-wider text-[#1a1f28] cursor-pointer whitespace-nowrap shrink-0"
                      >
                        AÑADIR
                      </button>
                    )}
                  </div>
                );
              })
            )}
          </div>
        </div>
      ) : (
        <>
          {/* Search & Filter Row */}
          <div className="flex flex-col sm:flex-row items-stretch sm:items-center gap-2.5 shrink-0">
            <div className="relative flex-1">
              <Search className="w-4 h-4 text-[#8a93a3] absolute left-3.5 top-1/2 -translate-y-1/2 pointer-events-none" />
              <input
                type="text"
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                placeholder="Buscar canción, artista o álbum..."
                className="w-full min-h-[44px] pl-10 pr-4 rounded-md bg-[#0b0d10] border-2 border-[#331c0a] text-sm text-[#f4ede0] placeholder:text-[#6d7585] focus:outline-none focus:border-amber-400/70"
              />
            </div>

            <div className="flex items-center gap-1 p-1 rounded-md bg-[#0b0d10] border-2 border-[#331c0a] shrink-0">
              {([
                { id: 'all', label: 'Todas' },
                { id: 'builtin', label: 'Cintas 80s' },
                { id: 'local', label: 'Locales' },
              ] as const).map((tab) => (
                <button
                  key={tab.id}
                  type="button"
                  onClick={() => setFilterSource(tab.id)}
                  className={`min-h-[38px] px-3 rounded text-xs font-display font-semibold tracking-wider cursor-pointer whitespace-nowrap transition-colors ${
                    filterSource === tab.id
                      ? 'bg-[#2a2112] text-amber-300 border border-amber-500/40'
                      : 'text-[#8e97a8] hover:text-[#e4dccb]'
                  }`}
                >
                  {tab.label}
                </button>
              ))}
            </div>
          </div>

          {/* Scrollable Track List */}
          <div className="flex-1 min-h-0 overflow-y-auto deck-scroll rounded-lg bg-[#0d0f13] border-2 border-[#331c0a] divide-y divide-[#1d2129]">
            {filteredTracks.length === 0 ? (
              <div className="h-full min-h-[180px] flex flex-col items-center justify-center p-6 text-center">
                <Disc3 className="w-10 h-10 text-[#49505e] mb-2" />
                <p className="text-sm font-medium text-[#a5adbc]">
                  {filterSource === 'local'
                    ? 'Aún no has cargado archivos de audio locales.'
                    : 'No hay pistas que coincidan con tu búsqueda.'}
                </p>
                {filterSource === 'local' && (
                  <div className="mt-3 flex flex-wrap items-center justify-center gap-2">
                    {hasNativeBrowser && onListDirectory && (
                      <button
                        type="button"
                        onClick={openBrowser}
                        className="deck-key deck-key-active rounded-md min-h-[44px] px-4 text-xs font-display font-bold tracking-wider text-[#181c24] cursor-pointer whitespace-nowrap"
                      >
                        EXPLORAR CARPETAS / USB
                      </button>
                    )}
                    {hasNativeScanner && onScanDevice && (
                      <button
                        type="button"
                        onClick={onScanDevice}
                        className="deck-key rounded-md min-h-[44px] px-4 text-xs font-display font-bold tracking-wider text-[#1a1f28] cursor-pointer whitespace-nowrap"
                      >
                        ESCANEAR USB / MEMORIA
                      </button>
                    )}
                    {onPickMusicFolder && (
                      <button
                        type="button"
                        onClick={onPickMusicFolder}
                        className="deck-key rounded-md min-h-[44px] px-4 text-xs font-display font-bold tracking-wider text-[#1a1f28] cursor-pointer whitespace-nowrap"
                      >
                        ELEGIR CARPETA (ANDROID)
                      </button>
                    )}
                    <button
                      type="button"
                      onClick={triggerAdd}
                      className="deck-key rounded-md min-h-[44px] px-4 text-xs font-display font-bold tracking-wider text-[#1a1f28] cursor-pointer whitespace-nowrap"
                    >
                      SELECCIONAR M4A / MP3 / FLAC / OPUS
                    </button>
                  </div>
                )}
              </div>
            ) : (
              filteredTracks.map((track, idx) => {
                const isCurrent = track.id === currentTrackId;
                return (
                  <div
                    key={track.id}
                    className={`flex items-center gap-3 p-2.5 sm:p-3 min-h-[68px] transition-colors ${
                      isCurrent ? 'bg-[#1d170c]' : 'hover:bg-[#14171d]'
                    }`}
                  >
                    <button
                      type="button"
                      onClick={() => onSelectTrack(track)}
                      className="flex items-center gap-3 flex-1 min-w-0 text-left cursor-pointer focus-visible:outline-2 focus-visible:outline-amber-400 rounded"
                    >
                      <div className="w-8 flex items-center justify-center shrink-0">
                        {isCurrent && isPlaying ? (
                          <Volume2 className="w-5 h-5 text-amber-400" />
                        ) : isCurrent ? (
                          <Play className="w-4 h-4 text-amber-400" />
                        ) : (
                          <span className="font-mono-tech text-xs text-[#6f7787]">
                            {String(idx + 1).padStart(2, '0')}
                          </span>
                        )}
                      </div>

                      <div className="w-12 h-12 rounded border border-[#2c313b] bg-[#161920] overflow-hidden shrink-0">
                        <img
                          src={track.coverUrl}
                          alt={track.title}
                          referrerPolicy="no-referrer"
                          className="w-full h-full object-cover"
                        />
                      </div>

                      <div className="flex-1 min-w-0">
                        <p
                          className={`font-display text-sm sm:text-base font-semibold truncate ${
                            isCurrent ? 'amber-glow-text' : 'text-[#f2ead9]'
                          }`}
                        >
                          {track.title}
                        </p>
                        <p className="text-xs text-[#8d96a6] truncate">
                          <span>{track.artist}</span>
                          <span aria-hidden="true"> · </span>
                          <span>{track.album}</span>
                          <span aria-hidden="true"> · </span>
                          <span className="font-mono-tech text-amber-300/90">
                            .{track.fileExt || (track.isCustom ? 'AUDIO' : 'WAV')}
                          </span>
                        </p>
                      </div>

                      <span className="font-mono-tech text-xs sm:text-sm text-[#9da6b5] shrink-0 pr-1">
                        {formatDuration(track.duration)}
                      </span>
                    </button>

                    {track.isCustom && (
                      <button
                        type="button"
                        onClick={() => onDeleteCustomTrack(track.id)}
                        aria-label={`Eliminar ${track.title}`}
                        className="min-w-[44px] min-h-[44px] flex items-center justify-center rounded-md text-[#858e9e] hover:text-red-400 hover:bg-red-950/30 cursor-pointer shrink-0"
                      >
                        <Trash2 className="w-4 h-4" />
                      </button>
                    )}
                  </div>
                );
              })
            )}
          </div>
        </>
      )}
    </div>
  );
};
