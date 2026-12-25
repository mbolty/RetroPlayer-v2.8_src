package com.klangwerk84.cardeck.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.klangwerk84.cardeck.model.DeckView
import com.klangwerk84.cardeck.model.RepeatMode
import com.klangwerk84.cardeck.model.StereoVuLevels
import com.klangwerk84.cardeck.model.Track
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Pantalla principal del reproductor retro 80sPlayer (100% Nativo Android).
 *
 * Distribución optimizada para pantallas horizontales de autorradio (y adaptable):
 * - Columna Izquierda: Pantalla OLED negra (Carátula cuadrada ligeramente ampliada + tipo de cinta
 *   + reloj digital ámbar gigante, SIN cuenta regresiva superior, y debajo título + artista/álbum + .EXT
 *   alineados a la izquierda) + barra de aluminio cepillado "PROGRESO" alineada por abajo.
 * - Columna Derecha: Vúmetros analógicos L/R + teclas « REW / PLAY / FF » + fila SHUFFLE / LED / REPEAT
 *   + deslizador maestro de VOLUME + botones BIBLIOTECA y EQ & FX.
 */
class PlayerDeckView(context: Context) : LinearLayout(context) {

    interface Callbacks {
        fun onTogglePlay()
        fun onPrev()
        fun onNext()
        fun onSeek(seconds: Double)
        fun onToggleShuffle()
        fun onCycleRepeat()
        fun onChangeVolume(volume: Float)
        fun onToggleMute()
        fun onNavigate(view: DeckView)
    }

    var callbacks: Callbacks? = null

    private val coverImageView: ImageView
    private val tapeTypeText: TextView
    private val mainClockText: TextView
    private val titleText: TextView
    private val subtitleText: TextView
    private val extText: TextView
    private val errorText: TextView

    private val scrubberElapsedText: TextView
    private val scrubberTotalText: TextView
    private val scrubberSlider: RetroSliderView

    val vuMeterView: VuMeterView

    private val rewLabel: TextView
    private val rewBtn: DeckKeyButton
    private val playLabel: TextView
    private val playBtn: DeckKeyButton
    private val ffLabel: TextView
    private val ffBtn: DeckKeyButton

    private val shuffleLed: View
    private val shuffleBtn: DeckKeyButton
    private val playPilotLed: View
    private val repeatLabel: TextView
    private val repeatBtn: DeckKeyButton
    private val repeatLed: View

    private val muteBtn: DeckKeyButton
    private val volumeSlider: RetroSliderView
    private val volumePctText: TextView

    private val libraryBtn: DeckKeyButton
    private val eqBtn: DeckKeyButton

    private var isScrubbingUser = false
    private var currentTrackId: String = ""
    private var currentCoverKey: String = ""
    private var lastDurationSec = 36.0
    private var nightBrightness = 0.85f

