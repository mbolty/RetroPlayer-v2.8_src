package com.klangwerk84.cardeck.model

import android.net.Uri
import androidx.annotation.DrawableRes
import com.klangwerk84.cardeck.R

/**
 * Pantalla activa dentro del autorradio.
 * - DECK: Pantalla principal con carátula, vúmetros L/R, transporte y volumen.
 * - LIBRARY: Biblioteca de pistas, buscador y explorador de carpetas/USB.
 * - EQ_FX: Ecualizador gráfico de 7 bandas, procesado analógico y brillo nocturno.
 */
enum class DeckView {
    DECK,
    LIBRARY,
    EQ_FX
}

/**
 * Modo de repetición de pistas en el reproductor.
 */
enum class RepeatMode {
    OFF,
    ALL,
    ONE
}

/**
 * Parámetros musicales usados por el sintetizador nativo integrado
 * para generar las 5 cintas demo estilo años 80 sin depender de archivos externos.
 */
data class SynthProfile(
    val bpm: Int,
    val rootMidi: Int,
    val scale: IntArray,
    val chords: Array<IntArray>,
    val style: String
)

/**
 * Modelo principal de una pista de audio (tanto cintas integradas como archivos locales/USB).
 */
data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val year: String,
    val tapeType: String,
    val fileExt: String,
    val durationSec: Int,
    val isCustom: Boolean = false,
    val audioUri: Uri? = null,
    val coverPath: String? = null,
    @DrawableRes val coverDrawableRes: Int = 0,
    val synthProfile: SynthProfile? = null
)

/**
 * Curva predefinida para el ecualizador gráfico de 7 bandas.
 * Los valores de [bandsDb] corresponden a: 60Hz, 150Hz, 400Hz, 1KHz, 2.4KHz, 6KHz y 15KHz.
 */
data class EqPreset(
    val id: String,
    val name: String,
    val subtitle: String,
    val bandsDb: FloatArray
)

/**
 * Estado del procesado analógico de cinta magnética (DSP en tiempo real).
 * Todos los niveles continuos van de 0.0f (desactivado) a 1.0f (máximo).
 */
data class AnalogEffectsState(
    val saturation: Float = 0.35f,
    val hiss: Float = 0.18f,
    val flutter: Float = 0.12f,
    val stereoWide: Float = 0.25f,
    val mechanicalSounds: Boolean = true
)

/**
 * Niveles instantáneos L/R calibrados para los vúmetros analógicos IEC-60268.
 * [leftNorm] y [rightNorm] van normalizados de 0.0f (-20 dB) a 1.0f (+3 dB).
 */
data class StereoVuLevels(
    val leftNorm: Float = 0f,
    val rightNorm: Float = 0f,
    val leftPeak: Boolean = false,
    val rightPeak: Boolean = false
)

/**
 * Raíz de almacenamiento detectada en el sistema (Memoria Interna, USB o MediaStore).
 */
data class StorageRoot(
    val label: String,
    val path: String
)

/**
 * Entrada individual (carpeta o archivo de audio) dentro del explorador nativo USB/Memoria.
 */
data class StorageEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val sizeBytes: Long = 0L
)

/**
 * Respuesta completa de listado de un directorio para la pantalla de explorador.
 */
data class StorageListing(
    val hasAccess: Boolean,
    val hasBasicPermission: Boolean,
    val needsRestart: Boolean,
    val canList: Boolean,
    val currentPath: String,
    val parentPath: String,
    val roots: List<StorageRoot>,
    val entries: List<StorageEntry>
)

/**
 * Definición de banda individual del ecualizador gráfico de 7 bandas.
 */
data class EqBandSpec(
    val hz: Float,
    val label: String
)

/**
 * Catálogo constante de frecuencias, presets clásicos de los 80 y pistas demo integradas.
 * Puedes modificar fácilmente aquí los valores en dB o añadir nuevos presets.
 */
object DeckCatalog {

    val EQ_FREQUENCIES = listOf(
        EqBandSpec(60f, "60"),
        EqBandSpec(150f, "150"),
        EqBandSpec(400f, "400"),
        EqBandSpec(1000f, "1K"),
        EqBandSpec(2400f, "2.4K"),
        EqBandSpec(6000f, "6K"),
        EqBandSpec(15000f, "15K")
    )

