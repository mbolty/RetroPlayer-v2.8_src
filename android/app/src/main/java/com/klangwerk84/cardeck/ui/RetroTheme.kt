package com.klangwerk84.cardeck.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface

/**
 * Paleta centralizada de colores, tipografías y utilidades de escala de 80sPlayer.
 *
 * TODOS los colores visibles de la interfaz (chasis de aluminio, madera barnizada,
 * pantalla VFD/OLED, vúmetros analógicos, botones, deslizadores, biblioteca y ecualizador)
 * se controlan desde este único archivo.
 */
object RetroTheme {

    // =========================================================================
    // 1. FONDO BASE DE VENTANA Y ALUMINIO CEPILLADO DEL CHASIS
    // =========================================================================
    val WINDOW_BG = Color.parseColor("#060709")

    val ALU_TOP = Color.parseColor("#ECEFF4")
    val ALU_UPPER = Color.parseColor("#CFD6DF")
    val ALU_MID = Color.parseColor("#E1E6ED")
    val ALU_LOWER = Color.parseColor("#B5BEC9")
    val ALU_BOTTOM = Color.parseColor("#959FAE")
    val ALU_BORDER = Color.parseColor("#596270")
    val ALU_SHEEN_STRONG = Color.argb(95, 255, 255, 255)
    val ALU_SHEEN_SOFT = Color.argb(55, 255, 255, 255)
    val ALU_SHEEN_FAINT = Color.argb(10, 255, 255, 255)
    val ALU_GRAIN_LIGHT = Color.argb(20, 255, 255, 255)
    val ALU_GRAIN_DARK = Color.argb(14, 34, 42, 54)
    val ALU_BEVEL_LIGHT = Color.argb(220, 255, 255, 255)
    val ALU_BEVEL_DARK = Color.argb(160, 30, 36, 44)

    // Tornillos ranurados de las esquinas del chasis
    val SCREW_HIGHLIGHT = Color.parseColor("#F8FAFC")
    val SCREW_MID = Color.parseColor("#B6C0CC")
    val SCREW_EDGE = Color.parseColor("#6E7886")
    val SCREW_SLOT = Color.parseColor("#4F5763")

    // =========================================================================
    // 2. MADERA NOGAL / CAOBA BARNIZADA (Tono cálido natural con vetas y laca)
    // =========================================================================
    val WOOD_TOP = Color.parseColor("#8C4A1D")        // Brillo cálido miel-caoba bajo el barniz
    val WOOD_UPPER = Color.parseColor("#743913")      // Nogal barnizado superior
    val WOOD_MID = Color.parseColor("#56260B")        // Corazón profundo de nogal/caoba
    val WOOD_LOWER = Color.parseColor("#682F10")      // Reflejo cálido inferior de la veta
    val WOOD_BOTTOM = Color.parseColor("#381706")     // Borde inferior oscuro satinado
    val WOOD_BORDER = Color.parseColor("#1D0B03")     // Contorno oscuro empotrado
    val WOOD_CENTER_GLOW = Color.argb(52, 212, 118, 44)   // Calidez ámbar del barniz bajo luz
    val WOOD_GRAIN_DARK = Color.argb(48, 22, 7, 1)        // Veta orgánica oscura
    val WOOD_GRAIN_WARM = Color.argb(26, 238, 154, 72)    // Veta dorada/miel translúcida
    val WOOD_VARNISH_SHEEN = Color.argb(38, 255, 224, 178)// Reflejo diagonal de laca brillante
    val WOOD_VARNISH_TOP = Color.argb(65, 255, 210, 150)  // Bisel superior barnizado
    val WOOD_INNER_SHADOW = Color.argb(140, 12, 4, 0)     // Sombra interior del rebaje en madera

