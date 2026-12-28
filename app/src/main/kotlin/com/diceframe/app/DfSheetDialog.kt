package com.diceframe.app

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Custom DiceFrame dark-gold bottom sheet & card dialog matching frontend-v3 aesthetics
 * (#120F0C obsidian canvas, #1A1612 elevated card, #D8AD52 warm gold accents).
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

    private const val COLOR_SURFACE = "#181410"
    private const val COLOR_CARD = "#211C16"
    private const val COLOR_CARD_ACCENT = "#2A2215"
    private const val COLOR_BORDER = "#3A3126"
    private const val COLOR_GOLD = "#D8AD52"
    private const val COLOR_GOLD_SOFT = "#33D8AD52"
    private const val COLOR_TEXT_PRIMARY = "#F3ECE1"
    private const val COLOR_TEXT_SECONDARY = "#A39887"
    private const val COLOR_DANGER = "#F87171"

    fun showActionSheet(
        activity: Activity,
        title: String,
        subtitle: String = "",
        items: List<ActionItem>,
        footerActionText: String = "关闭",
        onFooterAction: (() -> Unit)? = null,
    ): Dialog {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor(COLOR_SURFACE))
                val r = dp(activity, 20).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setStroke(dp(activity, 1), Color.parseColor(COLOR_BORDER))
            }
            setPadding(dp(activity, 16), dp(activity, 10), dp(activity, 16), dp(activity, 18))
        }

        // Top drag handle bar
        val handle = View(activity).apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#4A4034"))
                cornerRadius = dp(activity, 3).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(dp(activity, 38), dp(activity, 4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(activity, 12)
            }
        }
        root.addView(handle)

        // Title & subtitle header
        val titleView = TextView(activity).apply {
            text = title
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(COLOR_GOLD))
            setPadding(dp(activity, 4), 0, dp(activity, 4), dp(activity, 2))
        }
        root.addView(titleView)

        if (subtitle.isNotBlank()) {
            val subView = TextView(activity).apply {
                text = subtitle
                textSize = 12f
                setTextColor(Color.parseColor(COLOR_TEXT_SECONDARY))
                setPadding(dp(activity, 4), 0, dp(activity, 4), dp(activity, 10))
            }
            root.addView(subView)
        } else {
            root.addView(View(activity).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 8))
            })
        }

        // Scrollable action cards
        val listLayout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        for (item in items) {
            listLayout.addView(buildRowCard(activity, item) {
                dialog.dismiss()
                item.onClick()
            })
        }

        val maxListHeight = (activity.resources.displayMetrics.heightPixels * 0.58f).toInt()
        val scroll = ScrollView(activity).apply {
            addView(listLayout)
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        // Constrain height when many items
        if (items.size > 6) {
            scroll.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxListHeight)
        }
        root.addView(scroll)

        // Footer dismiss / back button
        val footerBtn = TextView(activity).apply {
            text = footerActionText
            textSize = 13.5f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(COLOR_TEXT_SECONDARY))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E1914"))
                cornerRadius = dp(activity, 12).toFloat()
                setStroke(dp(activity, 1), Color.parseColor(COLOR_BORDER))
            }
            setPadding(0, dp(activity, 11), 0, dp(activity, 11))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(activity, 10)
            }
            setOnClickListener {
                dialog.dismiss()
                onFooterAction?.invoke()
            }
        }
        root.addView(footerBtn)

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setDimAmount(0.62f)
        }
        dialog.show()
        return dialog
    }

    private fun buildRowCard(activity: Activity, item: ActionItem, onTap: () -> Unit): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor(if (item.accent) COLOR_CARD_ACCENT else COLOR_CARD))
                cornerRadius = dp(activity, 12).toFloat()
                setStroke(
                    dp(activity, 1),
                    Color.parseColor(if (item.accent) "#66D8AD52" else COLOR_BORDER),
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
                        item.danger -> COLOR_DANGER
                        item.accent -> COLOR_GOLD
                        else -> COLOR_TEXT_PRIMARY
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
                setTextColor(Color.parseColor(COLOR_TEXT_SECONDARY))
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
                setTextColor(Color.parseColor(if (item.danger) COLOR_DANGER else COLOR_GOLD))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor(if (item.danger) "#26F87171" else COLOR_GOLD_SOFT))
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