    val CLASSIC_80S_PRESETS = listOf(
        EqPreset(
            id = "flat",
            name = "FLAT STUDIO",
            subtitle = "Bypass lineal sin coloración",
            bandsDb = floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f)
        ),
        EqPreset(
            id = "loudness84",
            name = "LOUDNESS '84",
            subtitle = "Curva clásica de autorradio años 80",
            bandsDb = floatArrayOf(6f, 4.5f, -1.5f, -2f, 1.5f, 4.5f, 6.5f)
        ),
        EqPreset(
            id = "synthwave",
            name = "SYNTHWAVE",
            subtitle = "Subgrave profundo y brillo analógico",
            bandsDb = floatArrayOf(7f, 5f, 0f, -2.5f, 2f, 5.5f, 7f)
        ),
        EqPreset(
            id = "rock_arena",
            name = "ROCK ARENA",
            subtitle = "Pegada en medios y guitarras definidas",
            bandsDb = floatArrayOf(4.5f, 3f, -1f, 1.5f, 4f, 3.5f, 2f)
        ),
        EqPreset(
            id = "city_pop",
            name = "CITY POP",
            subtitle = "Voces sedosas y bajos funk",
            bandsDb = floatArrayOf(3.5f, 4.5f, 1f, 2f, 3f, 4f, 5f)
        ),
        EqPreset(
            id = "car_bass",
            name = "CAR SUBWOOFER",
            subtitle = "Refuerzo cabina frente al ruido de marcha",
            bandsDb = floatArrayOf(9f, 6.5f, 2f, -1f, 1f, 3f, 4f)
        ),
        EqPreset(
            id = "dolby_warm",
            name = "DOLBY B WARM",
            subtitle = "Calidez de cinta de cromo y agudos suaves",
            bandsDb = floatArrayOf(3f, 2f, 1.5f, 0.5f, -1.5f, -3.5f, -5f)
        )
    )

    val BUILTIN_80S_TRACKS = listOf(
        Track(
            id = "track-midnight-autobahn",
            title = "Midnight Autobahn",
            artist = "Kraftwagen 84",
            album = "Nachtfahrt",
            year = "1984",
            tapeType = "CrO2 70μs",
            fileExt = "WAV",
            durationSec = 36,
            isCustom = false,
            coverDrawableRes = R.drawable.cover_midnight_autobahn,
            synthProfile = SynthProfile(
                bpm = 118,
                rootMidi = 45,
                scale = intArrayOf(0, 2, 3, 5, 7, 8, 10),
                chords = arrayOf(
                    intArrayOf(57, 60, 64),
                    intArrayOf(53, 57, 60),
                    intArrayOf(55, 59, 62),
                    intArrayOf(52, 55, 59)
                ),
                style = "autobahn"
            )
        ),
        Track(
            id = "track-tokyo-cassette",
            title = "Tokyo Cassette",
            artist = "Pacific Breeze FM",
            album = "Aoyama Sunset",
            year = "1983",
            tapeType = "METAL IV",
            fileExt = "WAV",
            durationSec = 38,
            isCustom = false,
            coverDrawableRes = R.drawable.cover_tokyo_cassette,
            synthProfile = SynthProfile(
                bpm = 112,
                rootMidi = 48,
                scale = intArrayOf(0, 2, 4, 5, 7, 9, 11),
                chords = arrayOf(
                    intArrayOf(60, 64, 67, 71),
                    intArrayOf(57, 60, 64, 67),
                    intArrayOf(53, 57, 60, 64),
                    intArrayOf(55, 59, 62, 65)
                ),
                style = "citypop"
            )
        ),
        Track(
            id = "track-neon-palms",
            title = "Neon Palms",
            artist = "Ocean Drive 83",
            album = "Coastline Tape",
            year = "1983",
            tapeType = "CrO2 70μs",
            fileExt = "WAV",
            durationSec = 34,
            isCustom = false,
            coverDrawableRes = R.drawable.cover_neon_palms,
            synthProfile = SynthProfile(
                bpm = 104,
                rootMidi = 41,
                scale = intArrayOf(0, 2, 3, 5, 7, 8, 10),
                chords = arrayOf(
                    intArrayOf(53, 56, 60),
                    intArrayOf(49, 53, 56),
                    intArrayOf(51, 55, 58),
                    intArrayOf(48, 52, 55)
                ),
                style = "miami"
            )
        ),
        Track(
            id = "track-chrome-horizon",
            title = "Chrome Horizon",
            artist = "Analogwerk",
            album = "Oscillator Vol. 1",
            year = "1985",
            tapeType = "METAL IV",
            fileExt = "WAV",
            durationSec = 36,
            isCustom = false,
            coverDrawableRes = R.drawable.cover_chrome_horizon,
            synthProfile = SynthProfile(
                bpm = 124,
                rootMidi = 43,
                scale = intArrayOf(0, 2, 3, 5, 7, 8, 10),
                chords = arrayOf(
                    intArrayOf(55, 58, 62),
                    intArrayOf(51, 55, 58),
                    intArrayOf(53, 57, 60),
                    intArrayOf(50, 53, 57)
                ),
                style = "synthpop"
            )
        ),
        Track(
            id = "track-sunset-boulevard",
            title = "Sunset Boulevard",
            artist = "West Coast Cruisers",
            album = "Sodium Nights",
            year = "1985",
            tapeType = "NORMAL I",
            fileExt = "WAV",
            durationSec = 37,
            isCustom = false,
            coverDrawableRes = R.drawable.cover_sunset_boulevard,
            synthProfile = SynthProfile(
                bpm = 108,
                rootMidi = 40,
                scale = intArrayOf(0, 2, 4, 5, 7, 9, 11),
                chords = arrayOf(
                    intArrayOf(52, 56, 59),
                    intArrayOf(57, 61, 64),
                    intArrayOf(54, 57, 61),
                    intArrayOf(59, 63, 66)
                ),
                style = "cruiser"
            )
        )
    )
}