    // =========================================================================
    // 3. PANELES CRISTAL VFD / OLED, PANTALLAS Y TARJETAS
    // =========================================================================
    val HOUSING_DARK = Color.parseColor("#0C0E12")
    val HOUSING_TRIM = Color.parseColor("#231206")
    val GLASS_BG = Color.parseColor("#050608")
    val GLASS_BORDER = Color.parseColor("#1F242E")
    val PANEL_CARD_BG = Color.parseColor("#101216")
    val PANEL_ROW_BG = Color.parseColor("#0D0F13")
    val PANEL_ROW_ACTIVE = Color.parseColor("#1D170C")

    // Marco de la carátula dentro del display OLED
    val COVER_FRAME_BG = Color.parseColor("#14171E")
    val COVER_FRAME_BORDER = Color.parseColor("#2C313C")

    // =========================================================================
    // 4. TEXTOS, ÁMBAR VFD Y ESTADOS DE AVISO
    // =========================================================================
    val TEXT_WOOD_CREAM = Color.parseColor("#EFE0C6")
    val TEXT_DISPLAY_PRIMARY = Color.parseColor("#F7F1E3")
    val TEXT_DISPLAY_SUB = Color.parseColor("#E6C88A")
    val TEXT_MUTED = Color.parseColor("#8D96A6")
    val TEXT_ERROR = Color.parseColor("#F87171")
    val AMBER_BRIGHT = Color.parseColor("#FFBC2A")
    val AMBER_GLOW = Color.parseColor("#FFA200")
    val AMBER_DARK = Color.parseColor("#734500")

    // Cabeceras y etiquetas de las pantallas Biblioteca y EQ & FX
    val SCREEN_TITLE_TEXT = Color.parseColor("#FBF3E4")
    val SCREEN_SUBTITLE_TEXT = Color.parseColor("#EAD4B0")

    // =========================================================================
    // 5. TECLAS METÁLICAS TÁCTILES, ICONOS Y LEDS PILOTO
    // =========================================================================
    val KEY_TOP = Color.parseColor("#F5F7FA")
    val KEY_UPPER = Color.parseColor("#DEE4EC")
    val KEY_LOWER = Color.parseColor("#C5CDD7")
    val KEY_BOTTOM = Color.parseColor("#9FA9B7")
    val KEY_TEXT = Color.parseColor("#1A1F28")
    val KEY_TEXT_DISABLED = Color.parseColor("#6B7280")
    val KEY_BRUSH_LINE = Color.argb(24, 255, 255, 255)
    val KEY_TOP_BEVEL = Color.argb(225, 255, 255, 255)
    val KEY_TOP_BEVEL_PRESSED = Color.argb(90, 255, 255, 255)
    val PLAY_ICON_TINT = Color.parseColor("#D97706")

    val KEY_ACT_TOP = Color.parseColor("#F7EFE0")
    val KEY_ACT_UPPER = Color.parseColor("#E5D8C0")
    val KEY_ACT_LOWER = Color.parseColor("#CDBDA2")
    val KEY_ACT_BOTTOM = Color.parseColor("#B2A288")
    val KEY_ACT_BORDER = Color.parseColor("#9E6508")

    // LEDs piloto (verde Shuffle/Repeat/FX, naranja Play, rojo Peak)
    val LED_GREEN_ON = Color.parseColor("#22FF66")
    val LED_GREEN_OFF = Color.parseColor("#182B1E")
    val LED_GREEN_STROKE_ON = Color.parseColor("#B8FFD2")
    val LED_GREEN_STROKE_OFF = Color.parseColor("#2B352D")
    val LED_ORANGE_ON = Color.parseColor("#FF9D14")
    val LED_ORANGE_OFF = Color.parseColor("#3D2207")
    val LED_ORANGE_STROKE_ON = Color.parseColor("#FFE0A3")
    val LED_ORANGE_STROKE_OFF = Color.parseColor("#241305")
    val LED_RED_ON = Color.parseColor("#EF4444")
    val LED_RED_OFF = Color.parseColor("#361105")
    val LED_NEUTRAL_OFF = Color.parseColor("#222831")

