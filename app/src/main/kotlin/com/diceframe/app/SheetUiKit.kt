package com.diceframe.app

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * Reusable Material-backed bottom sheet & themed widget primitives for [DfSheetDialog].
 *
 * Uses the already-bundled `BottomSheetDialog` (for native drag-to-dismiss gestures,
 * smooth spring physics, and gesture-bar inset handling) and native `RippleDrawable`
 * touch feedback while keeping DiceFrame's own WebView-synced palette.
 */
internal object SheetUiKit {

    fun createBottomSheet(activity: Activity, resizeForIme: Boolean = false): BottomSheetDialog {
        return BottomSheetDialog(activity, R.style.Theme_DiceFrame_BottomSheet).apply {
            dismissWithAnimation = true
            setOnShowListener {
                val container = findViewById<FrameLayout>(
                    com.google.android.material.R.id.design_bottom_sheet,
                )
                if (container != null) {
                    container.background = ColorDrawable(Color.TRANSPARENT)
                    BottomSheetBehavior.from(container).apply {
                        state = BottomSheetBehavior.STATE_EXPANDED
                        skipCollapsed = true
                        isDraggable = true
                    }
                }
            }
            window?.apply {
                setDimAmount(0.62f)
                if (resizeForIme) {
                    @Suppress("DEPRECATION")
                    setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                }
            }
        }
    }

    fun createCardDialog(activity: Activity): Dialog = Dialog(activity).apply {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
    }

