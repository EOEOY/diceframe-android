package com.diceframe.app

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.widget.AppCompatTextView

/**
 * DiceFrame native dialogs and a grouped control center that follow the WebView theme.
 *
 * Replaces stock Android AlertDialogs across MainActivity and NativeFileExporter:
 * - showControlCenter : bottom sheet with grouped sections (rows + 2-column tiles + footer rows)
 * - showActionSheet   : bottom sheet list menu
 * - showFormSheet     : styled bottom sheet form with rounded gold-focus inputs & checkboxes
 * - showConfirm       : card dialog for info / error / confirm / 3-way conflict
 * - showProgress      : loading & download progress card
 * - showTextViewer    : scrollable selectable text / log viewer with optional copy action
 *
 * Every sheet renders with the current page palette (light or dark) reported by webview-theme.js
 * through [setPageTheme]. Every sheet also exposes a back control in its header; when a child
 * sheet is opened on top of the control center, dismissing it returns to the control center.
 */
object DfSheetDialog {

    data class ActionItem(
        val title: String,
        val subtitle: String = "",
        val badge: String = "",
        val accent: Boolean = false,
        val danger: Boolean = false,
        val closePanelOnClick: Boolean = false,
        val onClick: () -> Unit,
    )

    data class FormField(
        val key: String,
        val label: String,
        val hint: String = "",
        val initialValue: String = "",
        val isPassword: Boolean = false,
        val isCheckbox: Boolean = false,
        val initialChecked: Boolean = false,
    )

    class ProgressHandle(
        private val dialog: Dialog,
        private val messageView: TextView,
        private val progressBar: ProgressBar,
    ) {
        fun updateMessage(text: String) {
            messageView.text = text
        }

        fun setPercent(percent: Int) {
            progressBar.isIndeterminate = false
            progressBar.max = 100
            progressBar.progress = percent.coerceIn(0, 100)
        }

        fun dismiss() {
            runCatching { dialog.dismiss() }
        }
    }

    private data class SheetColors(
        val surface: String,
        val card: String,
        val accentCard: String,
        val inputBg: String,
        val border: String,
        val tileAccentBorder: String,
        val rowAccentBorder: String,
        val accentText: String,
        val accentBadge: String,
        val primaryText: String,
        val secondaryText: String,
        val hintText: String,
        val dangerText: String,
        val dangerBadge: String,
        val primaryButtonBg: String,
        val primaryButtonText: String,
        val handle: String,
        val closeButton: String,
    )

    private val darkSheetColors = SheetColors(
        surface = "#181410",
        card = "#221C16",
        accentCard = "#2C2315",
        inputBg = "#120F0C",
        border = "#3B3126",
        tileAccentBorder = "#99D8AD52",
        rowAccentBorder = "#66D8AD52",
        accentText = "#D8AD52",
        accentBadge = "#2ED8AD52",
        primaryText = "#F3ECE1",
        secondaryText = "#A69B8A",
        hintText = "#6E6457",
        dangerText = "#F87171",
        dangerBadge = "#2BF87171",
        primaryButtonBg = "#D8AD52",
        primaryButtonText = "#17120B",
        handle = "#4A4034",
        closeButton = "#1F1A14",
    )

    private val lightSheetColors = SheetColors(
        surface = "#FFF9EE",
        card = "#FFFCF5",
        accentCard = "#F4E6CF",
        inputBg = "#FFFDF8",
        border = "#DED1BD",
        tileAccentBorder = "#B29467",
        rowAccentBorder = "#C0A579",
        accentText = "#694211",
        accentBadge = "#EAD4AE",
        primaryText = "#282018",
        secondaryText = "#635340",
        hintText = "#9A8870",
        dangerText = "#9B2929",
        dangerBadge = "#F8DEDA",
        primaryButtonBg = "#694211",
        primaryButtonText = "#FFF9EE",
        handle = "#A08D72",
        closeButton = "#F1E8D8",
    )

    @Volatile
    private var pageIsLight = false