    init {
        orientation = HORIZONTAL
        val dm = resources.displayMetrics
        val heightDp = dm.heightPixels / dm.density
        // Escala de diseño equilibrada: nunca encoge textos por debajo de legible y crece en pantallas grandes
        val layoutScale = (heightDp / 480f).coerceIn(0.84f, 1.45f)
        val textScale = (heightDp / 480f).coerceIn(0.94f, 1.38f)
        fun sdp(dpVal: Float): Int = RetroTheme.dpInt(context, dpVal * layoutScale)

        val padV = sdp(10f)
        val padH = RetroTheme.dpInt(context, 12f)
        setPadding(padH, padV, padH, padV)

        // =====================================================================
        // COLUMNA IZQUIERDA (50%): Display OLED + Barra PROGRESO
        // =====================================================================
        val leftCol = LinearLayout(context).apply {
            orientation = VERTICAL
        }

        val displayPanel = VfdGlassPanel(context, innerBlack = true).apply {
            val dpPadH = RetroTheme.dpInt(context, 16f)
            val dpPadV = sdp(12f)
            setPadding(dpPadH, dpPadV, dpPadH, dpPadV)
        }

        // Fila superior del display: Carátula cuadrada grande autoajustada + Tipo de cinta + Reloj gigante
        var coverFrameRef: FrameLayout? = null
        val upperRow = object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val availW = MeasureSpec.getSize(widthMeasureSpec)
                val availH = MeasureSpec.getSize(heightMeasureSpec)
                val hMode = MeasureSpec.getMode(heightMeasureSpec)
                val cf = coverFrameRef
                if (cf != null && hMode != MeasureSpec.UNSPECIFIED && availW > 0 && availH > 0) {
                    // Ocupa hasta el 94% de la altura libre del display y hasta el 50% del ancho
                    val target = min((availH * 0.94f).toInt(), (availW * 0.50f).toInt())
                    val lp = cf.layoutParams as LayoutParams
                    if (target > 0 && (lp.width != target || lp.height != target)) {
                        lp.width = target
                        lp.height = target
                    }
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val initialCoverSize = sdp(168f)
        val coverFrame = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                setColor(RetroTheme.COVER_FRAME_BG)
                setStroke(RetroTheme.dpInt(context, 1f), RetroTheme.COVER_FRAME_BORDER)
                cornerRadius = RetroTheme.dp(context, 6f)
            }
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, RetroTheme.dp(context, 6f))
                }
            }
        }
        coverFrameRef = coverFrame
        coverImageView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        coverFrame.addView(coverImageView, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        upperRow.addView(coverFrame, LayoutParams(initialCoverSize, initialCoverSize).apply {
            marginEnd = RetroTheme.dpInt(context, 16f)
        })

        // Zona derecha del display: Tipo de Cinta + Reloj Ámbar Gigante (SIN cuenta regresiva)
        val clockBox = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tapeTypeText = TextView(context).apply {
            typeface = RetroTheme.FONT_MONO
            textSize = (13.5f * textScale).coerceIn(12f, 18f)
            letterSpacing = 0.14f
            setTextColor(RetroTheme.AMBER_BRIGHT)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        mainClockText = TextView(context).apply {
            typeface = RetroTheme.FONT_MONO
            textSize = (46f * textScale).coerceIn(38f, 64f)
            setTextColor(RetroTheme.AMBER_BRIGHT)
            text = "00:00"
            setShadowLayer(RetroTheme.dp(context, 8f), 0f, 0f, RetroTheme.AMBER_GLOW)
        }
        clockBox.addView(tapeTypeText)
        clockBox.addView(mainClockText, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = sdp(4f)
        })
        upperRow.addView(clockBox, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        displayPanel.addView(upperRow, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        // Fila inferior del display: Título, Artista/Álbum y Extensión alineados a la izquierda debajo de la carátula
        val infoBox = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.START
        }
        titleText = TextView(context).apply {
            typeface = RetroTheme.FONT_DISPLAY
            textSize = (24f * textScale).coerceIn(20f, 32f)
            setTextColor(RetroTheme.TEXT_DISPLAY_PRIMARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val metaRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
        }
        subtitleText = TextView(context).apply {
            typeface = RetroTheme.FONT_BODY
            textSize = (15f * textScale).coerceIn(13.5f, 20f)
            setTextColor(RetroTheme.TEXT_DISPLAY_SUB)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        extText = TextView(context).apply {
            typeface = RetroTheme.FONT_MONO
            textSize = (13.5f * textScale).coerceIn(12f, 18f)
            setTextColor(RetroTheme.AMBER_BRIGHT)
            setPadding(RetroTheme.dpInt(context, 8f), 0, 0, 0)
        }
        metaRow.addView(subtitleText, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        metaRow.addView(extText, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        errorText = TextView(context).apply {
            typeface = RetroTheme.FONT_BODY
            textSize = (12f * textScale).coerceIn(11f, 15f)
            setTextColor(RetroTheme.TEXT_ERROR)
            visibility = GONE
        }

        infoBox.addView(titleText)
        infoBox.addView(metaRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = sdp(3f)
        })
        infoBox.addView(errorText, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = sdp(2f)
        })
        displayPanel.addView(infoBox, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = sdp(8f)
        })

        leftCol.addView(displayPanel, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        // Placa inferior de aluminio cepillado "PROGRESO" alineada al ras con BIBLIOTECA y EQ & FX
        val bottomRowHeightPx = sdp(56f).coerceIn(RetroTheme.dpInt(context, 48f), RetroTheme.dpInt(context, 78f))
        val bottomRowMarginTopPx = sdp(10f)

        val scrubberPlate = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            val hPad = RetroTheme.dpInt(context, 12f)
            val vPad = sdp(4f)
            setPadding(hPad, vPad, hPad, vPad)
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    RetroTheme.SCRUBBER_PLATE_TOP,
                    RetroTheme.SCRUBBER_PLATE_UPPER,
                    RetroTheme.SCRUBBER_PLATE_LOWER,
                    RetroTheme.SCRUBBER_PLATE_BOTTOM
                )
            ).apply {
                cornerRadius = RetroTheme.dp(context, 6f)
                setStroke(RetroTheme.dpInt(context, 1f), RetroTheme.SCRUBBER_PLATE_BORDER)
            }
        }

        val scrubberHeader = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        scrubberElapsedText = TextView(context).apply {
            typeface = RetroTheme.FONT_MONO
            textSize = (12f * textScale).coerceIn(11f, 15.5f)
            setTextColor(RetroTheme.SCRUBBER_TIME_TEXT)
            text = "00:00"
        }
        val scrubberTitle = TextView(context).apply {
            typeface = RetroTheme.FONT_DISPLAY
            textSize = (12f * textScale).coerceIn(11f, 15.5f)
            letterSpacing = 0.18f
            gravity = Gravity.CENTER
            setTextColor(RetroTheme.SCRUBBER_TITLE_TEXT)
            text = "PROGRESO"
        }
        scrubberTotalText = TextView(context).apply {
            typeface = RetroTheme.FONT_MONO
            textSize = (12f * textScale).coerceIn(11f, 15.5f)
            setTextColor(RetroTheme.SCRUBBER_TIME_TEXT)
            text = "00:00"
        }
        scrubberHeader.addView(scrubberElapsedText)
        scrubberHeader.addView(scrubberTitle, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        scrubberHeader.addView(scrubberTotalText)

        scrubberSlider = RetroSliderView(context).apply {
            styleMode = RetroSliderView.StyleMode.PROGRESO
            minValue = 0f
            maxValue = 100f
            onValueChanged = { newVal, fromUser ->
                if (fromUser) {
                    isScrubbingUser = true
                    scrubberElapsedText.text = formatTime(newVal.toDouble())
                    mainClockText.text = formatTime(newVal.toDouble())
                }
            }
            onDragFinished = { finalVal ->
                isScrubbingUser = false
                callbacks?.onSeek(finalVal.toDouble())
            }
        }

        scrubberPlate.addView(scrubberHeader)
        scrubberPlate.addView(scrubberSlider, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        // Altura idéntica a BIBLIOTECA y EQ & FX para alineación exacta por la parte inferior
        leftCol.addView(scrubberPlate, LayoutParams(LayoutParams.MATCH_PARENT, bottomRowHeightPx).apply {
            topMargin = bottomRowMarginTopPx
        })

        // =====================================================================
        // COLUMNA DERECHA (50%): Pila superior proporcionada + fila inferior alineada
        // =====================================================================
        val rightCol = LinearLayout(context).apply {
            orientation = VERTICAL
        }

        // Contenedor con pesos equilibrados: evita que los vúmetros se estiren y compriman los botones
        val rightTopStack = LinearLayout(context).apply {
            orientation = VERTICAL
        }

        // 1. Doble Vúmetro L/R panorámico (~29% del bloque superior, nunca estirado a lo alto)
        val vuPanel = VfdGlassPanel(context, innerBlack = false).apply {
            val vPad = sdp(6f)
            setPadding(vPad, vPad, vPad, vPad)
        }
        vuMeterView = VuMeterView(context)
        vuPanel.addView(vuMeterView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        rightTopStack.addView(vuPanel, LayoutParams(LayoutParams.MATCH_PARENT, 0, 2.55f))

        rightTopStack.addView(View(context), LayoutParams(LayoutParams.MATCH_PARENT, 0, 0.25f))

        // 2. Teclas principales « REW / PLAY-PAUSE / FF » (amplias y táctiles)
        val transportRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
        }
        val transportLblSp = (12f * textScale).coerceIn(11f, 15.5f)
        rewLabel = makeEngravedLabel("« REW", sizeSp = transportLblSp)
        rewBtn = DeckKeyButton(context).apply {
            icon = DeckIcon.REW
            setOnClickListener { callbacks?.onPrev() }
        }
        playLabel = makeEngravedLabel("PLAY", sizeSp = transportLblSp)
        playBtn = DeckKeyButton(context).apply {
            icon = DeckIcon.PLAY
            iconTint = RetroTheme.PLAY_ICON_TINT
            setOnClickListener { callbacks?.onTogglePlay() }
        }
        ffLabel = makeEngravedLabel("FF »", sizeSp = transportLblSp)
        ffBtn = DeckKeyButton(context).apply {
            icon = DeckIcon.FF
            setOnClickListener { callbacks?.onNext() }
        }

        transportRow.addView(wrapWithTopLabel(rewLabel, rewBtn, 0),
            LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = RetroTheme.dpInt(context, 8f) })
        transportRow.addView(wrapWithTopLabel(playLabel, playBtn, 0),
            LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = RetroTheme.dpInt(context, 8f) })
        transportRow.addView(wrapWithTopLabel(ffLabel, ffBtn, 0),
            LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))

        rightTopStack.addView(transportRow, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1.90f))

        rightTopStack.addView(View(context), LayoutParams(LayoutParams.MATCH_PARENT, 0, 0.22f))

        // 3. Fila SHUFFLE + LED naranja Play central + REPEAT
        val modeRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val modeLblSp = (11f * textScale).coerceIn(10f, 14.5f)

        val shuffleGroup = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { callbacks?.onToggleShuffle() }
        }
        shuffleLed = makeLedDot(RetroTheme.LED_GREEN_OFF)
        val shuffleLbl = makeEngravedLabel("SHUFFLE", sizeSp = modeLblSp)
        shuffleBtn = DeckKeyButton(context).apply {
            icon = DeckIcon.SHUFFLE
            setOnClickListener { callbacks?.onToggleShuffle() }
        }
        val ledDotPx = sdp(12f).coerceIn(RetroTheme.dpInt(context, 10f), RetroTheme.dpInt(context, 16f))
        shuffleGroup.addView(shuffleLed, LayoutParams(ledDotPx, ledDotPx).apply {
            marginEnd = RetroTheme.dpInt(context, 8f)
        })
        shuffleGroup.addView(wrapWithTopLabel(shuffleLbl, shuffleBtn, 0),
            LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))

        playPilotLed = makeLedDot(RetroTheme.LED_ORANGE_OFF)

        val repeatGroup = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { callbacks?.onCycleRepeat() }
        }
        repeatLabel = makeEngravedLabel("REPEAT", sizeSp = modeLblSp)
        repeatBtn = DeckKeyButton(context).apply {
            icon = DeckIcon.REPEAT
            setOnClickListener { callbacks?.onCycleRepeat() }
        }
        repeatLed = makeLedDot(RetroTheme.LED_GREEN_OFF)
        repeatGroup.addView(wrapWithTopLabel(repeatLabel, repeatBtn, 0),
            LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        repeatGroup.addView(repeatLed, LayoutParams(ledDotPx, ledDotPx).apply {
            marginStart = RetroTheme.dpInt(context, 8f)
        })

        val pilotPx = sdp(14f).coerceIn(RetroTheme.dpInt(context, 12f), RetroTheme.dpInt(context, 18f))
        modeRow.addView(shuffleGroup, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        modeRow.addView(playPilotLed, LayoutParams(pilotPx, pilotPx).apply {
            marginStart = RetroTheme.dpInt(context, 10f)
            marginEnd = RetroTheme.dpInt(context, 10f)
        })
        modeRow.addView(repeatGroup, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))

        rightTopStack.addView(modeRow, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1.25f))

        rightTopStack.addView(View(context), LayoutParams(LayoutParams.MATCH_PARENT, 0, 0.22f))

        // 4. Bloque completo de Volumen Maestro con pomo cuadrado grande
        val volSection = LinearLayout(context).apply {
            orientation = VERTICAL
        }
        val volTitle = makeEngravedLabel("VOLUME", sizeSp = (12f * textScale).coerceIn(11f, 15.5f))
        volSection.addView(volTitle, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val volHousing = VfdGlassPanel(context, innerBlack = true).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val hP = RetroTheme.dpInt(context, 10f)
            val vP = sdp(8f)
            setPadding(hP, vP, hP, vP)
        }
        muteBtn = DeckKeyButton(context).apply {
            label = "VOL"
            textSizeSp = (11f * textScale).coerceIn(10.5f, 14.5f)
            setOnClickListener { callbacks?.onToggleMute() }
        }
        volumeSlider = RetroSliderView(context).apply {
            styleMode = RetroSliderView.StyleMode.VOLUME
            minValue = 0f
            maxValue = 1f
            value = 0.85f
            onValueChanged = { valF, fromUser ->
                if (fromUser) callbacks?.onChangeVolume(valF)
            }
        }
        volumePctText = TextView(context).apply {
            typeface = RetroTheme.FONT_MONO
            textSize = (14f * textScale).coerceIn(12.5f, 18f)
            gravity = Gravity.END
            setTextColor(RetroTheme.AMBER_BRIGHT)
            text = "85%"
        }
        volHousing.addView(muteBtn, LayoutParams(sdp(46f), LayoutParams.MATCH_PARENT))
        volHousing.addView(volumeSlider, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
            marginStart = RetroTheme.dpInt(context, 6f)
            marginEnd = RetroTheme.dpInt(context, 6f)
        })
        volHousing.addView(volumePctText, LayoutParams(sdp(46f), LayoutParams.WRAP_CONTENT))

        volSection.addView(volHousing, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = sdp(3f)
        })

        rightTopStack.addView(volSection, LayoutParams(LayoutParams.MATCH_PARENT, 0, 2.05f))

        rightCol.addView(rightTopStack, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        // 5. Botones inferiores BIBLIOTECA y EQ & FX (misma altura exacta que PROGRESO)
        val navRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
        }
        val navTextSp = (14.5f * textScale).coerceIn(13f, 18.5f)
        libraryBtn = DeckKeyButton(context).apply {
            icon = DeckIcon.LIBRARY
            label = "BIBLIOTECA"
            textSizeSp = navTextSp
            setOnClickListener { callbacks?.onNavigate(DeckView.LIBRARY) }
        }
        eqBtn = DeckKeyButton(context).apply {
            icon = DeckIcon.EQ
            label = "EQ & FX"
            textSizeSp = navTextSp
            setOnClickListener { callbacks?.onNavigate(DeckView.EQ_FX) }
        }
        navRow.addView(libraryBtn, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
            marginEnd = RetroTheme.dpInt(context, 10f)
        })
        navRow.addView(eqBtn, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))

        rightCol.addView(navRow, LayoutParams(LayoutParams.MATCH_PARENT, bottomRowHeightPx).apply {
            topMargin = bottomRowMarginTopPx
        })

        // Añadimos ambas columnas simétricas 50% / 50%
        addView(leftCol, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
            marginEnd = RetroTheme.dpInt(context, 12f)
        })
        addView(rightCol, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
    }

    // -------------------------------------------------------------------------
    // Actualización reactiva de estado desde MainActivity / AudioController
    // -------------------------------------------------------------------------

    fun bindTrack(track: Track) {
        currentTrackId = track.id
        titleText.text = track.title
        subtitleText.text = "${track.artist} · ${track.album}"
        extText.text = ".${track.fileExt.ifBlank { "AUDIO" }}"
        tapeTypeText.text = track.tapeType
        lastDurationSec = track.durationSec.toDouble().coerceAtLeast(1.0)
        scrubberTotalText.text = formatTime(lastDurationSec)
        scrubberSlider.maxValue = lastDurationSec.toFloat()

        val coverKey = "${track.id}|${track.coverPath.orEmpty()}|${track.coverDrawableRes}"
        if (coverKey != currentCoverKey) {
            currentCoverKey = coverKey
            refreshCoverBitmap(track)
        }
    }

    fun refreshCoverIfMatches(trackId: String, track: Track) {
        if (trackId == currentTrackId) {
            currentCoverKey = ""
            bindTrack(track)
        }
    }

    private fun refreshCoverBitmap(track: Track) {
        val bmp: Bitmap? = try {
            when {
                !track.coverPath.isNullOrBlank() && File(track.coverPath).exists() -> {
                    BitmapFactory.decodeFile(track.coverPath)
                }
                track.coverDrawableRes != 0 -> {
                    BitmapFactory.decodeResource(resources, track.coverDrawableRes)
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }

        if (bmp != null) {
            coverImageView.setImageBitmap(bmp)
        } else {
            coverImageView.setImageResource(com.klangwerk84.cardeck.R.drawable.ic_notification_cassette)
        }
    }

    fun updatePlaybackState(isPlaying: Boolean) {
        playLabel.text = if (isPlaying) "PAUSE" else "PLAY"
        playBtn.icon = if (isPlaying) DeckIcon.PAUSE else DeckIcon.PLAY
        vuMeterView.setPlaybackActive(isPlaying)

        val bg = playPilotLed.background as? GradientDrawable
        bg?.setColor(if (isPlaying) RetroTheme.LED_ORANGE_ON else RetroTheme.LED_ORANGE_OFF)
        bg?.setStroke(
            RetroTheme.dpInt(context, 1f),
            if (isPlaying) RetroTheme.LED_ORANGE_STROKE_ON else RetroTheme.LED_ORANGE_STROKE_OFF
        )
    }

    fun updateProgress(positionSec: Double, durationSec: Double) {
        if (durationSec > 0.5) {
            lastDurationSec = durationSec
            scrubberTotalText.text = formatTime(durationSec)
            scrubberSlider.maxValue = durationSec.toFloat()
        }
        if (!isScrubbingUser) {
            val clamped = min(max(0.0, positionSec), lastDurationSec)
            scrubberElapsedText.text = formatTime(clamped)
            mainClockText.text = formatTime(clamped)
            scrubberSlider.value = clamped.toFloat()
        }
    }

    fun updateTransportModes(shuffle: Boolean, repeatMode: RepeatMode) {
        val sBg = shuffleLed.background as? GradientDrawable
        sBg?.setColor(if (shuffle) RetroTheme.LED_GREEN_ON else RetroTheme.LED_GREEN_OFF)
        sBg?.setStroke(
            RetroTheme.dpInt(context, 1f),
            if (shuffle) RetroTheme.LED_GREEN_STROKE_ON else RetroTheme.LED_GREEN_STROKE_OFF
        )
        shuffleBtn.isActiveKey = shuffle

        val repActive = repeatMode != RepeatMode.OFF
        repeatLabel.text = when (repeatMode) {
            RepeatMode.OFF -> "REPEAT"
            RepeatMode.ALL -> "REP ALL"
            RepeatMode.ONE -> "REP 1"
        }
        repeatBtn.icon = if (repeatMode == RepeatMode.ONE) DeckIcon.REPEAT_ONE else DeckIcon.REPEAT
        repeatBtn.isActiveKey = repActive
        val rBg = repeatLed.background as? GradientDrawable
        rBg?.setColor(if (repActive) RetroTheme.LED_GREEN_ON else RetroTheme.LED_GREEN_OFF)
        rBg?.setStroke(
            RetroTheme.dpInt(context, 1f),
            if (repActive) RetroTheme.LED_GREEN_STROKE_ON else RetroTheme.LED_GREEN_STROKE_OFF
        )
    }

    fun updateVolume(volume: Float, muted: Boolean) {
        val effective = if (muted) 0f else volume.coerceIn(0f, 1f)
        volumeSlider.value = effective
        volumePctText.text = "${(effective * 100f).toInt()}%"
        muteBtn.label = if (muted || effective == 0f) "MUTE" else "VOL"
        muteBtn.isActiveKey = muted
    }

    fun updateNightBrightness(brightness: Float) {
        nightBrightness = brightness
        vuMeterView.setNightBrightness(brightness)
        scrubberSlider.nightBrightness = brightness
        volumeSlider.nightBrightness = brightness
        val amber = RetroTheme.amberWithBrightness(brightness)
        mainClockText.setTextColor(amber)
        tapeTypeText.setTextColor(amber)
        extText.setTextColor(amber)
        volumePctText.setTextColor(amber)
    }

    fun setPlaybackError(message: String?) {
        if (message.isNullOrBlank()) {
            errorText.visibility = GONE
        } else {
            errorText.text = message
            errorText.visibility = VISIBLE
        }
    }

    fun setVuProvider(provider: () -> StereoVuLevels) {
        vuMeterView.levelProvider = provider
    }

    // -------------------------------------------------------------------------
    // Helpers de construcción visual
    // -------------------------------------------------------------------------

    private fun makeEngravedLabel(text: String, sizeSp: Float = 11f): TextView {
        return TextView(context).apply {
            this.text = text
            typeface = RetroTheme.FONT_DISPLAY
            textSize = sizeSp
            letterSpacing = 0.16f
            gravity = Gravity.CENTER
            setTextColor(RetroTheme.TEXT_WOOD_CREAM)
            setShadowLayer(RetroTheme.dp(context, 2f), 0f, RetroTheme.dp(context, 1f), Color.BLACK)
        }
    }

    private fun wrapWithTopLabel(label: TextView, btn: View, btnHeightPx: Int): LinearLayout {
        return LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            val btnLp = if (btnHeightPx > 0) {
                LayoutParams(LayoutParams.MATCH_PARENT, btnHeightPx)
            } else {
                LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
            }
            addView(btn, btnLp.apply {
                topMargin = RetroTheme.dpInt(context, 3f)
            })
        }
    }

    private fun makeLedDot(initialColor: Int): View {
        return View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(initialColor)
                setStroke(RetroTheme.dpInt(context, 1f), RetroTheme.LED_GREEN_STROKE_OFF)
            }
        }
    }

    private fun formatTime(sec: Double): String {
        if (!sec.isFinite() || sec < 0.0) return "00:00"
        val total = sec.toInt()
        val m = total / 60
        val s = total % 60
        return String.format(Locale.US, "%02d:%02d", m, s)
    }
}
