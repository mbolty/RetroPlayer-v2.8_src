package com.klangwerk84.cardeck.ui

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.klangwerk84.cardeck.model.AnalogEffectsState
import com.klangwerk84.cardeck.model.DeckCatalog
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pantalla nativa de ECUALIZADOR GRÁFICO (7 bandas) & PROCESADO ANALÓGICO DE CINTA.
 *
 * Incluye:
 * - Presets clásicos de los años 80 (Flat Studio, Loudness '84, Synthwave, Rock Arena, etc.).
 * - 7 faders verticales mecanizados (60Hz a 15KHz) de -12 a +12 dB con botón "PLANO 0 dB".
 * - Controles discretos OFF / LOW / MEDIUM / HIGH con LEDs para Saturación, Hiss, Wow & Flutter
 *   y Amplitud Estéreo, además del conmutador de sonidos mecánicos de casete.
 * - Control de ILUMINACIÓN NOCTURNA ÁMBAR únicamente con deslizador (sin botones de preajustes).
 */
class EqualizerFxView(context: Context) : LinearLayout(context) {

    interface Callbacks {
        fun onBackToDeck()
        fun onChangeBand(bandIndex: Int, db: Float)
        fun onSelectPreset(presetId: String)
        fun onResetEq()
        fun onChangeEffects(next: AnalogEffectsState)
        fun onChangeNightBrightness(value: Float)
    }

    var callbacks: Callbacks? = null

    private val subtitleLabel: TextView
    private val presetButtons = LinkedHashMap<String, DeckKeyButton>()
    private val bandValueLabels = ArrayList<TextView>(7)
    private val bandSliders = ArrayList<RetroSliderView>(7)

    private data class FxRowUi(
        val key: String,
        val levelText: TextView,
        val levelButtons: List<Pair<Float, DeckKeyButton>>
    )

    private val fxRows = mutableListOf<FxRowUi>()
    private val mechanicalBtn: DeckKeyButton
    private val brightnessPctLabel: TextView
    private val brightnessSlider: RetroSliderView

    private var currentEffects = AnalogEffectsState()
    private var currentBrightness = 0.85f

    init {
        orientation = VERTICAL
        val pad = RetroTheme.dpInt(context, 12f)
        setPadding(pad, pad, pad, pad)

        // =====================================================================
        // CABECERA SUPERIOR: VOLVER AL DECK + TÍTULO + PLANO 0 dB
        // =====================================================================
        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val backBtn = DeckKeyButton(context).apply {
            icon = DeckIcon.BACK
            label = "VOLVER AL DECK"
            textSizeSp = 11.5f
            setOnClickListener { callbacks?.onBackToDeck() }
        }
        val titleCol = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(RetroTheme.dpInt(context, 10f), 0, RetroTheme.dpInt(context, 8f), 0)
        }
        val titleTv = TextView(context).apply {
            typeface = RetroTheme.FONT_DISPLAY
            textSize = 17f
            setTextColor(RetroTheme.SCREEN_TITLE_TEXT)
            text = "ECUALIZADOR GRÁFICO & FX ANALÓGICOS"
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        subtitleLabel = TextView(context).apply {
            typeface = RetroTheme.FONT_BODY
            textSize = 11.5f
            setTextColor(RetroTheme.SCREEN_SUBTITLE_TEXT)
            text = "FLAT STUDIO · Bypass lineal sin coloración"
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        titleCol.addView(titleTv)
        titleCol.addView(subtitleLabel)

        val resetBtn = DeckKeyButton(context).apply {
            icon = DeckIcon.RESET
            label = "PLANO 0 dB"
            textSizeSp = 11f
            setOnClickListener { callbacks?.onResetEq() }
        }

        headerRow.addView(backBtn, LayoutParams(RetroTheme.dpInt(context, 140f), RetroTheme.dpInt(context, 44f)))
        headerRow.addView(titleCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(resetBtn, LayoutParams(RetroTheme.dpInt(context, 114f), RetroTheme.dpInt(context, 42f)))

        addView(headerRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // =====================================================================
        // CUERPO PRINCIPAL EN 2 COLUMNAS (58% EQ / 42% FX ANALÓGICOS)
        // =====================================================================
        val bodyRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
        }

        // --- COLUMNA IZQUIERDA: PRESETS 80s + 7 BANDAS ---
        val eqCard = VfdGlassPanel(context, innerBlack = false).apply {
            val cPad = RetroTheme.dpInt(context, 10f)
            setPadding(cPad, cPad, cPad, cPad)
        }

        // Fila 1 y 2 de presets clásicos (envueltos limpiamente en dos filas equilibradas)
        val presetsGrid = LinearLayout(context).apply { orientation = VERTICAL }
        val row1 = LinearLayout(context).apply { orientation = HORIZONTAL }
        val row2 = LinearLayout(context).apply { orientation = HORIZONTAL }
        DeckCatalog.CLASSIC_80S_PRESETS.forEachIndexed { idx, preset ->
            val pBtn = DeckKeyButton(context).apply {
                label = preset.name
                textSizeSp = 10f
                setOnClickListener { callbacks?.onSelectPreset(preset.id) }
            }
            presetButtons[preset.id] = pBtn
            val targetRow = if (idx < 4) row1 else row2
            targetRow.addView(pBtn, LayoutParams(0, RetroTheme.dpInt(context, 36f), 1f).apply {
                marginEnd = RetroTheme.dpInt(context, 5f)
            })
        }
        presetsGrid.addView(row1)
        presetsGrid.addView(row2, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = RetroTheme.dpInt(context, 5f)
        })
        eqCard.addView(presetsGrid, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // Pozo negro con los 7 faders verticales
        val fadersWell = LinearLayout(context).apply {
            orientation = HORIZONTAL
            val wPad = RetroTheme.dpInt(context, 8f)
            setPadding(wPad, RetroTheme.dpInt(context, 10f), wPad, RetroTheme.dpInt(context, 10f))
            background = GradientDrawable().apply {
                setColor(RetroTheme.EQ_WELL_BG)
                setStroke(RetroTheme.dpInt(context, 1f), RetroTheme.EQ_WELL_BORDER)
                cornerRadius = RetroTheme.dp(context, 6f)
            }
        }

        DeckCatalog.EQ_FREQUENCIES.forEachIndexed { idx, spec ->
            val bandCol = LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            val valTv = TextView(context).apply {
                typeface = RetroTheme.FONT_MONO
                textSize = 11f
                gravity = Gravity.CENTER
                setTextColor(RetroTheme.AMBER_BRIGHT)
                text = "0"
            }
            val slider = RetroSliderView(context).apply {
                styleMode = RetroSliderView.StyleMode.EQ_VERTICAL
                minValue = -12f
                maxValue = 12f
                value = 0f
                onValueChanged = { rawVal, fromUser ->
                    val snapped = (rawVal * 2f).roundToInt() / 2f
                    valTv.text = formatDb(snapped)
                    if (fromUser) callbacks?.onChangeBand(idx, snapped)
                }
            }
            val freqTv = TextView(context).apply {
                typeface = RetroTheme.FONT_DISPLAY
                textSize = 11f
                gravity = Gravity.CENTER
                setTextColor(RetroTheme.EQ_FREQ_LABEL)
                text = spec.label
            }
            bandValueLabels.add(valTv)
            bandSliders.add(slider)

            bandCol.addView(valTv)
            bandCol.addView(slider, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = RetroTheme.dpInt(context, 4f)
                bottomMargin = RetroTheme.dpInt(context, 4f)
            })
            bandCol.addView(freqTv)
            fadersWell.addView(bandCol, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        }

        eqCard.addView(fadersWell, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = RetroTheme.dpInt(context, 8f)
        })

        // --- COLUMNA DERECHA: PROCESADO ANALÓGICO + SONIDOS MECÁNICOS + SLIDER BRILLO ---
        val fxCard = VfdGlassPanel(context, innerBlack = false).apply {
            val cPad = RetroTheme.dpInt(context, 10f)
            setPadding(cPad, cPad, cPad, cPad)
        }
        val fxScroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
        val fxInner = LinearLayout(context).apply { orientation = VERTICAL }

        val fxTitle = TextView(context).apply {
            typeface = RetroTheme.FONT_DISPLAY
            textSize = 12.5f
            letterSpacing = 0.08f
            setTextColor(RetroTheme.AMBER_BRIGHT)
            text = "PROCESADO ANALÓGICO DE CINTA"
        }
        fxInner.addView(fxTitle, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = RetroTheme.dpInt(context, 6f)
        })

        val fxDefs = listOf(
            "saturation" to "Saturación Magnética",
            "hiss" to "Ruido de Cinta (Hiss)",
            "flutter" to "Wow & Flutter",
            "stereoWide" to "Amplitud Estéreo"
        )
        val levels = listOf("OFF" to 0f, "LOW" to 0.25f, "MEDIUM" to 0.55f, "HIGH" to 0.90f)

        fxDefs.forEach { (key, title) ->
            val box = LinearLayout(context).apply {
                orientation = VERTICAL
                val bPad = RetroTheme.dpInt(context, 8f)
                setPadding(bPad, RetroTheme.dpInt(context, 6f), bPad, RetroTheme.dpInt(context, 6f))
                background = GradientDrawable().apply {
                    setColor(RetroTheme.FX_CARD_BG)
                    setStroke(RetroTheme.dpInt(context, 1f), RetroTheme.FX_CARD_BORDER)
                    cornerRadius = RetroTheme.dp(context, 5f)
                }
            }
            val topLine = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val nameTv = TextView(context).apply {
                typeface = RetroTheme.FONT_BODY
                textSize = 12f
                setTextColor(RetroTheme.FX_CARD_TEXT)
                text = title
            }
            val lvlTv = TextView(context).apply {
                typeface = RetroTheme.FONT_MONO
                textSize = 11f
                setTextColor(RetroTheme.AMBER_BRIGHT)
                text = "LOW"
            }
            topLine.addView(nameTv, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            topLine.addView(lvlTv)

            val btnsRow = LinearLayout(context).apply { orientation = HORIZONTAL }
            val createdBtns = mutableListOf<Pair<Float, DeckKeyButton>>()
            levels.forEachIndexed { i, (lvlLabel, lvlVal) ->
                val b = DeckKeyButton(context).apply {
                    label = lvlLabel
                    showLed = true
                    textSizeSp = 10f
                    setOnClickListener { updateSingleEffect(key, lvlVal) }
                }
                createdBtns.add(lvlVal to b)
                btnsRow.addView(b, LayoutParams(0, RetroTheme.dpInt(context, 34f), 1f).apply {
                    if (i < levels.lastIndex) marginEnd = RetroTheme.dpInt(context, 4f)
                })
            }
            fxRows.add(FxRowUi(key, lvlTv, createdBtns))

            box.addView(topLine)
            box.addView(btnsRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = RetroTheme.dpInt(context, 5f)
            })
            fxInner.addView(box, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = RetroTheme.dpInt(context, 6f)
            })
        }

        mechanicalBtn = DeckKeyButton(context).apply {
            label = "SONIDOS MECÁNICOS DE CASETE: ON"
            isActiveKey = true
            showLed = true
            ledColor = RetroTheme.LED_GREEN_ON
            textSizeSp = 11f
            setOnClickListener {
                val next = currentEffects.copy(mechanicalSounds = !currentEffects.mechanicalSounds)
                callbacks?.onChangeEffects(next)
            }
        }
        fxInner.addView(mechanicalBtn, LayoutParams(LayoutParams.MATCH_PARENT, RetroTheme.dpInt(context, 42f)).apply {
            bottomMargin = RetroTheme.dpInt(context, 6f)
        })

        // Bloque de Iluminación Nocturna Ámbar (SOLO deslizador, sin botones de preajustes)
        val dimBox = LinearLayout(context).apply {
            orientation = VERTICAL
            val bPad = RetroTheme.dpInt(context, 8f)
            setPadding(bPad, bPad, bPad, bPad)
            background = GradientDrawable().apply {
                setColor(RetroTheme.FX_CARD_BG)
                setStroke(RetroTheme.dpInt(context, 1f), RetroTheme.DIM_CARD_BORDER)
                cornerRadius = RetroTheme.dp(context, 5f)
            }
        }
        val dimHeader = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val dimLabel = TextView(context).apply {
            typeface = RetroTheme.FONT_DISPLAY
            textSize = 11.5f
            letterSpacing = 0.08f
            setTextColor(RetroTheme.DIM_TITLE_TEXT)
            text = "ILUMINACIÓN NOCTURNA ÁMBAR"
        }
        brightnessPctLabel = TextView(context).apply {
            typeface = RetroTheme.FONT_MONO
            textSize = 11.5f
            setTextColor(RetroTheme.AMBER_BRIGHT)
            text = "85%"
        }
        dimHeader.addView(dimLabel, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        dimHeader.addView(brightnessPctLabel)

        brightnessSlider = RetroSliderView(context).apply {
            styleMode = RetroSliderView.StyleMode.COMPACT
            minValue = 0.18f
            maxValue = 1.0f
            value = 0.85f
            onValueChanged = { v, fromUser ->
                brightnessPctLabel.text = "${(v * 100f).roundToInt()}%"
                if (fromUser) callbacks?.onChangeNightBrightness(v)
            }
        }

        dimBox.addView(dimHeader)
        dimBox.addView(brightnessSlider, LayoutParams(LayoutParams.MATCH_PARENT, RetroTheme.dpInt(context, 30f)).apply {
            topMargin = RetroTheme.dpInt(context, 4f)
        })
        fxInner.addView(dimBox, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        fxScroll.addView(fxInner)
        fxCard.addView(fxScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        bodyRow.addView(eqCard, LayoutParams(0, LayoutParams.MATCH_PARENT, 1.35f).apply {
            marginEnd = RetroTheme.dpInt(context, 10f)
        })
        bodyRow.addView(fxCard, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))

        addView(bodyRow, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = RetroTheme.dpInt(context, 8f)
        })
    }

    // -------------------------------------------------------------------------
    // Actualización de estado desde MainActivity
    // -------------------------------------------------------------------------

    fun bindState(
        eqBands: FloatArray,
        activePresetId: String,
        effects: AnalogEffectsState,
        nightBrightness: Float
    ) {
        currentEffects = effects
        currentBrightness = nightBrightness

        val activePreset = DeckCatalog.CLASSIC_80S_PRESETS.firstOrNull { it.id == activePresetId }
        subtitleLabel.text = if (activePreset != null) {
            "${activePreset.name} · ${activePreset.subtitle}"
        } else {
            "Curva personalizada de usuario"
        }

        presetButtons.forEach { (id, btn) ->
            btn.isActiveKey = id == activePresetId
        }

        for (i in 0 until minOf(7, eqBands.size)) {
            val db = eqBands[i]
            bandSliders[i].value = db
            bandSliders[i].nightBrightness = nightBrightness
            bandValueLabels[i].text = formatDb(db)
            bandValueLabels[i].setTextColor(RetroTheme.amberWithBrightness(nightBrightness))
        }

        fxRows.forEach { row ->
            val currentVal = when (row.key) {
                "saturation" -> effects.saturation
                "hiss" -> effects.hiss
                "flutter" -> effects.flutter
                else -> effects.stereoWide
            }
            val activeLevel = when {
                currentVal < 0.08f -> "OFF"
                currentVal < 0.40f -> "LOW"
                currentVal < 0.72f -> "MEDIUM"
                else -> "HIGH"
            }
            row.levelText.text = activeLevel
            row.levelText.setTextColor(RetroTheme.amberWithBrightness(nightBrightness))
            row.levelButtons.forEach { (_, btn) ->
                val selected = btn.label == activeLevel
                val isOn = btn.label != "OFF"
                btn.isActiveKey = selected && isOn
                btn.ledGlow = selected
                btn.ledColor = when {
                    selected && isOn -> RetroTheme.LED_GREEN_ON
                    selected && !isOn -> RetroTheme.LED_RED_ON
                    else -> RetroTheme.LED_NEUTRAL_OFF
                }
            }
        }

        mechanicalBtn.label = "SONIDOS MECÁNICOS DE CASETE: ${if (effects.mechanicalSounds) "ON" else "OFF"}"
        mechanicalBtn.isActiveKey = effects.mechanicalSounds
        mechanicalBtn.ledGlow = effects.mechanicalSounds
        mechanicalBtn.ledColor = if (effects.mechanicalSounds) RetroTheme.LED_GREEN_ON else RetroTheme.LED_RED_OFF

        brightnessSlider.value = nightBrightness
        brightnessSlider.nightBrightness = nightBrightness
        brightnessPctLabel.text = "${(nightBrightness * 100f).roundToInt()}%"
        brightnessPctLabel.setTextColor(RetroTheme.amberWithBrightness(nightBrightness))
    }

    private fun updateSingleEffect(key: String, value: Float) {
        val next = when (key) {
            "saturation" -> currentEffects.copy(saturation = value)
            "hiss" -> currentEffects.copy(hiss = value)
            "flutter" -> currentEffects.copy(flutter = value)
            else -> currentEffects.copy(stereoWide = value)
        }
        callbacks?.onChangeEffects(next)
    }

    private fun formatDb(db: Float): String {
        val rounded = if (abs(db - db.roundToInt()) < 0.05f) {
            db.roundToInt().toString()
        } else {
            String.format(Locale.US, "%.1f", db)
        }
        return if (db > 0.05f) "+$rounded" else rounded
    }
}