    // =========================================================================
    // 6. PLACA DE PROGRESO Y DESLIZADORES MECÁNICOS
    // =========================================================================
    val SCRUBBER_PLATE_TOP = Color.parseColor("#EDF1F5")
    val SCRUBBER_PLATE_UPPER = Color.parseColor("#D8DFE7")
    val SCRUBBER_PLATE_LOWER = Color.parseColor("#C6CED8")
    val SCRUBBER_PLATE_BOTTOM = Color.parseColor("#AAB4C1")
    val SCRUBBER_PLATE_BORDER = Color.parseColor("#626C7A")
    val SCRUBBER_TITLE_TEXT = Color.parseColor("#171C24")
    val SCRUBBER_TIME_TEXT = Color.parseColor("#343C48")

    val SLIDER_SHADOW = Color.argb(175, 0, 0, 0)
    val SLIDER_TICK_PROGRESO = Color.parseColor("#B41B2029")
    val SLIDER_TICK_DEFAULT = Color.parseColor("#889AA3B2")
    val SLIDER_TRACK_BG = Color.parseColor("#080A0E")
    val SLIDER_TRACK_BORDER = Color.parseColor("#2B303A")
    val SLIDER_FILL_PROGRESO = Color.parseColor("#CCFFA01A")
    val SLIDER_KNOB_1 = Color.parseColor("#8791A0")
    val SLIDER_KNOB_2 = Color.parseColor("#D9E0E8")
    val SLIDER_KNOB_3 = Color.parseColor("#F8FAFC")
    val SLIDER_KNOB_4 = Color.parseColor("#C4CCD7")
    val SLIDER_KNOB_5 = Color.parseColor("#E8EDF4")
    val SLIDER_KNOB_6 = Color.parseColor("#7D8796")
    val SLIDER_KNOB_BORDER = Color.parseColor("#4E5663")
    val SLIDER_KNOB_SLOT = Color.parseColor("#181C24")

    val SLIDER_EQ_TRACK_BG = Color.parseColor("#151820")
    val SLIDER_EQ_TRACK_BORDER = Color.parseColor("#2A2F3A")
    val SLIDER_EQ_ZERO_TICK = Color.parseColor("#545C6C")
    val SLIDER_EQ_FILL = Color.parseColor("#D8F59E0B")
    val SLIDER_EQ_KNOB_TOP = Color.parseColor("#F4F7FB")
    val SLIDER_EQ_KNOB_MID = Color.parseColor("#CDD5DF")
    val SLIDER_EQ_KNOB_BOTTOM = Color.parseColor("#8A94A3")

    // =========================================================================
    // 7. VÚMETROS ANALÓGICOS L/R (Carcasa, iluminación ámbar, escala y aguja)
    // =========================================================================
    val VU_CASE_BG = Color.parseColor("#111419")
    val VU_CASE_BORDER = Color.parseColor("#343944")
    val VU_GLASS_BORDER = Color.parseColor("#1B1003")
    val VU_GLOW_CENTER_RGB = intArrayOf(255, 240, 184)
    val VU_GLOW_MID_RGB = intArrayOf(248, 198, 92)
    val VU_GLOW_OUTER_RGB = intArrayOf(212, 134, 34)
    val VU_GLOW_EDGE = Color.argb(250, 132, 72, 12)
    val VU_GUIDE_ARC = Color.argb(100, 58, 32, 5)
    val VU_SCALE_NORMAL = Color.parseColor("#1B1004")
    val VU_SCALE_OVERLOAD = Color.parseColor("#C81E1E")
    val VU_TICK_MINOR_NORMAL = Color.parseColor("#241404")
    val VU_TICK_MAJOR_NORMAL = Color.parseColor("#180E03")
    val VU_TICK_OVERLOAD = Color.parseColor("#B91C1C")
    val VU_LABEL_NORMAL = Color.parseColor("#1F1103")
    val VU_LABEL_OVERLOAD = Color.parseColor("#A31111")
    val VU_CHANNEL_LABEL = Color.parseColor("#291604")
    val VU_GLASS_GLARE_1 = Color.argb(56, 255, 255, 255)
    val VU_GLASS_GLARE_2 = Color.argb(12, 255, 255, 255)
    val VU_NEEDLE_SHADOW = Color.argb(72, 0, 0, 0)
    val VU_NEEDLE_BODY = Color.parseColor("#140C03")
    val VU_NEEDLE_TIP = Color.parseColor("#B91C1C")
    val VU_PIVOT_BG = Color.parseColor("#181A1F")
    val VU_PIVOT_BORDER = Color.parseColor("#3B404B")
    val VU_PIVOT_CENTER = Color.parseColor("#0B0C0F")
    val VU_LED_RED_HALO = Color.argb(110, 239, 68, 68)

