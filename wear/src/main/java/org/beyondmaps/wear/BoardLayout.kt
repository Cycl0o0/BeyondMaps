package org.beyondmaps.wear

import android.content.Context
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import androidx.wear.protolayout.DimensionBuilders
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.Box
import androidx.wear.protolayout.LayoutElementBuilders.Column
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.LayoutElementBuilders.Spacer
import androidx.wear.protolayout.LayoutElementBuilders.Text
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ModifiersBuilders.Modifiers
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.TileBuilders
import org.beyondmaps.link.WatchBoard
import org.beyondmaps.palette.WHITE
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.sqrt

/**
 * How the tile of departures is drawn: the head of the phone's widget on black, the stop, how far and when it was asked;
 * then a line each, its badge in its own color, where it goes and in how many minutes; a refresh disc on Fill. Each line is
 * as wide as the circle is where it stands.
 */
internal class BoardLayout(private val context: Context) {
    /** The theme, as it is when the tile is drawn. */
    private val shades get() = Look.shades

    fun tile(board: WatchBoard?, now: Long, asking: Boolean, device: DeviceParameters): TileBuilders.Tile {
        val moments = Departures.moments(board, now)
        val timeline = TimelineBuilders.Timeline.Builder()
        moments.forEachIndexed { i, start ->
            // Each minute its own counts; the last until the board is asked again.
            val end = moments.getOrNull(i + 1) ?: (start + 12 * 3_600_000L)
            timeline.addTimelineEntry(
                TimelineBuilders.TimelineEntry.Builder()
                    .setValidity(TimelineBuilders.TimeInterval.Builder().setStartMillis(if (i == 0) start - 60_000 else start).setEndMillis(end).build())
                    .setLayout(LayoutElementBuilders.Layout.Builder().setRoot(layout(board, start, asking, device)).build())
                    .build(),
            )
        }
        return TileBuilders.Tile.Builder()
            .setResourcesVersion(RESOURCES)
            .setTileTimeline(timeline.build())
            // Drawn again when the phone answers, not on a schedule: Transitous is run by volunteers.
            .setFreshnessIntervalMillis(0)
            .build()
    }

    fun resources(): ResourceBuilders.Resources = ResourceBuilders.Resources.Builder()
        .setVersion(RESOURCES)
        .addIdToImageMapping(
            REFRESH,
            ResourceBuilders.ImageResource.Builder()
                .setAndroidResourceByResId(ResourceBuilders.AndroidImageResourceByResId.Builder().setResourceId(R.drawable.ic_refresh).build())
                .build(),
        )
        .build()

    fun layout(board: WatchBoard?, at: Long, asking: Boolean, device: DeviceParameters): LayoutElement {
        val most = if (device.screenHeightDp >= 210) 4 else 3
        val rows = board?.let { Departures.rows(it, at, most, shades) }.orEmpty()
        val title = board?.stop ?: context.getString(if (board == null) R.string.tile_departures else R.string.departures_no_stop)
        val under = when {
            asking -> context.getString(R.string.departures_asking)
            board?.stop != null -> context.getString(R.string.departures_under, board.distance.orEmpty(), clock(board.made)).removePrefix(" · ")
            else -> null
        }
        val none = board?.stop != null && rows.isEmpty()

        // Where each part stands, the whole being centered: a round screen is narrow at the top and at the foot.
        val head = HEAD_TITLE + (if (under != null) HEAD_UNDER else 0f)
        val body = if (none) NONE else rows.size * ROW
        val total = head + GAP + body + GAP + REFRESH_BOX
        val top = (device.screenHeightDp - total) / 2
        val chord = { y: Float -> chord(device, y) }
        val headWidth = chord(top + 5f) - 10f
        val bodyTop = top + head + GAP
        val rowWidth = minOf(chord(bodyTop + 3f), chord(bodyTop + body - 3f)) - 12f

        val headColumn = Column.Builder()
            .setWidth(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            // The head opens the app.
            .setModifiers(Modifiers.Builder().setClickable(open()).build())
            .addContent(text(title, 15f, WHITE, bold = true, width = headWidth))
        if (under != null) headColumn.addContent(text(under, 12f, shades.soft, width = chord(top + HEAD_TITLE + 3f) - 12f))

        val column = Column.Builder()
            .setWidth(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(headColumn.build())
            .addContent(gap(GAP))
        if (none) column.addContent(text(context.getString(R.string.departures_none), 13f, shades.soft, lines = 2, width = rowWidth))
        for (row in rows) column.addContent(row(row, rowWidth))
        column.addContent(gap(GAP))
        column.addContent(refresh())
        return Box.Builder()
            .setWidth(expand())
            .setHeight(expand())
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(column.build())
            .build()
    }

    private fun row(r: Departures.Row, width: Float): LayoutElement {
        val wait = when (val w = r.wait) {
            Departures.Wait.Now -> context.getString(R.string.now)
            is Departures.Wait.Minutes -> context.getString(R.string.minutes, w.n)
            is Departures.Wait.At -> clock(w.millis)
        }
        val badge = Box.Builder()
            .setWidth(DimensionBuilders.WrappedDimensionProp.Builder().setMinimumSize(dp(24f)).build())
            .setHeight(dp(20f))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setModifiers(
                Modifiers.Builder()
                    .setBackground(ModifiersBuilders.Background.Builder().setColor(argb(r.ground)).setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(5f)).build()).build())
                    .setPadding(ModifiersBuilders.Padding.Builder().setStart(dp(5f)).setEnd(dp(5f)).build())
                    .build(),
            )
            .addContent(text(r.line, 12f, r.ink, bold = true))
            .build()
        val towards = Box.Builder()
            .setWidth(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_START)
            .addContent(text(r.towards, 13f, WHITE, align = LayoutElementBuilders.TEXT_ALIGN_START))
            .build()
        return LayoutElementBuilders.Row.Builder()
            .setWidth(dp(width))
            .setHeight(dp(ROW))
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(Modifiers.Builder().setSemantics(ModifiersBuilders.Semantics.Builder().setContentDescription("${r.line}, ${r.towards}, $wait").build()).build())
            .addContent(badge)
            .addContent(Spacer.Builder().setWidth(dp(6f)).build())
            .addContent(towards)
            .addContent(Spacer.Builder().setWidth(dp(4f)).build())
            .addContent(text(wait, 15f, WHITE, bold = true))
            .build()
    }

