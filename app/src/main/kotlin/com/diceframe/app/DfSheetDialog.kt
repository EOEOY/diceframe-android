package com.diceframe.app

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

/**
 * DiceFrame native dialogs and grouped control center synchronized with the WebView skin.
 *
 * Delegates dynamic palette derivation to [SheetThemePalette] and Material `BottomSheetDialog`
 * + `RippleDrawable` primitives to [SheetUiKit], keeping this facade focused on dialog composition:
 * - [showControlCenter] : draggable bottom sheet with grouped sections (rows + 2-column tiles)
 * - [showActionSheet]   : draggable bottom sheet list menu
 * - [showFormSheet]     : draggable bottom sheet form with accent-focus inputs & checkboxes
 * - [showConfirm]       : centered card dialog for info / error / confirm / 3-way conflict
 * - [showProgress]      : centered loading & download progress card
 * - [showTextViewer]    : draggable bottom sheet selectable text / log viewer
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

    @Volatile
    private var currentTheme: PageThemeSnapshot = PageThemeSnapshot(isLight = false)

    /** Updates only light/dark mode while preserving compatibility with callers without full tokens. */
    fun setPageTheme(isLight: Boolean) {
        if (currentTheme.isLight != isLight) {
            currentTheme = PageThemeSnapshot(isLight = isLight)
        }
    }

    /** Updates the full skin palette reported by `webview-theme.js`. */
    fun setPageTheme(snapshot: PageThemeSnapshot) {
        currentTheme = snapshot
    }

    private fun currentColors(): SheetColors = SheetThemePalette.resolveSheetColors(currentTheme)

    // ---- 0. Grouped Control Center Sheet ----

    fun showControlCenter(
        activity: Activity,
        title: String,
        subtitle: String,
        sections: List<ControlSection>,
        isLight: Boolean = currentTheme.isLight,
    ): Dialog {
        setPageTheme(isLight)
        val colors = currentColors()
        val dialog = SheetUiKit.createBottomSheet(activity)
        val root = SheetUiKit.createSheetRoot(activity, title, subtitle, colors) { dialog.dismiss() }

        val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        for ((index, section) in sections.withIndex()) {
            body.addView(SheetUiKit.buildSectionHeader(activity, section.title, colors, topGap = index > 0))
            for (row in section.rows) {
                body.addView(SheetUiKit.buildRowCard(activity, row, colors) {
                    if (row.closePanelOnClick) dialog.dismiss()
                    row.onClick()
                })
            }
            if (section.tiles.isNotEmpty()) {
                body.addView(SheetUiKit.buildTileGrid(activity, section.tiles, colors) { tile ->
                    if (tile.closePanelOnClick) dialog.dismiss()
                    tile.onClick()
                })
            }
            for (row in section.footerRows) {
                body.addView(SheetUiKit.buildRowCard(activity, row, colors) {
                    if (row.closePanelOnClick) dialog.dismiss()
                    row.onClick()
                })
            }
        }

        val maxBodyHeight = (activity.resources.displayMetrics.heightPixels * 0.68f).toInt()
        val scroll = ScrollView(activity).apply {
            addView(body)
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                if (view.height > maxBodyHeight) {
                    view.layoutParams = view.layoutParams.apply { height = maxBodyHeight }
                }
            }
        }
        root.addView(scroll)

        root.addView(SheetUiKit.buildSecondaryButton(activity, HostStrings.t("close"), colors) {
            dialog.dismiss()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = SheetUiKit.dp(activity, 6) }
        })

        dialog.setContentView(root)
        dialog.show()
        return dialog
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
        val dialog = SheetUiKit.createBottomSheet(activity)
        val root = SheetUiKit.createSheetRoot(activity, title, subtitle, colors) { dialog.dismiss() }

        val listLayout = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        for (item in items) {
            listLayout.addView(SheetUiKit.buildRowCard(activity, item, colors) {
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

        root.addView(SheetUiKit.buildSecondaryButton(activity, footerActionText, colors) {
            dialog.dismiss()
            onFooterAction?.invoke()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = SheetUiKit.dp(activity, 8) }
        })

        dialog.setContentView(root)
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
        val dialog = SheetUiKit.createBottomSheet(activity, resizeForIme = true)
        val root = SheetUiKit.createSheetRoot(activity, title, subtitle, colors) { dialog.dismiss() }

        val inputs = mutableMapOf<String, EditText>()
        val checkboxes = mutableMapOf<String, CheckBox>()
        val formCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        for (field in fields) {
            if (field.isCheckbox) {
                val cb = CheckBox(activity).apply {
                    text = field.label
                    isChecked = field.initialChecked
                    textSize = 13.5f
                    setTextColor(colors.primaryText)
                    buttonTintList = ColorStateList.valueOf(colors.accentText)
                    setPadding(
                        SheetUiKit.dp(activity, 6),
                        SheetUiKit.dp(activity, 8),
                        SheetUiKit.dp(activity, 4),
                        SheetUiKit.dp(activity, 8),
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        topMargin = SheetUiKit.dp(activity, 4)
                        bottomMargin = SheetUiKit.dp(activity, 6)
                    }
                }
                checkboxes[field.key] = cb
                formCol.addView(cb)
            } else {
                formCol.addView(TextView(activity).apply {
                    text = field.label
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(colors.secondaryText)
                    setPadding(
                        SheetUiKit.dp(activity, 2),
                        SheetUiKit.dp(activity, 4),
                        SheetUiKit.dp(activity, 2),
                        SheetUiKit.dp(activity, 5),
                    )
                })
                val edit = EditText(activity).apply {
                    hint = field.hint
                    setText(field.initialValue)
                    setSingleLine(true)
                    textSize = 14f
                    setTextColor(colors.primaryText)
                    setHintTextColor(colors.hintText)
                    inputType = if (field.isPassword) {
                        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    } else {
                        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    }
                    background = SheetUiKit.buildInputBackground(activity, colors)
                    setPadding(
                        SheetUiKit.dp(activity, 14),
                        SheetUiKit.dp(activity, 11),
                        SheetUiKit.dp(activity, 14),
                        SheetUiKit.dp(activity, 11),
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = SheetUiKit.dp(activity, 10) }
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
            ).apply { topMargin = SheetUiKit.dp(activity, 12) }
        }
        btnRow.addView(SheetUiKit.buildSecondaryButton(activity, cancelText, colors) {
            dialog.dismiss()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = SheetUiKit.dp(activity, 8)
            }
        })
        btnRow.addView(SheetUiKit.buildPrimaryButton(activity, submitText, danger = false, colors) {
            val valMap = inputs.mapValues { it.value.text?.toString().orEmpty() }
            val chkMap = checkboxes.mapValues { it.value.isChecked }
            dialog.dismiss()
            onSubmit(valMap, chkMap)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f)
        })
        root.addView(btnRow)

        dialog.setContentView(root)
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
        val dialog = SheetUiKit.createCardDialog(activity)
        val root = SheetUiKit.createCardRoot(activity, colors)

        root.addView(TextView(activity).apply {
            text = title
            textSize = 16.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (danger) colors.dangerText else colors.accentText)
            setPadding(0, 0, 0, SheetUiKit.dp(activity, 8))
        })

        val msgTv = TextView(activity).apply {
            text = message
            textSize = 13.5f
            setLineSpacing(SheetUiKit.dp(activity, 3).toFloat(), 1f)
            setTextColor(colors.primaryText)
        }
        root.addView(ScrollView(activity).apply {
            addView(msgTv)
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = SheetUiKit.dp(activity, 16) }
        })

        if (!neutralText.isNullOrBlank()) {
            root.addView(SheetUiKit.buildPrimaryButton(activity, positiveText, danger = danger, colors) {
                dialog.dismiss()
                onPositive?.invoke()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = SheetUiKit.dp(activity, 8) }
            })
            root.addView(SheetUiKit.buildAccentOutlineButton(activity, neutralText, colors) {
                dialog.dismiss()
                onNeutral?.invoke()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = SheetUiKit.dp(activity, 8) }
            })
            if (!negativeText.isNullOrBlank()) {
                root.addView(SheetUiKit.buildSecondaryButton(activity, negativeText, colors) {
                    dialog.dismiss()
                    onNegative?.invoke()
                })
            }
        } else if (!negativeText.isNullOrBlank()) {
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(SheetUiKit.buildSecondaryButton(activity, negativeText, colors) {
                dialog.dismiss()
                onNegative?.invoke()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = SheetUiKit.dp(activity, 8)
                }
            })
            row.addView(SheetUiKit.buildPrimaryButton(activity, positiveText, danger = danger, colors) {
                dialog.dismiss()
                onPositive?.invoke()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f)
            })
            root.addView(row)
        } else {
            root.addView(SheetUiKit.buildPrimaryButton(activity, positiveText, danger = danger, colors) {
                dialog.dismiss()
                onPositive?.invoke()
            })
        }

        dialog.setContentView(root)
        SheetUiKit.styleCardWindow(dialog, activity)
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
        val dialog = SheetUiKit.createCardDialog(activity).apply { setCancelable(false) }
        val root = SheetUiKit.createCardRoot(activity, colors)

        if (title.isNotBlank()) {
            root.addView(TextView(activity).apply {
                text = title
                textSize = 15.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(colors.accentText)
                setPadding(0, 0, 0, SheetUiKit.dp(activity, 10))
            })
        }

        val row = LinearLayout(activity).apply {
            orientation = if (determinate) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (determinate) Gravity.START else Gravity.CENTER_VERTICAL
        }

        val pb = if (determinate) {
            ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                isIndeterminate = true
                progressTintList = ColorStateList.valueOf(colors.accentText)
                progressBackgroundTintList = ColorStateList.valueOf(colors.border)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    SheetUiKit.dp(activity, 8),
                ).apply { topMargin = SheetUiKit.dp(activity, 10) }
            }
        } else {
            ProgressBar(activity).apply {
                indeterminateTintList = ColorStateList.valueOf(colors.accentText)
                layoutParams = LinearLayout.LayoutParams(
                    SheetUiKit.dp(activity, 26),
                    SheetUiKit.dp(activity, 26),
                ).apply { marginEnd = SheetUiKit.dp(activity, 14) }
            }
        }

        val msgTv = TextView(activity).apply {
            text = message
            textSize = 13.5f
            setTextColor(colors.primaryText)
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
        SheetUiKit.styleCardWindow(dialog, activity)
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
        val dialog = SheetUiKit.createBottomSheet(activity)
        val root = SheetUiKit.createSheetRoot(activity, title, "", colors) { dialog.dismiss() }

        val tv = TextView(activity).apply {
            text = content
            textSize = if (monospace) 11.5f else 12.5f
            if (monospace) typeface = Typeface.MONOSPACE
            setTextColor(colors.primaryText)
            setTextIsSelectable(true)
            setLineSpacing(SheetUiKit.dp(activity, 2).toFloat(), 1f)
            setPadding(
                SheetUiKit.dp(activity, 12),
                SheetUiKit.dp(activity, 10),
                SheetUiKit.dp(activity, 12),
                SheetUiKit.dp(activity, 10),
            )
        }
        val boxHeight = (activity.resources.displayMetrics.heightPixels * 0.50f).toInt()
        root.addView(ScrollView(activity).apply {
            addView(tv)
            background = GradientDrawable().apply {
                setColor(colors.inputBg)
                cornerRadius = SheetUiKit.dp(activity, 12).toFloat()
                setStroke(SheetUiKit.dp(activity, 1), colors.border)
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, boxHeight)
        })

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = SheetUiKit.dp(activity, 12) }
        }
        if (!actionText.isNullOrBlank()) {
            btnRow.addView(SheetUiKit.buildSecondaryButton(activity, HostStrings.t("close"), colors) {
                dialog.dismiss()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = SheetUiKit.dp(activity, 8)
                }
            })
            btnRow.addView(SheetUiKit.buildPrimaryButton(activity, actionText, danger = false, colors) {
                onAction?.invoke()
                dialog.dismiss()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f)
            })
        } else {
            btnRow.addView(SheetUiKit.buildPrimaryButton(activity, HostStrings.t("ok"), danger = false, colors) {
                dialog.dismiss()
            })
        }
        root.addView(btnRow)

        dialog.setContentView(root)
        dialog.show()
        return dialog
    }
}
