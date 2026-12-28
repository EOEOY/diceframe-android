package com.diceframe.app

import android.app.Activity
import android.app.Dialog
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
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

/**
 * DiceFrame native dialogs and a control center that follows the WebView theme.
 *
 * Replaces stock Android AlertDialogs across MainActivity and NativeFileExporter:
 * - showActionSheet : bottom sheet list menu
 * - showFormSheet   : styled bottom sheet form with rounded gold-focus inputs & checkboxes
 * - showConfirm     : dark-gold card dialog for info / error / confirm / 3-way conflict
 * - showProgress    : dark-gold loading & download progress card
 * - showTextViewer  : scrollable selectable text / log viewer with optional copy action
 */
object DfSheetDialog {

    data class ActionItem(
        val title: String,
        val subtitle: String = "",
        val badge: String = "",
        val accent: Boolean = false,
        val danger: Boolean = false,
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

    private const val COLOR_SURFACE = "#181410"
    private const val COLOR_CARD = "#221C16"
    private const val COLOR_CARD_ACCENT = "#2C2315"
    private const val COLOR_INPUT_BG = "#120F0C"
    private const val COLOR_BORDER = "#3B3126"
    private const val COLOR_BORDER_GOLD = "#99D8AD52"
    private const val COLOR_GOLD = "#D8AD52"
    private const val COLOR_GOLD_TEXT_ON_BTN = "#17120B"
    private const val COLOR_GOLD_SOFT = "#2ED8AD52"
    private const val COLOR_TEXT_PRIMARY = "#F3ECE1"
    private const val COLOR_TEXT_SECONDARY = "#A69B8A"
    private const val COLOR_TEXT_HINT = "#6E6457"
    private const val COLOR_DANGER = "#F87171"
    private const val COLOR_DANGER_BG = "#2BF87171"

    private data class SheetColors(
        val surface: String = COLOR_SURFACE,
        val card: String = COLOR_CARD,
        val accentCard: String = COLOR_CARD_ACCENT,
        val border: String = COLOR_BORDER,
        val tileAccentBorder: String = COLOR_BORDER_GOLD,
        val rowAccentBorder: String = "#66D8AD52",
        val accentText: String = COLOR_GOLD,
        val accentBadge: String = COLOR_GOLD_SOFT,
        val primaryText: String = COLOR_TEXT_PRIMARY,
        val secondaryText: String = COLOR_TEXT_SECONDARY,
        val dangerText: String = COLOR_DANGER,
        val dangerBadge: String = COLOR_DANGER_BG,
        val handle: String = "#4A4034",
        val closeButton: String = "#1F1A14",
    )

    private val darkSheetColors = SheetColors()
    private val lightSheetColors = SheetColors(
        surface = "#FFF9EE",
        card = "#FFFCF5",
        accentCard = "#F4E6CF",
        border = "#DED1BD",
        tileAccentBorder = "#B29467",
        rowAccentBorder = "#C0A579",
        accentText = "#694211",
        accentBadge = "#EAD4AE",
        primaryText = "#282018",
        secondaryText = "#635340",
        dangerText = "#9B2929",
        dangerBadge = "#F8DEDA",
        handle = "#A08D72",
        closeButton = "#F1E8D8",
    )

    data class TileItem(
        val title: String,
        val subtitle: String = "",
        val badge: String = "",
        val accent: Boolean = false,
        val onClick: () -> Unit,
    )

    // ---- 0. Control Center Sheet (Hero Cards + 2-Column Quick Tiles) ----

    fun showControlCenter(
        activity: Activity,
        title: String,
        subtitle: String,
        primaryCards: List<ActionItem>,
        quickTiles: List<TileItem>,
        secondaryRow: ActionItem? = null,
        isLight: Boolean = false,
    ): Dialog {
        val colors = if (isLight) lightSheetColors else darkSheetColors
        val dialog = createSheetDialog(activity)
        val root = createSheetRoot(activity, title, subtitle, colors)

        val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        for (card in primaryCards) {
            body.addView(buildRowCard(activity, card, colors) {
                dialog.dismiss()
                card.onClick()
            })
        }

        if (quickTiles.isNotEmpty()) {
            val gridWrap = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(activity, 2) }
            }
            var i = 0
            while (i < quickTiles.size) {
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = dp(activity, 8) }
                }
                val left = quickTiles[i]
                row.addView(buildTileCard(activity, left, colors) {
                    dialog.dismiss()
                    left.onClick()
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        if (i + 1 < quickTiles.size) marginEnd = dp(activity, 8)
                    }
                })
                if (i + 1 < quickTiles.size) {
                    val right = quickTiles[i + 1]
                    row.addView(buildTileCard(activity, right, colors) {
                        dialog.dismiss()
                        right.onClick()
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                    })
                }
                gridWrap.addView(row)
                i += 2
            }
            body.addView(gridWrap)
        }

        if (secondaryRow != null) {
            body.addView(buildRowCard(activity, secondaryRow, colors) {
                dialog.dismiss()
                secondaryRow.onClick()
            })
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

            if (tile.subtitle.isNotBlank()) {
                addView(TextView(activity).apply {
                    text = tile.subtitle
                    textSize = 11f
                    setTextColor(Color.parseColor(colors.secondaryText))
                    setPadding(0, dp(activity, 4), 0, 0)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
        }
    }

    // ---- 1. Action Sheet ----

    fun showActionSheet(
        activity: Activity,
        title: String,
        subtitle: String = "",
        items: List<ActionItem>,
        footerActionText: String = HostStrings.t("close"),
        onFooterAction: (() -> Unit)? = null,
    ): Dialog {
        val dialog = createSheetDialog(activity)
        val root = createSheetRoot(activity, title, subtitle)

        val listLayout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        for (item in items) {
            listLayout.addView(buildRowCard(activity, item) {
                dialog.dismiss()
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

        root.addView(buildSecondaryButton(activity, footerActionText) {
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
        val dialog = createSheetDialog(activity)
        val root = createSheetRoot(activity, title, subtitle)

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
                    setTextColor(Color.parseColor(COLOR_TEXT_PRIMARY))
                    buttonTintList = ColorStateList.valueOf(Color.parseColor(COLOR_GOLD))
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
                    setTextColor(Color.parseColor(COLOR_TEXT_SECONDARY))
                    setPadding(dp(activity, 2), dp(activity, 4), dp(activity, 2), dp(activity, 5))
                }
                formCol.addView(labelView)

                val edit = EditText(activity).apply {
                    hint = field.hint
                    setText(field.initialValue)
                    setSingleLine(true)
                    textSize = 14f
                    setTextColor(Color.parseColor(COLOR_TEXT_PRIMARY))
                    setHintTextColor(Color.parseColor(COLOR_TEXT_HINT))
                    if (field.isPassword) {
                        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    } else {
                        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    }
                    background = buildInputBackground(activity)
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
        btnRow.addView(buildSecondaryButton(activity, cancelText) {
            dialog.dismiss()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(activity, 8)
            }
        })
        btnRow.addView(buildPrimaryButton(activity, submitText, danger = false) {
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

    // ---- 3. Dark-Gold Card Confirm / Alert / 3-Way Conflict Dialog ----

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
        val dialog = createCardDialog(activity)
        val root = createCardRoot(activity)

        val titleTv = TextView(activity).apply {
            text = title
            textSize = 16.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(if (danger) COLOR_DANGER else COLOR_GOLD))
            setPadding(0, 0, 0, dp(activity, 8))
        }
        root.addView(titleTv)

        val msgTv = TextView(activity).apply {
            text = message
            textSize = 13.5f
            setLineSpacing(dp(activity, 3).toFloat(), 1f)
            setTextColor(Color.parseColor(COLOR_TEXT_PRIMARY))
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
            root.addView(buildPrimaryButton(activity, positiveText, danger = danger) {
                dialog.dismiss()
                onPositive?.invoke()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(activity, 8) }
            })
            root.addView(buildAccentOutlineButton(activity, neutralText) {
                dialog.dismiss()
                onNeutral?.invoke()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(activity, 8) }
            })
            if (!negativeText.isNullOrBlank()) {
                root.addView(buildSecondaryButton(activity, negativeText) {
                    dialog.dismiss()
                    onNegative?.invoke()
                })
            }
        } else if (!negativeText.isNullOrBlank()) {
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(buildSecondaryButton(activity, negativeText) {
                dialog.dismiss()
                onNegative?.invoke()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(activity, 8)
                }
            })
            row.addView(buildPrimaryButton(activity, positiveText, danger = danger) {
                dialog.dismiss()
                onPositive?.invoke()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f)
            })
            root.addView(row)
        } else {
            root.addView(buildPrimaryButton(activity, positiveText, danger = danger) {
                dialog.dismiss()
                onPositive?.invoke()
            })
        }

        dialog.setContentView(root)
        styleCardWindow(dialog, activity)
        dialog.show()
        return dialog
    }

    // ---- 4. Dark-Gold Loading / Download Progress Card ----

    fun showProgress(
        activity: Activity,
        title: String,
        message: String,
        determinate: Boolean = false,
    ): ProgressHandle {
        val dialog = createCardDialog(activity).apply { setCancelable(false) }
        val root = createCardRoot(activity)

        if (title.isNotBlank()) {
            root.addView(TextView(activity).apply {
                text = title
                textSize = 15.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(COLOR_GOLD))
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
                progressTintList = ColorStateList.valueOf(Color.parseColor(COLOR_GOLD))
                progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor(COLOR_BORDER))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(activity, 8),
                ).apply { topMargin = dp(activity, 10) }
            }
        } else {
            ProgressBar(activity).apply {
                indeterminateTintList = ColorStateList.valueOf(Color.parseColor(COLOR_GOLD))
                layoutParams = LinearLayout.LayoutParams(dp(activity, 26), dp(activity, 26)).apply {
                    marginEnd = dp(activity, 14)
                }
            }
        }

        val msgTv = TextView(activity).apply {
            text = message
            textSize = 13.5f
            setTextColor(Color.parseColor(COLOR_TEXT_PRIMARY))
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

    // ---- 5. Dark-Gold Selectable Text / Log Viewer ----

    fun showTextViewer(
        activity: Activity,
        title: String,
        content: String,
        monospace: Boolean = false,
        actionText: String? = null,
        onAction: (() -> Unit)? = null,
    ): Dialog {
        val dialog = createSheetDialog(activity)
        val root = createSheetRoot(activity, title, "")

        val tv = TextView(activity).apply {
            text = content
            textSize = if (monospace) 11.5f else 12.5f
            if (monospace) typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor(COLOR_TEXT_PRIMARY))
            setTextIsSelectable(true)
            setLineSpacing(dp(activity, 2).toFloat(), 1f)
            setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10))
        }
        val boxHeight = (activity.resources.displayMetrics.heightPixels * 0.50f).toInt()
        val scroll = ScrollView(activity).apply {
            addView(tv)
            background = GradientDrawable().apply {
                setColor(Color.parseColor(COLOR_INPUT_BG))
                cornerRadius = dp(activity, 12).toFloat()
                setStroke(dp(activity, 1), Color.parseColor(COLOR_BORDER))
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
            btnRow.addView(buildSecondaryButton(activity, HostStrings.t("close")) {
                dialog.dismiss()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(activity, 8)
                }
            })
            btnRow.addView(buildPrimaryButton(activity, actionText, danger = false) {
                onAction?.invoke()
                dialog.dismiss()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f)
            })
        } else {
            btnRow.addView(buildPrimaryButton(activity, HostStrings.t("ok"), danger = false) {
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
        colors: SheetColors = darkSheetColors,
    ): LinearLayout {
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor(colors.surface))
                val r = dp(activity, 20).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setStroke(dp(activity, 1), Color.parseColor(colors.border))
            }
            setPadding(dp(activity, 18), dp(activity, 10), dp(activity, 18), dp(activity, 20))

            addView(View(activity).apply {
                background = GradientDrawable().apply {
                    setColor(Color.parseColor(colors.handle))
                    cornerRadius = dp(activity, 3).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(dp(activity, 38), dp(activity, 4)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = dp(activity, 12)
                }
            })

            addView(TextView(activity).apply {
                text = title
                textSize = 16.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(colors.accentText))
                setPadding(dp(activity, 2), 0, dp(activity, 2), dp(activity, 2))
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

    private fun createCardRoot(activity: Activity): LinearLayout {
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor(COLOR_SURFACE))
                cornerRadius = dp(activity, 18).toFloat()
                setStroke(dp(activity, 1), Color.parseColor(COLOR_BORDER_GOLD))
            }
            setPadding(dp(activity, 20), dp(activity, 18), dp(activity, 20), dp(activity, 18))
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

    private fun buildInputBackground(activity: Activity): StateListDrawable {
        val focused = GradientDrawable().apply {
            setColor(Color.parseColor(COLOR_INPUT_BG))
            cornerRadius = dp(activity, 11).toFloat()
            setStroke(dp(activity, 1), Color.parseColor(COLOR_GOLD))
        }
        val normal = GradientDrawable().apply {
            setColor(Color.parseColor(COLOR_INPUT_BG))
            cornerRadius = dp(activity, 11).toFloat()
            setStroke(dp(activity, 1), Color.parseColor(COLOR_BORDER))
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
        onClick: () -> Unit,
    ): TextView {
        return TextView(activity).apply {
            text = label
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(if (danger) COLOR_DANGER else COLOR_GOLD_TEXT_ON_BTN))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(if (danger) COLOR_DANGER_BG else COLOR_GOLD))
                cornerRadius = dp(activity, 12).toFloat()
                if (danger) setStroke(dp(activity, 1), Color.parseColor(COLOR_DANGER))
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
        onClick: () -> Unit,
    ): TextView {
        return TextView(activity).apply {
            text = label
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(COLOR_GOLD))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(COLOR_CARD_ACCENT))
                cornerRadius = dp(activity, 12).toFloat()
                setStroke(dp(activity, 1), Color.parseColor(COLOR_BORDER_GOLD))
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
        colors: SheetColors = darkSheetColors,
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
        colors: SheetColors = darkSheetColors,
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