    // =========================================================================
    // 8. ECUALIZADOR, TARJETAS FX, BIBLIOTECA Y EXPLORADOR USB
    // =========================================================================
    val EQ_WELL_BG = Color.parseColor("#0A0B0E")
    val EQ_WELL_BORDER = Color.parseColor("#222630")
    val EQ_FREQ_LABEL = Color.parseColor("#9EA6B5")
    val FX_CARD_BG = Color.parseColor("#0B0D10")
    val FX_CARD_BORDER = Color.parseColor("#222630")
    val FX_CARD_TEXT = Color.parseColor("#ECE4D4")
    val DIM_CARD_BORDER = Color.parseColor("#2A2418")
    val DIM_TITLE_TEXT = Color.parseColor("#F3EBDA")

    val BANNER_WARN_BG = Color.parseColor("#261608")
    val BANNER_WARN_BORDER = Color.parseColor("#F59E0B")
    val BANNER_WARN_TEXT = Color.parseColor("#FEF3C7")
    val BANNER_NOTICE_BG = Color.parseColor("#1D170C")
    val BANNER_NOTICE_TEXT = Color.parseColor("#FDE68A")

    val INPUT_BG = Color.parseColor("#0B0D10")
    val LIST_BORDER = Color.parseColor("#331C0A")
    val INPUT_HINT = Color.parseColor("#6D7585")
    val INPUT_TEXT = Color.parseColor("#F4EDE0")
    val LIST_THUMB_BG = Color.parseColor("#161920")
    val LIST_INDEX_TEXT = Color.parseColor("#6F7787")
    val LIST_TITLE_TEXT = Color.parseColor("#F2EAD9")
    val LIST_SECONDARY_TEXT = Color.parseColor("#9DA6B5")

    // =========================================================================
    // 9. TIPOGRAFÍAS Y UTILIDADES DE ESCALA / ATENUACIÓN ÁMBAR
    // =========================================================================
    val FONT_DISPLAY: Typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    val FONT_BODY: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val FONT_BODY_BOLD: Typeface = Typeface.create("sans-serif", Typeface.BOLD)
    val FONT_MONO: Typeface = Typeface.create("monospace", Typeface.BOLD)

    /** Convierte dp a píxeles exactos según la densidad de pantalla del autorradio. */
    fun dp(context: Context, value: Float): Float =
        value * context.resources.displayMetrics.density

    fun dpInt(context: Context, value: Float): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()

    /** Aplica el regulador nocturno ámbar sin apagar nunca por debajo de un mínimo legible. */
    fun amberWithBrightness(brightness: Float, baseColor: Int = AMBER_BRIGHT): Int {
        val factor = 0.52f + 0.48f * brightness.coerceIn(0.18f, 1f)
        val r = (Color.red(baseColor) * factor).toInt().coerceIn(0, 255)
        val g = (Color.green(baseColor) * factor).toInt().coerceIn(0, 255)
        val b = (Color.blue(baseColor) * factor).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }
}
