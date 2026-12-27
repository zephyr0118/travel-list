package com.example.tripexecutor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlin.math.min

/** Prefer full-size attribution. Break only between providers. If a single
 * provider would still overlap a touch target, size the label to its actual
 * space. The sources sheet remains available at the user's chosen type size. */
@Composable
internal fun MapCredit(
    source: String, caption: String, width: Float, onLayers: () -> Unit,
) {
    val density = LocalDensity.current
    val measure = rememberTextMeasurer()
    val normal = LocalTextStyle.current.copy(fontSize = 9.sp, lineHeight = 10.sp)
    val hasCaption = caption.isNotBlank()
    val (text, style) = remember(measure, normal, density, source, hasCaption, width) {
        val sources = source.split(" · ")
        val choices = buildList {
            add(source)
            if (sources.size > 2) add(sources.take(2).joinToString(" · ") + "\n" + sources.drop(2).joinToString(" · "))
            if (sources.size > 1) add(sources.joinToString("\n"))
        }
        with(density) {
            // Allow for the independent pixel rounding of outer paddings,
            // glyph advances and line metrics under a scaled Density.
            val w = (width.dp.toPx() - 4.dp.toPx()).coerceAtLeast(1f)
            val h = 43.dp.toPx()
            var best = source
            var fit = 0f
            for (choice in choices) {
                val size = measure.measure(if (hasCaption) "图\n" + choice else choice, normal).size
                val ratio = min(w / size.width.coerceAtLeast(1), h / size.height.coerceAtLeast(1))
                if (ratio > fit) {
                    best = choice
                    fit = ratio
                }
                if (fit >= 1f) break
            }
            var resolved = normal
            if (fit < 1f) {
                var factor = fit * .94f
                // Use the same scaled sp conversion and actual string that
                // Text will draw. Hinting at small sizes is not linear.
                repeat(5) {
                    resolved = normal.copy(
                        fontSize = (9.sp.toPx() * factor).toSp(),
                        lineHeight = (10.sp.toPx() * factor).toSp(), letterSpacing = 0.sp,
                    )
                    val size = measure.measure(if (hasCaption) "图\n" + best else best, resolved).size
                    if (size.width <= w && size.height <= h) return@with best to resolved
                    factor *= .90f
                }
            }
            best to resolved
        }
    }
    Column(Modifier.testTag("map-credit").clickable(onClickLabel = "地图图层与署名", onClick = onLayers)
        .background(C.surface.copy(.64f), RoundedCornerShape(3.dp)),
        horizontalAlignment = Alignment.CenterHorizontally) {
        if (hasCaption) Text(caption, style = style, color = Sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(text, Modifier.fillMaxWidth(), style = style, color = Sub,
            softWrap = false, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun MapFooter(
    width: Float, detail: Boolean, source: String, caption: String, onLayers: () -> Unit,
    modifier: Modifier = Modifier, extras: @Composable BoxScope.() -> Unit,
    notice: @Composable () -> Unit, controls: @Composable (Boolean) -> Unit,
) {
    val space = mapFooterSpace(width, LocalDensity.current.fontScale, detail)
    val scale = LocalDensity.current.fontScale
    // The centre gap can become narrower than a single provider's name
    // at large type. Give the full attribution a row below the controls.
    val stacked = space.ownRow || (scale > 1.3f && space.contentWidth(width) < scale * 90)
    val separate = stacked || space.contentWidth(width) < scale * 90
    val credit: @Composable () -> Unit = {
        MapCredit(source, caption, if (stacked) width - 12f else space.contentWidth(width), onLayers)
        Spacer(Modifier.height(1.dp))
    }
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth(), content = extras)
        if (separate) notice()
        if (stacked) {
            controls(space.compactSwitch)
            Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally) { credit() }
        } else {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                controls(space.compactSwitch)
                Column(Modifier.fillMaxWidth().padding(start = space.left.dp, end = space.right.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    if (!separate) notice()
                    credit()
                }
            }
        }
    }
}
