package com.subtitleedit.player

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.ScaleDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import com.subtitleedit.R
import com.subtitleedit.translation.TranslationEngine
import com.subtitleedit.translation.PageTranslationLanguage
import com.subtitleedit.util.SettingsManager
import com.subtitleedit.util.AsrLanguageCatalog
import com.subtitleedit.util.realtime.RealtimeTranscript

internal enum class RealtimeSubtitleSettingsPage(val title: Int) {
    APPEARANCE(R.string.realtime_subtitle_preferences),
    LANGUAGE(R.string.realtime_subtitle_language_settings),
    SAVE(R.string.realtime_subtitle_save_title),
}

internal fun Context.realtimeDialogWidth(screenWidth: Int) =
    (screenWidth - captionPixels(32)).coerceIn(1, captionPixels(480))

internal fun realtimeSubtitleDialog(
    context: Context,
    page: RealtimeSubtitleSettingsPage,
    options: RealtimeSubtitleOptions,
    screenWidth: Int,
    windowType: Int,
    saveError: String? = null,
    onDiscard: () -> Unit = {},
    onConfirm: (RealtimeSubtitleOptions) -> Unit,
): Dialog {
    val dialog = Dialog(context, android.R.style.Theme_Material_Light_Dialog_NoActionBar)
    val saving = page == RealtimeSubtitleSettingsPage.SAVE
    val sheet = RealtimeSubtitleSettingsSheet(dialog.context, page, options, onCancel = {
        dialog.dismiss()
        if (saving) onDiscard()
    }, saveError = saveError) {
        dialog.dismiss()
        onConfirm(it)
    }
    dialog.setContentView(sheet)
    dialog.setCancelable(!saving)
    dialog.setCanceledOnTouchOutside(!saving)
    dialog.window?.apply {
        setType(windowType)
        if (saving) {
            @Suppress("DEPRECATION") // Keep the actions above the keyboard in this platform dialog.
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        attributes = attributes.apply { y = context.captionPixels(16) }
        setDimAmount(0.22f)
        setLayout(context.realtimeDialogWidth(screenWidth), WRAP_CONTENT)
        setTitle(context.getString(page.title))
        if (Build.VERSION.SDK_INT >= 29) decorView.isForceDarkAllowed = false
    }
    return dialog
}

/** Only the sheet owns the draft. Cancel, back and outside taps never modify the session. */
internal class RealtimeSubtitleSettingsSheet(
    context: Context,
    page: RealtimeSubtitleSettingsPage,
    options: RealtimeSubtitleOptions,
    onCancel: () -> Unit,
    saveError: String? = null,
    onConfirm: (RealtimeSubtitleOptions) -> Unit,
) : LinearLayout(context) {
    private var draft = options
    private var fileNameInput: EditText? = null

    init {
        orientation = VERTICAL
        background = context.realtimeBackground(0xFFF0F1F3.toInt(), 22)
        val body = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(16), dp(22), dp(16), 0)
            addView(label(page.title, 18).apply {
                gravity = Gravity.CENTER
                typeface = Typeface.DEFAULT_BOLD
            }, LayoutParams(MATCH_PARENT, dp(32)))
        }
        when (page) {
            RealtimeSubtitleSettingsPage.APPEARANCE -> addAppearance(body)
            RealtimeSubtitleSettingsPage.LANGUAGE -> addLanguages(body)
            RealtimeSubtitleSettingsPage.SAVE -> addSaveOptions(body, saveError)
        }
        addView(ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(body, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        val saving = page == RealtimeSubtitleSettingsPage.SAVE
        val negative = if (saving) R.string.realtime_subtitle_discard else R.string.cancel
        val positive = when {
            !saving -> R.string.realtime_subtitle_ok
            saveError != null -> R.string.realtime_subtitle_retry
            else -> R.string.realtime_subtitle_save
        }
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(action(negative, onCancel), LayoutParams(0, MATCH_PARENT, 1f))
            addView(divider(), LayoutParams(1, dp(20)))
            addView(action(positive) {
                fileNameInput?.let { input ->
                    val name = input.text.toString().trim()
                    val error = RealtimeTranscript.fileNameError(name)
                    if (error != null) {
                        input.requestFocus()
                        input.error = error
                        return@action
                    }
                    draft = draft.copy(saveFileName = name)
                }
                onConfirm(draft)
            }, LayoutParams(0, MATCH_PARENT, 1f))
        }, LayoutParams(MATCH_PARENT, dp(66)))
    }

    private fun toggle(title: Int, checked: Boolean, onChange: (Boolean) -> Unit) = Switch(context).apply {
        contentDescription = context.getString(title)
        isChecked = checked
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        showText = false
        switchMinWidth = dp(48)
        trackDrawable = context.realtimeBackground(Color.WHITE, 12).apply { setSize(dp(48), dp(24)) }
        trackTintList = ColorStateList(states, intArrayOf(BLUE, TRACK))
        thumbDrawable = LayerDrawable(arrayOf(context.realtimeBackground(Color.WHITE, 10).apply {
            setSize(dp(18), dp(18))
        })).apply { setLayerInset(0, dp(3), dp(3), dp(3), dp(3)) }
        thumbTintList = ColorStateList.valueOf(Color.WHITE)
        splitTrack = false
        setOnCheckedChangeListener { _, value -> onChange(value) }
    }

    private fun addSaveOptions(body: LinearLayout, error: String?) {
        body.addView(label(R.string.realtime_subtitle_save_location, 14).apply {
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(8), dp(4), 0)
            setTextColor(0xFF595D64.toInt())
        })
        val input = EditText(context).apply {
            id = View.generateViewId()
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
            textSize = 16f
            setTextColor(INK)
            setText(draft.saveFileName)
            setSelectAllOnFocus(true)
            setHint(R.string.file_name)
        }
        fileNameInput = input
        body.addView(card().apply {
            setPadding(dp(16), dp(14), dp(16), dp(6))
            addView(label(R.string.file_name, 16).apply { labelFor = input.id })
            addView(input, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, cardParams())
        fun addSwitch(title: Int, hint: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
            val control = toggle(title, checked, onChange)
            body.addView(card().apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(14), dp(12), dp(14))
                addView(LinearLayout(context).apply {
                    orientation = VERTICAL
                    addView(label(title, 16))
                    addView(label(hint, 13).apply {
                        setTextColor(0xFF62666D.toInt())
                        setPadding(0, dp(4), dp(8), 0)
                    })
                }, LayoutParams(0, WRAP_CONTENT, 1f))
                addView(control)
                setOnClickListener { control.toggle() }
            }, cardParams())
        }
        addSwitch(R.string.realtime_subtitle_save_times, R.string.realtime_subtitle_save_times_hint, draft.includeTimes) {
            draft = draft.copy(includeTimes = it)
        }
        draft.includeTranslations?.let { checked ->
            addSwitch(R.string.realtime_subtitle_save_translation, R.string.realtime_subtitle_save_translation_hint, checked) {
                draft = draft.copy(includeTranslations = it)
            }
        }
        if (error != null) {
            body.addView(label(R.string.realtime_subtitle_save_failed, 13).apply {
                text = context.getString(R.string.realtime_subtitle_save_failed, error)
                setTextColor(0xFFAE2821.toInt())
                setPadding(dp(4), dp(12), dp(4), 0)
            })
        }
    }

    private fun addAppearance(body: LinearLayout) {
        val preview = label(R.string.realtime_subtitle_preview, draft.fontSize).apply {
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(2), dp(6), dp(2))
        }
        fun refresh() {
            preview.textSize = draft.fontSize.toFloat()
            preview.background = context.realtimeBackground(draft.backgroundColor, 7)
        }
        refresh()
        body.addView(FrameLayout(context).apply {
            background = context.realtimeBackground(Color.WHITE, 14)
            clipToOutline = true
            addView(ImageView(context).apply {
                setImageResource(R.drawable.realtime_subtitle_landscape)
                scaleType = ImageView.ScaleType.CENTER_CROP
            }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(preview, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        }, LayoutParams(MATCH_PARENT, dp(116)).apply { topMargin = dp(22) })

        val sizes = RealtimeSubtitleOptions.fontSizes
        body.addView(card().apply {
            addView(slider(
                title = R.string.realtime_subtitle_font_size,
                max = sizes.lastIndex,
                initial = sizes.indexOf(draft.fontSize),
                default = sizes.indexOf(RealtimeSubtitleOptions.DEFAULT_FONT_SIZE),
                valueText = { "${sizes[it]} sp" },
            ) {
                draft = draft.copy(fontSize = sizes[it])
                refresh()
            })
            addView(divider(), LayoutParams(MATCH_PARENT, 1))
            addView(slider(
                title = R.string.realtime_subtitle_opacity,
                max = 100,
                initial = draft.opacity,
                default = RealtimeSubtitleOptions.DEFAULT_OPACITY,
                valueText = { "$it%" },
            ) {
                draft = draft.copy(opacity = it)
                refresh()
            })
        }, cardParams())
    }

    private fun slider(
        title: Int,
        max: Int,
        initial: Int,
        default: Int,
        valueText: (Int) -> String,
        onChange: (Int) -> Unit,
    ): View {
        val readout = label(R.string.realtime_subtitle_default, 13).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        fun updateValue(value: Int) {
            readout.text = if (value == default) context.getString(R.string.realtime_subtitle_default) else valueText(value)
        }
        updateValue(initial)
        val bar = SeekBar(context).apply {
            contentDescription = context.getString(title)
            this.max = max
            progress = initial
            progressDrawable = LayerDrawable(arrayOf(
                context.realtimeBackground(TRACK, 2),
                ScaleDrawable(context.realtimeBackground(BLUE, 2), Gravity.START, 1f, -1f),
            )).apply {
                setId(0, android.R.id.background)
                setId(1, android.R.id.progress)
                for (layer in 0..1) {
                    setLayerGravity(layer, Gravity.CENTER_VERTICAL or Gravity.FILL_HORIZONTAL)
                    setLayerHeight(layer, dp(4))
                }
            }
            thumb = context.realtimeBackground(BLUE, 8).apply { setSize(dp(16), dp(16)) }
            thumbOffset = dp(8)
            splitTrack = false
            if (max == RealtimeSubtitleOptions.fontSizes.lastIndex) {
                tickMark = context.realtimeBackground(TRACK, 4).apply { setSize(dp(8), dp(8)) }
            }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    updateValue(progress)
                    onChange(progress)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
            })
        }
        return LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(0, dp(9), 0, dp(4))
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(label(title, 16), LayoutParams(0, WRAP_CONTENT, 1f))
                addView(readout)
            }, LayoutParams(MATCH_PARENT, dp(26)))
            addView(bar, LayoutParams(MATCH_PARENT, dp(40)))
        }
    }

    private fun addLanguages(body: LinearLayout) {
        val initialTranslation = draft.translation
        val section = LinearLayout(context).apply { orientation = VERTICAL }
        body.addView(section, LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        fun row(title: Int, value: String, open: () -> Unit) = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(12))
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                addView(label(title, 16))
                addView(label(title, 14).apply {
                    text = value
                    setTextColor(BLUE)
                    setPadding(0, dp(4), 0, 0)
                })
            }, LayoutParams(0, WRAP_CONTENT, 1f))
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_arrow_right)
                imageTintList = ColorStateList.valueOf(0xFFB6B7BA.toInt())
            }, LayoutParams(dp(20), dp(20)))
            isFocusable = true
            setOnClickListener { open() }
        }

        fun showSummary() {
            section.removeAllViews()
            val translation = draft.translation
            val source = R.string.realtime_subtitle_language_source
            val target = R.string.realtime_subtitle_translate
            val off = context.getString(R.string.realtime_subtitle_translation_off)
            val value = if (translation.enabled) context.realtimeLanguageName(translation.target) else off
            section.addView(card().apply {
                addView(row(source, draft.language.label) {
                    choose(section, source, AsrLanguageCatalog.senseVoiceOptions, draft.language, { it.label }) {
                        draft = draft.copy(language = it)
                        showSummary()
                    }
                })
                addView(divider(), LayoutParams(MATCH_PARENT, 1))
                val engine = R.string.page_translation_engine
                val defaults = SettingsManager.getInstance(context).getPageTranslationOptions()
                fun engineName(choice: TranslationEngine?) = choice?.let { context.getString(it.label) }
                    ?: context.getString(R.string.realtime_subtitle_follow_engine, context.getString(defaults.engine.label))
                val selection = translation.engine.takeUnless { translation.followDefault }
                addView(row(engine, engineName(selection)) {
                    choose(section, engine, listOf(null) + realtimeEngines, selection, ::engineName) {
                        draft = draft.copy(translation = translation.withEngine(it, defaults))
                        showSummary()
                    }
                })
                addView(divider(), LayoutParams(MATCH_PARENT, 1))
                addView(row(target, value) {
                    val targets = translation.engine.languages.sortedBy(context::realtimeLanguageName)
                    choose<PageTranslationLanguage?>(
                        section, target, listOf(null) + targets, translation.target.takeIf { translation.enabled },
                        { it?.let(context::realtimeLanguageName) ?: off },
                    ) {
                        draft = draft.copy(translation = draft.translation.copy(
                            enabled = it != null, target = it ?: translation.target,
                        ))
                        showSummary()
                    }
                })
            }, cardParams())
            if (translation.enabled) {
                val title = R.string.realtime_subtitle_bilingual
                val bilingual = toggle(title, translation.bilingual) {
                    draft = draft.copy(translation = draft.translation.copy(bilingual = it))
                }
                section.addView(card().apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), dp(14), dp(12), dp(14))
                    addView(label(title, 16), LayoutParams(0, WRAP_CONTENT, 1f))
                    addView(bilingual)
                    setOnClickListener { bilingual.toggle() }
                }, cardParams())
                if (!initialTranslation.enabled || translation.engine != initialTranslation.engine) {
                    section.addView(label(translation.notice, 13).apply {
                        setPadding(dp(4), dp(10), dp(4), 0)
                        setTextColor(0xFF595D64.toInt())
                    })
                }
            }
        }
        showSummary()
    }

    private fun <T> choose(
        section: LinearLayout,
        title: Int,
        choices: List<T>,
        current: T,
        name: (T) -> String,
        select: (T) -> Unit,
    ) {
        section.removeAllViews()
        section.addView(card().apply {
            addView(label(title, 16).apply {
                gravity = Gravity.CENTER_VERTICAL
                typeface = Typeface.DEFAULT_BOLD
            }, LayoutParams(MATCH_PARENT, dp(48)))
            addView(divider(), LayoutParams(MATCH_PARENT, 1))
            addView(RadioGroup(context).apply {
                orientation = VERTICAL
                choices.forEach { choice ->
                    addView(RadioButton(context).apply {
                        id = View.generateViewId()
                        text = name(choice)
                        textSize = 15f
                        setPaddingRelative(dp(10), 0, 0, 0)
                        buttonTintList = ColorStateList(
                            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                            intArrayOf(BLUE, 0xFF94969B.toInt()),
                        )
                        isChecked = choice == current
                        setTextColor(if (isChecked) BLUE else INK)
                        setOnClickListener { select(choice) }
                    }, RadioGroup.LayoutParams(MATCH_PARENT, dp(46)))
                }
            })
        }, cardParams())
    }

    private fun card() = LinearLayout(context).apply {
        orientation = VERTICAL
        background = context.realtimeBackground(Color.WHITE, 16)
        setPadding(dp(16), 0, dp(16), 0)
    }

    private fun cardParams() = LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(16) }

    private fun divider() = View(context).apply { setBackgroundColor(TRACK) }

    private fun action(title: Int, onClick: () -> Unit) = label(title, 16).apply {
        setTextColor(BLUE)
        gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = RippleDrawable(ColorStateList.valueOf(0x18006BFF), null, context.realtimeBackground(Color.WHITE, 20))
        setOnClickListener { onClick() }
        isFocusable = true
    }

    private fun label(title: Int, size: Int) = TextView(context).apply {
        setText(title)
        setTextColor(INK)
        textSize = size.toFloat()
        includeFontPadding = false
    }

    private fun dp(value: Int) = context.captionPixels(value)

    private companion object {
        const val INK = 0xFF191A1C.toInt()
        const val BLUE = 0xFF0069ED.toInt()
        const val TRACK = 0xFFD7D7D9.toInt()
    }
}