    /** Keeps every subsequent native sheet / dialog in sync with the current WebView page theme. */
    fun setPageTheme(isLight: Boolean) {
        pageIsLight = isLight
    }

    private fun currentColors(): SheetColors = if (pageIsLight) lightSheetColors else darkSheetColors

    data class TileItem(
        val title: String,
        val subtitle: () -> String = { "" },
        val badge: String = "",
        val accent: Boolean = false,
        val closePanelOnClick: Boolean = false,
        val onClick: () -> Unit,
    )

    data class ControlSection(
        val title: String,
        val rows: List<ActionItem> = emptyList(),
        val tiles: List<TileItem> = emptyList(),
        val footerRows: List<ActionItem> = emptyList(),
    )

    // ---- 0. Grouped Control Center Sheet ----

    fun showControlCenter(
        activity: Activity,
        title: String,
        subtitle: String,
        sections: List<ControlSection>,
        isLight: Boolean = pageIsLight,
    ): Dialog {
        setPageTheme(isLight)
        val colors = currentColors()
        val dialog = createSheetDialog(activity)
        val root = createSheetRoot(activity, title, subtitle, colors) { dialog.dismiss() }

        val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        for ((index, section) in sections.withIndex()) {
            body.addView(buildSectionHeader(activity, section.title, colors, topGap = index > 0))
            for (row in section.rows) {
                body.addView(buildRowCard(activity, row, colors) {
                    if (row.closePanelOnClick) dialog.dismiss()
                    row.onClick()
                })
            }
            if (section.tiles.isNotEmpty()) {
                body.addView(buildTileGrid(activity, section.tiles, colors) { tile ->
                    if (tile.closePanelOnClick) dialog.dismiss()
                    tile.onClick()
                })
            }
            for (row in section.footerRows) {
                body.addView(buildRowCard(activity, row, colors) {
                    if (row.closePanelOnClick) dialog.dismiss()
                    row.onClick()
                })
            }
        }

        val scroll = ScrollView(activity).apply {
            addView(body)
            isVerticalScrollBarEnabled = false
        }
        root.addView(scroll)

        root.addView(buildSecondaryButton(activity, HostStrings.t("close"), colors) {
            dialog.dismiss()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(activity, 4) }
        })