    fun styleCardWindow(dialog: Dialog, activity: Activity) {
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.CENTER)
            val width = (activity.resources.displayMetrics.widthPixels * 0.90f).toInt()
            setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
            setDimAmount(0.66f)
        }
    }

    fun createSheetRoot(
        activity: Activity,
        title: String,
        subtitle: String,
        colors: SheetColors,
        includeImeInset: Boolean = false,
        onBack: () -> Unit,
    ): LinearLayout {
        val baseBottomPad = dp(activity, 20)
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(colors.surface)
                val r = dp(activity, 22).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setStroke(dp(activity, 1), colors.border)
            }
            setPadding(dp(activity, 18), dp(activity, 8), dp(activity, 18), baseBottomPad)
            ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
                val imeBottom = if (includeImeInset) {
                    insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                } else {
                    0
                }
                view.setPadding(
                    dp(activity, 18),
                    dp(activity, 8),
                    dp(activity, 18),
                    baseBottomPad + maxOf(navBottom, imeBottom),
                )
                insets
            }

            val topBar = FrameLayout(activity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(activity, 36),
                )
            }
            topBar.addView(View(activity).apply {
                background = GradientDrawable().apply {
                    setColor(colors.handle)
                    cornerRadius = dp(activity, 3).toFloat()
                }
                layoutParams = FrameLayout.LayoutParams(dp(activity, 40), dp(activity, 4), Gravity.CENTER)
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
                setTextColor(colors.accentText)
                setPadding(dp(activity, 2), dp(activity, 2), dp(activity, 2), dp(activity, 2))
            })

            if (subtitle.isNotBlank()) {
                addView(TextView(activity).apply {
                    text = subtitle
                    textSize = 12f
                    setLineSpacing(dp(activity, 2).toFloat(), 1f)
                    setTextColor(colors.secondaryText)
                    setPadding(dp(activity, 2), dp(activity, 2), dp(activity, 2), dp(activity, 12))
                })
            } else {
                addView(View(activity).apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 10))
                })
            }
        }
    }

    fun createSheetScrollView(
        activity: Activity,
        content: View,
        maxHeightRatio: Float,
    ): NestedScrollView {
        val maxHeightPx = (activity.resources.displayMetrics.heightPixels * maxHeightRatio).toInt()
        return MaxHeightNestedScrollView(activity, maxHeightPx).apply {
            addView(content)
            isVerticalScrollBarEnabled = false
            isFillViewport = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
    }

    fun createCardRoot(activity: Activity, colors: SheetColors): LinearLayout {
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(colors.surface)
                cornerRadius = dp(activity, 18).toFloat()
                setStroke(dp(activity, 1), colors.tileAccentBorder)
            }
            setPadding(dp(activity, 20), dp(activity, 18), dp(activity, 20), dp(activity, 18))
        }
    }

    fun buildSectionHeader(activity: Activity, title: String, colors: SheetColors, topGap: Boolean): View {
        return TextView(activity).apply {
            text = title
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colors.secondaryText)
            setPadding(dp(activity, 4), dp(activity, if (topGap) 18 else 4), dp(activity, 4), dp(activity, 8))
        }
    }

    fun buildTileGrid(
        activity: Activity,
        tiles: List<DfSheetDialog.TileItem>,
        colors: SheetColors,
        onTap: (DfSheetDialog.TileItem) -> Unit,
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

    fun buildRowCard(
        activity: Activity,
        item: DfSheetDialog.ActionItem,
        colors: SheetColors,
        onTap: () -> Unit,
    ): View {
        val radiusPx = dp(activity, 13).toFloat()
        val shape = GradientDrawable().apply {
            setColor(if (item.accent) colors.accentCard else colors.card)
            cornerRadius = radiusPx
            setStroke(dp(activity, 1), if (item.accent) colors.rowAccentBorder else colors.border)
        }
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rippleDrawable(shape, colors.ripple, radiusPx)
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
        textCol.addView(TextView(activity).apply {
            text = item.title
            textSize = 14f
            setTypeface(null, if (item.accent) Typeface.BOLD else Typeface.NORMAL)
            setTextColor(
                when {
                    item.danger -> colors.dangerText
                    item.accent -> colors.accentText
                    else -> colors.primaryText
                },
            )
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })

        if (item.subtitle.isNotBlank()) {
            textCol.addView(TextView(activity).apply {
                text = item.subtitle
                textSize = 11.5f
                setTextColor(colors.secondaryText)
                setPadding(0, dp(activity, 2), 0, 0)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        row.addView(textCol)

        if (item.badge.isNotBlank()) {
            row.addView(TextView(activity).apply {
                text = item.badge
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(if (item.danger) colors.dangerText else colors.accentText)
                background = GradientDrawable().apply {
                    setColor(if (item.danger) colors.dangerBadge else colors.accentBadge)
                    cornerRadius = dp(activity, 8).toFloat()
                }
                setPadding(dp(activity, 8), dp(activity, 3), dp(activity, 8), dp(activity, 3))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    marginStart = dp(activity, 8)
                }
            })
        }

        return row
    }

    fun buildInputBackground(activity: Activity, colors: SheetColors): StateListDrawable {
        val focused = GradientDrawable().apply {
            setColor(colors.inputBg)
            cornerRadius = dp(activity, 11).toFloat()
            setStroke(dp(activity, 1), colors.accentText)
        }
        val normal = GradientDrawable().apply {
            setColor(colors.inputBg)
            cornerRadius = dp(activity, 11).toFloat()
            setStroke(dp(activity, 1), colors.border)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(), normal)
        }
    }

    fun buildPrimaryButton(
        activity: Activity,
        label: String,
        danger: Boolean,
        colors: SheetColors,
        onClick: () -> Unit,
    ): TextView {
        val radiusPx = dp(activity, 12).toFloat()
        val shape = GradientDrawable().apply {
            setColor(if (danger) colors.dangerBadge else colors.primaryButtonBg)
            cornerRadius = radiusPx
            if (danger) setStroke(dp(activity, 1), colors.dangerText)
        }
        val rippleColor = if (danger) {
            SheetThemePalette.withAlpha(colors.dangerText, 0x33)
        } else {
            SheetThemePalette.withAlpha(colors.primaryButtonText, 0x26)
        }
        return TextView(activity).apply {
            text = label
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(if (danger) colors.dangerText else colors.primaryButtonText)
            background = rippleDrawable(shape, rippleColor, radiusPx)
            setPadding(dp(activity, 14), dp(activity, 12), dp(activity, 14), dp(activity, 12))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    fun buildAccentOutlineButton(
        activity: Activity,
        label: String,
        colors: SheetColors,
        onClick: () -> Unit,
    ): TextView {
        val radiusPx = dp(activity, 12).toFloat()
        val shape = GradientDrawable().apply {
            setColor(colors.accentCard)
            cornerRadius = radiusPx
            setStroke(dp(activity, 1), colors.tileAccentBorder)
        }
        return TextView(activity).apply {
            text = label
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(colors.accentText)
            background = rippleDrawable(shape, colors.ripple, radiusPx)
            setPadding(dp(activity, 14), dp(activity, 11), dp(activity, 14), dp(activity, 11))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    fun buildSecondaryButton(
        activity: Activity,
        label: String,
        colors: SheetColors,
        onClick: () -> Unit,
    ): TextView {
        val radiusPx = dp(activity, 12).toFloat()
        val shape = GradientDrawable().apply {
            setColor(colors.closeButton)
            cornerRadius = radiusPx
            setStroke(dp(activity, 1), colors.border)
        }
        return TextView(activity).apply {
            text = label
            textSize = 13.5f
            gravity = Gravity.CENTER
            setTextColor(colors.secondaryText)
            background = rippleDrawable(shape, colors.ripple, radiusPx)
            setPadding(dp(activity, 14), dp(activity, 11), dp(activity, 14), dp(activity, 11))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    fun dp(activity: Activity, value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()

    private fun buildBackButton(activity: Activity, colors: SheetColors, onBack: () -> Unit): ImageView {
        val oval = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(colors.card)
            setStroke(dp(activity, 1), colors.border)
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
        }
        return ImageView(activity).apply {
            setImageResource(R.drawable.ic_arrow_back)
            setColorFilter(colors.primaryText)
            background = RippleDrawable(ColorStateList.valueOf(colors.ripple), oval, mask)
            setPadding(dp(activity, 8), dp(activity, 8), dp(activity, 8), dp(activity, 8))
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = HostStrings.t("back")
            isClickable = true
            isFocusable = true
            setOnClickListener { onBack() }
        }
    }

    private fun buildTileCard(
        activity: Activity,
        tile: DfSheetDialog.TileItem,
        colors: SheetColors,
        onTap: () -> Unit,
    ): View {
        val radiusPx = dp(activity, 13).toFloat()
        val shape = GradientDrawable().apply {
            setColor(if (tile.accent) colors.accentCard else colors.card)
            cornerRadius = radiusPx
            setStroke(dp(activity, 1), if (tile.accent) colors.tileAccentBorder else colors.border)
        }
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rippleDrawable(shape, colors.ripple, radiusPx)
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
                setTextColor(if (tile.accent) colors.accentText else colors.primaryText)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            if (tile.badge.isNotBlank()) {
                topLine.addView(TextView(activity).apply {
                    text = tile.badge
                    textSize = 10f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(colors.accentText)
                    background = GradientDrawable().apply {
                        setColor(colors.accentBadge)
                        cornerRadius = dp(activity, 6).toFloat()
                    }
                    setPadding(dp(activity, 6), dp(activity, 2), dp(activity, 6), dp(activity, 2))
                })
            }
            addView(topLine)

            addView(TileSubtitleView(activity, tile.subtitle).apply {
                textSize = 11f
                setTextColor(colors.secondaryText)
                setPadding(0, dp(activity, 4), 0, 0)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
        }
    }

    private fun rippleDrawable(content: Drawable, rippleColor: Int, radiusPx: Float): RippleDrawable {
        val mask = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = radiusPx
        }
        return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
    }

    private class MaxHeightNestedScrollView(
        context: Context,
        private val maxHeightPx: Int,
    ) : NestedScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val boundedSpec = if (maxHeightPx > 0) {
                MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
            } else {
                heightMeasureSpec
            }
            super.onMeasure(widthMeasureSpec, boundedSpec)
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
}