    /** The refresh disc, on Fill, its arrows in the accent as it is read at night. */
    private fun refresh(): LayoutElement {
        val icon = LayoutElementBuilders.Image.Builder()
            .setResourceId(REFRESH)
            .setWidth(dp(18f))
            .setHeight(dp(18f))
            .setColorFilter(LayoutElementBuilders.ColorFilter.Builder().setTint(argb(shades.tint)).build())
            .build()
        val disc = Box.Builder()
            .setWidth(dp(34f))
            .setHeight(dp(34f))
            .setModifiers(Modifiers.Builder().setBackground(ModifiersBuilders.Background.Builder().setColor(argb(shades.fill)).setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(17f)).build()).build()).build())
            .addContent(icon)
            .build()
        return Box.Builder()
            .setWidth(dp(48f))
            .setHeight(dp(REFRESH_BOX))
            .setModifiers(
                Modifiers.Builder()
                    .setClickable(ModifiersBuilders.Clickable.Builder().setId(REFRESH).setOnClick(ActionBuilders.LoadAction.Builder().build()).setMinimumClickableHeight(dp(48f)).build())
                    .setSemantics(ModifiersBuilders.Semantics.Builder().setContentDescription(context.getString(R.string.refresh)).build())
                    .build(),
            )
            .addContent(disc)
            .build()
    }

    private fun open() = ModifiersBuilders.Clickable.Builder()
        .setId("open")
        .setOnClick(
            ActionBuilders.LaunchAction.Builder()
                .setAndroidActivity(ActionBuilders.AndroidActivity.Builder().setPackageName(context.packageName).setClassName(MainActivity::class.java.name).build())
                .build(),
        )
        .build()

    private fun text(
        value: String,
        size: Float,
        color: Int,
        bold: Boolean = false,
        lines: Int = 1,
        align: Int = LayoutElementBuilders.TEXT_ALIGN_CENTER,
        width: Float? = null,
    ): LayoutElement {
        val text = Text.Builder()
            .setText(value)
            .setMaxLines(lines)
            .setMultilineAlignment(align)
            .setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE)
            .setFontStyle(
                LayoutElementBuilders.FontStyle.Builder()
                    .setSize(sp(size))
                    .setColor(argb(color))
                    .setWeight(if (bold) LayoutElementBuilders.FONT_WEIGHT_BOLD else LayoutElementBuilders.FONT_WEIGHT_NORMAL)
                    .build(),
            )
            .build()
        // A text is as wide as it needs: a box holds it within the circle.
        return if (width == null) text else Box.Builder().setWidth(dp(max(width, 40f))).addContent(text).build()
    }

    private fun gap(height: Float): LayoutElement = Spacer.Builder().setHeight(dp(height)).build()

    /** As the phone writes a time: 13:42, whatever the language. */
    private fun clock(millis: Long): String = SimpleDateFormat("HH:mm", Locale.ROOT).format(Date(millis))

    companion object {
        const val REFRESH = "refresh"
        private const val RESOURCES = "1"

        /** The heights of the parts, in dp: the line of the stop, the line under it, a line of departures, the refresh. */
        private const val HEAD_TITLE = 20f
        private const val HEAD_UNDER = 16f
        private const val ROW = 25f
        private const val NONE = 34f
        private const val GAP = 5f
        private const val REFRESH_BOX = 42f

        /** How wide the screen is [y] dp from its top. */
        fun chord(device: DeviceParameters, y: Float): Float {
            val w = device.screenWidthDp.toFloat()
            if (device.screenShape != DeviceParametersBuilders.SCREEN_SHAPE_ROUND) return w
            val r = w / 2
            val d = r - y
            return 2 * sqrt(max(0f, r * r - d * d))
        }
    }
}