        dialog.setContentView(root)
        styleSheetWindow(dialog)
        dialog.show()
        return dialog
    }

    private fun buildSectionHeader(activity: Activity, title: String, colors: SheetColors, topGap: Boolean): View {
        return TextView(activity).apply {
            text = title
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(colors.secondaryText))
            setPadding(dp(activity, 4), dp(activity, if (topGap) 20 else 4), dp(activity, 4), dp(activity, 8))
        }
    }

    private fun buildTileGrid(
        activity: Activity,
        tiles: List<TileItem>,
        colors: SheetColors,
        onTap: (TileItem) -> Unit,
    ): View {
        val gridWrap = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        var i = 0
        while (i < tiles.size) {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(activity, 8) }
            }
            val left = tiles[i]
            row.addView(buildTileCard(activity, left, colors) { onTap(left) }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (i + 1 < tiles.size) marginEnd = dp(activity, 8)
                }
            })
            if (i + 1 < tiles.size) {
                val right = tiles[i + 1]
                row.addView(buildTileCard(activity, right, colors) { onTap(right) }.apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                })
            }
            gridWrap.addView(row)
            i += 2
        }
        return gridWrap
    }

    private fun buildTileCard(activity: Activity, tile: TileItem, colors: SheetColors, onTap: () -> Unit): View {
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor(if (tile.accent) colors.accentCard else colors.card))
                cornerRadius = dp(activity, 13).toFloat()
                setStroke(
                    dp(activity, 1),
                    Color.parseColor(if (tile.accent) colors.tileAccentBorder else colors.border),
                )
            }
            setPadding(dp(activity, 12), dp(activity, 11), dp(activity, 12), dp(activity, 11))
            isClickable = true
            isFocusable = true
            setOnClickListener { onTap() }

            val topLine = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            topLine.addView(TextView(activity).apply {
                text = tile.title
                textSize = 13.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(if (tile.accent) colors.accentText else colors.primaryText))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            if (tile.badge.isNotBlank()) {
                topLine.addView(TextView(activity).apply {
                    text = tile.badge
                    textSize = 10f
                    setTextColor(Color.parseColor(colors.accentText))
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor(colors.accentBadge))
                        cornerRadius = dp(activity, 6).toFloat()
                    }
                    setPadding(dp(activity, 6), dp(activity, 2), dp(activity, 6), dp(activity, 2))
                })
            }
            addView(topLine)

            addView(TileSubtitleView(activity, tile.subtitle).apply {
                textSize = 11f
                setTextColor(Color.parseColor(colors.secondaryText))
                setPadding(0, dp(activity, 4), 0, 0)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
        }
    }

    private class TileSubtitleView(
        context: Context,
        private val readSubtitle: () -> String,
    ) : AppCompatTextView(context) {
        init {
            refreshSubtitle()
        }

        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            if (hasWindowFocus) refreshSubtitle()
        }

        private fun refreshSubtitle() {
            val subtitle = readSubtitle()
            text = subtitle
            visibility = if (subtitle.isBlank()) View.GONE else View.VISIBLE
        }
    }

    // ---- 1. Action Sheet ----

    fun showActionSheet(
        activity: Activity,
        title: String,
        subtitle: String = "",
        items: List<ActionItem>,
        footerActionText: String = HostStrings.t("close"),
        dismissOnItemClick: Boolean = true,
        onFooterAction: (() -> Unit)? = null,
    ): Dialog {
        val colors = currentColors()
        val dialog = createSheetDialog(activity)
        val root = createSheetRoot(activity, title, subtitle, colors) { dialog.dismiss() }

        val listLayout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        for (item in items) {
            listLayout.addView(buildRowCard(activity, item, colors) {
                if (dismissOnItemClick) dialog.dismiss()
                item.onClick()
            })
        }

        val maxListHeight = (activity.resources.displayMetrics.heightPixels * 0.56f).toInt()
        val scroll = ScrollView(activity).apply {
            addView(listLayout)
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                if (items.size > 6) maxListHeight else ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        root.addView(scroll)

        root.addView(buildSecondaryButton(activity, footerActionText, colors) {
            dialog.dismiss()
            onFooterAction?.invoke()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(activity, 8)
            }
        })

        dialog.setContentView(root)
        styleSheetWindow(dialog)
        dialog.show()
        return dialog
    }

    // ---- 2. Styled Bottom Sheet Form ----

    fun showFormSheet(
        activity: Activity,
        title: String,
        subtitle: String = "",
        fields: List<FormField>,
        submitText: String = HostStrings.t("save"),
        cancelText: String = HostStrings.t("cancel"),
        onSubmit: (values: Map<String, String>, checks: Map<String, Boolean>) -> Unit,
    ): Dialog {
        val colors = currentColors()
        val dialog = createSheetDialog(activity)
        val root = createSheetRoot(activity, title, subtitle, colors) { dialog.dismiss() }

        val inputs = mutableMapOf<String, EditText>()
        val checkboxes = mutableMapOf<String, CheckBox>()

        val formCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }

        for (field in fields) {
            if (field.isCheckbox) {
                val cb = CheckBox(activity).apply {
                    text = field.label
                    isChecked = field.initialChecked
                    textSize = 13.5f
                    setTextColor(Color.parseColor(colors.primaryText))
                    buttonTintList = ColorStateList.valueOf(Color.parseColor(colors.accentText))
                    setPadding(dp(activity, 6), dp(activity, 8), dp(activity, 4), dp(activity, 8))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        topMargin = dp(activity, 4)
                        bottomMargin = dp(activity, 6)
                    }
                }
                checkboxes[field.key] = cb
                formCol.addView(cb)
            } else {
                val labelView = TextView(activity).apply {
                    text = field.label
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.parseColor(colors.secondaryText))
                    setPadding(dp(activity, 2), dp(activity, 4), dp(activity, 2), dp(activity, 5))
                }
                formCol.addView(labelView)

                val edit = EditText(activity).apply {
                    hint = field.hint
                    setText(field.initialValue)
                    setSingleLine(true)
                    textSize = 14f
                    setTextColor(Color.parseColor(colors.primaryText))
                    setHintTextColor(Color.parseColor(colors.hintText))
                    if (field.isPassword) {
                        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    } else {
                        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    }
                    background = buildInputBackground(activity, colors)
                    setPadding(dp(activity, 14), dp(activity, 11), dp(activity, 14), dp(activity, 11))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        bottomMargin = dp(activity, 10)
                    }
                }
                inputs[field.key] = edit
                formCol.addView(edit)
            }
        }

        val maxFormHeight = (activity.resources.displayMetrics.heightPixels * 0.52f).toInt()
        val scroll = ScrollView(activity).apply {
            addView(formCol)
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                if (fields.size > 4) maxFormHeight else ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        root.addView(scroll)

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(activity, 12)
            }
        }
        btnRow.addView(buildSecondaryButton(activity, cancelText, colors) {
            dialog.dismiss()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(activity, 8)
            }
        })
        btnRow.addView(buildPrimaryButton(activity, submitText, danger = false, colors) {
            val valMap = inputs.mapValues { it.value.text?.toString().orEmpty() }
            val chkMap = checkboxes.mapValues { it.value.isChecked }
            dialog.dismiss()
            onSubmit(valMap, chkMap)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f)
        })
        root.addView(btnRow)

        dialog.setContentView(root)
        styleSheetWindow(dialog, resizeForIme = true)
        dialog.show()
        return dialog
    }

    // ---- 3. Themed Card Confirm / Alert / 3-Way Conflict Dialog ----

    fun showConfirm(
        activity: Activity,
        title: String,
        message: String,
        positiveText: String = HostStrings.t("ok"),
        onPositive: (() -> Unit)? = null,
        negativeText: String? = null,
        onNegative: (() -> Unit)? = null,
        neutralText: String? = null,
        onNeutral: (() -> Unit)? = null,
        danger: Boolean = false,
    ): Dialog {
        val colors = currentColors()
        val dialog = createCardDialog(activity)
        val root = createCardRoot(activity, colors)

        val titleTv = TextView(activity).apply {
            text = title
            textSize = 16.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(if (danger) colors.dangerText else colors.accentText))
            setPadding(0, 0, 0, dp(activity, 8))
        }
        root.addView(titleTv)

        val msgTv = TextView(activity).apply {
            text = message
            textSize = 13.5f
            setLineSpacing(dp(activity, 3).toFloat(), 1f)
            setTextColor(Color.parseColor(colors.primaryText))
        }
        val msgScroll = ScrollView(activity).apply {
            addView(msgTv)
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(activity, 16)
            }
        }
        root.addView(msgScroll)

        if (!neutralText.isNullOrBlank()) {
            // Stacked full-width buttons for 3-way choices (e.g., sync conflict resolution)
            root.addView(buildPrimaryButton(activity, positiveText, danger = danger, colors) {
                dialog.dismiss()
                onPositive?.invoke()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(activity, 8) }
            })
            root.addView(buildAccentOutlineButton(activity, neutralText, colors) {
                dialog.dismiss()
                onNeutral?.invoke()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(activity, 8) }
            })
            if (!negativeText.isNullOrBlank()) {
                root.addView(buildSecondaryButton(activity, negativeText, colors) {
                    dialog.dismiss()
                    onNegative?.invoke()
                })
            }
        } else if (!negativeText.isNullOrBlank()) {
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(buildSecondaryButton(activity, negativeText, colors) {
                dialog.dismiss()
                onNegative?.invoke()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(activity, 8)
                }
            })
            row.addView(buildPrimaryButton(activity, positiveText, danger = danger, colors) {
                dialog.dismiss()
                onPositive?.invoke()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f)
            })
            root.addView(row)
        } else {
            root.addView(buildPrimaryButton(activity, positiveText, danger = danger, colors) {
                dialog.dismiss()
                onPositive?.invoke()
            })
        }

        dialog.setContentView(root)
        styleCardWindow(dialog, activity)
        dialog.show()
        return dialog
    }

    // ---- 4. Themed Loading / Download Progress Card ----

    fun showProgress(
        activity: Activity,
        title: String,
        message: String,
        determinate: Boolean = false,
    ): ProgressHandle {
        val colors = currentColors()
        val dialog = createCardDialog(activity).apply { setCancelable(false) }
        val root = createCardRoot(activity, colors)

        if (title.isNotBlank()) {
            root.addView(TextView(activity).apply {
                text = title
                textSize = 15.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(colors.accentText))
                setPadding(0, 0, 0, dp(activity, 10))
            })
        }

        val row = LinearLayout(activity).apply {
            orientation = if (determinate) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (determinate) Gravity.START else Gravity.CENTER_VERTICAL
        }

        val pb = if (determinate) {
            ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                isIndeterminate = true
                progressTintList = ColorStateList.valueOf(Color.parseColor(colors.accentText))
                progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor(colors.border))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(activity, 8),
                ).apply { topMargin = dp(activity, 10) }
            }
        } else {
            ProgressBar(activity).apply {
                indeterminateTintList = ColorStateList.valueOf(Color.parseColor(colors.accentText))
                layoutParams = LinearLayout.LayoutParams(dp(activity, 26), dp(activity, 26)).apply {
                    marginEnd = dp(activity, 14)
                }
            }
        }

        val msgTv = TextView(activity).apply {
            text = message
            textSize = 13.5f
            setTextColor(Color.parseColor(colors.primaryText))
        }

        if (determinate) {
            row.addView(msgTv)
            row.addView(pb)
        } else {
            row.addView(pb)
            row.addView(msgTv)
        }
        root.addView(row)

        dialog.setContentView(root)
        styleCardWindow(dialog, activity)
        dialog.show()
        return ProgressHandle(dialog, msgTv, pb)
    }

    // ---- 5. Themed Selectable Text / Log Viewer ----

    fun showTextViewer(
        activity: Activity,
        title: String,
        content: String,
        monospace: Boolean = false,
        actionText: String? = null,
        onAction: (() -> Unit)? = null,
    ): Dialog {
        val colors = currentColors()
        val dialog = createSheetDialog(activity)
        val root = createSheetRoot(activity, title, "", colors) { dialog.dismiss() }

        val tv = TextView(activity).apply {
            text = content
            textSize = if (monospace) 11.5f else 12.5f
            if (monospace) typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor(colors.primaryText))
            setTextIsSelectable(true)
            setLineSpacing(dp(activity, 2).toFloat(), 1f)
            setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10))
        }
        val boxHeight = (activity.resources.displayMetrics.heightPixels * 0.50f).toInt()
        val scroll = ScrollView(activity).apply {
            addView(tv)
            background = GradientDrawable().apply {
                setColor(Color.parseColor(colors.inputBg))
                cornerRadius = dp(activity, 12).toFloat()
                setStroke(dp(activity, 1), Color.parseColor(colors.border))
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, boxHeight)
        }
        root.addView(scroll)

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(activity, 12) }
        }
        if (!actionText.isNullOrBlank()) {
            btnRow.addView(buildSecondaryButton(activity, HostStrings.t("close"), colors) {
                dialog.dismiss()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(activity, 8)
                }
            })
            btnRow.addView(buildPrimaryButton(activity, actionText, danger = false, colors) {
                onAction?.invoke()
                dialog.dismiss()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f)
            })
        } else {
            btnRow.addView(buildPrimaryButton(activity, HostStrings.t("ok"), danger = false, colors) {
                dialog.dismiss()
            })
        }
        root.addView(btnRow)

        dialog.setContentView(root)
        styleSheetWindow(dialog)
        dialog.show()
        return dialog
    }

    // ---- Internal Building Blocks ----

    private fun createSheetDialog(activity: Activity): Dialog = Dialog(activity).apply {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
    }

    private fun createCardDialog(activity: Activity): Dialog = Dialog(activity).apply {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
    }

    private fun createSheetRoot(
        activity: Activity,
        title: String,
        subtitle: String,
        colors: SheetColors,
        onBack: () -> Unit,
    ): LinearLayout {
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor(colors.surface))
                val r = dp(activity, 20).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setStroke(dp(activity, 1), Color.parseColor(colors.border))
            }
            setPadding(dp(activity, 18), dp(activity, 8), dp(activity, 18), dp(activity, 20))

            val topBar = FrameLayout(activity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(activity, 36),
                )
            }
            topBar.addView(View(activity).apply {
                background = GradientDrawable().apply {
                    setColor(Color.parseColor(colors.handle))
                    cornerRadius = dp(activity, 3).toFloat()
                }
                layoutParams = FrameLayout.LayoutParams(dp(activity, 38), dp(activity, 4), Gravity.CENTER)
            })
            topBar.addView(buildBackButton(activity, colors, onBack).apply {
                layoutParams = FrameLayout.LayoutParams(
                    dp(activity, 34),
                    dp(activity, 34),
                    Gravity.START or Gravity.CENTER_VERTICAL,
                )
            })
            addView(topBar)

            addView(TextView(activity).apply {
                text = title
                textSize = 16.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(colors.accentText))
                setPadding(dp(activity, 2), dp(activity, 2), dp(activity, 2), dp(activity, 2))
            })

            if (subtitle.isNotBlank()) {
                addView(TextView(activity).apply {
                    text = subtitle
                    textSize = 12f
                    setLineSpacing(dp(activity, 2).toFloat(), 1f)
                    setTextColor(Color.parseColor(colors.secondaryText))
                    setPadding(dp(activity, 2), dp(activity, 2), dp(activity, 2), dp(activity, 12))
                })
            } else {
                addView(View(activity).apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 10))
                })
            }
        }
    }

    private fun createCardRoot(activity: Activity, colors: SheetColors): LinearLayout {
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor(colors.surface))
                cornerRadius = dp(activity, 18).toFloat()
                setStroke(dp(activity, 1), Color.parseColor(colors.tileAccentBorder))
            }
            setPadding(dp(activity, 20), dp(activity, 18), dp(activity, 20), dp(activity, 18))
        }
    }

    private fun buildBackButton(activity: Activity, colors: SheetColors, onBack: () -> Unit): ImageView {
        return ImageView(activity).apply {
            setImageResource(R.drawable.ic_arrow_back)
            setColorFilter(Color.parseColor(colors.primaryText))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(colors.card))
                setStroke(dp(activity, 1), Color.parseColor(colors.border))
            }
            setPadding(dp(activity, 8), dp(activity, 8), dp(activity, 8), dp(activity, 8))
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = HostStrings.t("back")
            isClickable = true
            isFocusable = true
            setOnClickListener { onBack() }
        }
    }

    private fun styleSheetWindow(dialog: Dialog, resizeForIme: Boolean = false) {
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setDimAmount(0.64f)
            if (resizeForIme) {
                @Suppress("DEPRECATION")
                setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            }
        }
    }

    private fun styleCardWindow(dialog: Dialog, activity: Activity) {
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.CENTER)
            val width = (activity.resources.displayMetrics.widthPixels * 0.90f).toInt()
            setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
            setDimAmount(0.66f)
        }
    }

    private fun buildInputBackground(activity: Activity, colors: SheetColors): StateListDrawable {
        val focused = GradientDrawable().apply {
            setColor(Color.parseColor(colors.inputBg))
            cornerRadius = dp(activity, 11).toFloat()
            setStroke(dp(activity, 1), Color.parseColor(colors.accentText))
        }
        val normal = GradientDrawable().apply {
            setColor(Color.parseColor(colors.inputBg))
            cornerRadius = dp(activity, 11).toFloat()
            setStroke(dp(activity, 1), Color.parseColor(colors.border))
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(), normal)
        }
    }

    private fun buildPrimaryButton(
        activity: Activity,
        label: String,
        danger: Boolean,
        colors: SheetColors,
        onClick: () -> Unit,
    ): TextView {
        return TextView(activity).apply {
            text = label
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(if (danger) colors.dangerText else colors.primaryButtonText))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(if (danger) colors.dangerBadge else colors.primaryButtonBg))
                cornerRadius = dp(activity, 12).toFloat()
                if (danger) setStroke(dp(activity, 1), Color.parseColor(colors.dangerText))
            }
            setPadding(dp(activity, 14), dp(activity, 12), dp(activity, 14), dp(activity, 12))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    private fun buildAccentOutlineButton(
        activity: Activity,
        label: String,
        colors: SheetColors,
        onClick: () -> Unit,
    ): TextView {
        return TextView(activity).apply {
            text = label
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(colors.accentText))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(colors.accentCard))
                cornerRadius = dp(activity, 12).toFloat()
                setStroke(dp(activity, 1), Color.parseColor(colors.tileAccentBorder))
            }
            setPadding(dp(activity, 14), dp(activity, 11), dp(activity, 14), dp(activity, 11))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    private fun buildSecondaryButton(
        activity: Activity,
        label: String,
        colors: SheetColors,
        onClick: () -> Unit,
    ): TextView {
        return TextView(activity).apply {
            text = label
            textSize = 13.5f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(colors.secondaryText))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(colors.closeButton))
                cornerRadius = dp(activity, 12).toFloat()
                setStroke(dp(activity, 1), Color.parseColor(colors.border))
            }
            setPadding(dp(activity, 14), dp(activity, 11), dp(activity, 14), dp(activity, 11))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    private fun buildRowCard(
        activity: Activity,
        item: ActionItem,
        colors: SheetColors,
        onTap: () -> Unit,
    ): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor(if (item.accent) colors.accentCard else colors.card))
                cornerRadius = dp(activity, 12).toFloat()
                setStroke(
                    dp(activity, 1),
                    Color.parseColor(if (item.accent) colors.rowAccentBorder else colors.border),
                )
            }
            setPadding(dp(activity, 14), dp(activity, 11), dp(activity, 14), dp(activity, 11))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(activity, 8)
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { onTap() }
        }

        val textCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleTv = TextView(activity).apply {
            text = item.title
            textSize = 14f
            setTypeface(null, if (item.accent) Typeface.BOLD else Typeface.NORMAL)
            setTextColor(
                Color.parseColor(
                    when {
                        item.danger -> colors.dangerText
                        item.accent -> colors.accentText
                        else -> colors.primaryText
                    }
                )
            )
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        textCol.addView(titleTv)

        if (item.subtitle.isNotBlank()) {
            val subTv = TextView(activity).apply {
                text = item.subtitle
                textSize = 11.5f
                setTextColor(Color.parseColor(colors.secondaryText))
                setPadding(0, dp(activity, 2), 0, 0)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            textCol.addView(subTv)
        }
        row.addView(textCol)

        if (item.badge.isNotBlank()) {
            val badgeTv = TextView(activity).apply {
                text = item.badge
                textSize = 11f
                setTextColor(Color.parseColor(if (item.danger) colors.dangerText else colors.accentText))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor(if (item.danger) colors.dangerBadge else colors.accentBadge))
                    cornerRadius = dp(activity, 8).toFloat()
                }
                setPadding(dp(activity, 8), dp(activity, 3), dp(activity, 8), dp(activity, 3))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    marginStart = dp(activity, 8)
                }
            }
            row.addView(badgeTv)
        }

        return row
    }

    private fun dp(activity: Activity, value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()
}
