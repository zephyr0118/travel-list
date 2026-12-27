package com.example.tripexecutor.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** Scalable, tintable strokes shared by stations, route choices and the editor.
 * The icon and its hit area are independent so a compact glyph is still easy to tap. */
internal object JourneyIcons {
    private val ink=SolidColor(Color.Black)
    private fun icon(name:String,line:String="",solid:String="",weight:Float=2.25f):ImageVector {
        val v=ImageVector.Builder(name,24.dp,24.dp,24f,24f)
        if(line.isNotEmpty())v.addPath(
            pathData=PathParser().parsePathString(line).toNodes(),stroke=ink,
            strokeLineWidth=weight,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        if(solid.isNotEmpty())v.addPath(pathData=PathParser().parsePathString(solid).toNodes(),fill=ink)
        return v.build()
    }
    val train by lazy { icon("Rail",
        "M2 20H22 M7 5.5H14.3C18.2 5.5 21 8.7 21.9 12.2C22.4 14.2 21 15.5 19.1 15.5H6.3C3.9 15.5 2.1 14 2.1 11.7V10C2.1 7.3 4.2 5.5 7 5.5Z M11 5.7Q11.8 10 16.3 10H20.6") }
    val note by lazy { icon("EditNote",
        "M3.5 21H20.5 M4 16.8V13.4L14.3 3.1C16.7 0.7 20 4 17.6 6.4L7.2 16.8H4Z",weight=2.3f) }
    val add by lazy { icon("AddStop","M4 12H20 M12 4V20",weight=2.6f) }
    val route by lazy { icon("ChangeRoute",
        "M11 3.7H7C1.5 3.7 1.5 12 7 12H17C22.5 12 22.5 20.3 17 20.3H12 M15.4 3.7a2.1 2.1 0 1 0 4.2 0a2.1 2.1 0 1 0 -4.2 0 M4.4 20.3a2.1 2.1 0 1 0 4.2 0a2.1 2.1 0 1 0 -4.2 0",
        weight=2.65f) }
    val assistant by lazy { icon("TripAssistant",solid=
        "M0.2 12a3.1 3.1 0 1 0 6.2 0a3.1 3.1 0 1 0 -6.2 0 M17.6 12a3.1 3.1 0 1 0 6.2 0a3.1 3.1 0 1 0 -6.2 0 M10.1 7.4Q10.3 6.1 11.6 6.3L14.1 6.7Q15.3 6.9 15.1 8.3L13.8 16.9Q13.6 18.2 12.3 18L9.8 17.6Q8.6 17.4 8.8 16.1Z") }
    val reorder by lazy { icon("ReorderStop","M7.5 6.6L12 4.5L16.5 6.6 M3 12H21 M7.5 17.4L12 19.5L16.5 17.4") }
    val taxi by lazy { icon("HailTaxi",
        "M2 13.4Q1.9 9.1 5.3 9L7.6 8.6Q9.6 8.2 10.6 6.7 M5.3 9.3L4.5 15.2L2.1 21.3 M4.5 15.2Q7.6 15.5 7.6 21.2 M13.2 5.7H17.1Q19 5.7 19.5 7.3L21.9 13.1V21 M9.8 11.3H21 M10 19.3H21.8 M13 5.6V4.4Q13 3.6 13.8 3.6H15.6Q16.5 3.6 16.5 4.5V5.7",
        "M2.3 5.3a1.8 1.8 0 1 0 3.6 0a1.8 1.8 0 1 0 -3.6 0 M10.2 15.1a1.4 1.4 0 1 0 2.8 0a1.4 1.4 0 1 0 -2.8 0 M16.6 15.1a1.4 1.4 0 1 0 2.8 0a1.4 1.4 0 1 0 -2.8 0",2.05f) }
    val car by lazy { icon("Drive",
        "M2 11H22 M3 11L5.2 5.3Q5.7 4 7.4 4H16.6Q18.2 4 18.8 5.3L21 11V17H3Z M3 17V18Q3 20 5.2 20Q7.4 20 7.4 17 M21 17V18Q21 20 18.8 20Q16.6 20 16.6 17") }
    val bus by lazy { icon("CityBus",
        "M4 21V7Q4 3.4 7.8 3.4H16.2Q20 3.4 20 7V21 M4 13H20 M4 19.4H20 M2.1 7.8V10.7 M21.9 7.8V10.7",
        "M6.5 16.2a1.15 1.15 0 1 0 2.3 0a1.15 1.15 0 1 0 -2.3 0 M15.2 16.2a1.15 1.15 0 1 0 2.3 0a1.15 1.15 0 1 0 -2.3 0") }
    val walk by lazy { icon("Walk",
        "M4.4 12Q7.2 8.6 10.4 7.9L12.7 7.4Q14.6 10.8 19.3 12.1 M12.6 7.7L10.2 14.6Q15.6 16.3 16.5 21.7 M10.2 14.6L5 21.7",
        "M10.3 4a2.05 2.05 0 1 0 4.1 0a2.05 2.05 0 1 0 -4.1 0",2.5f) }
    val bike by lazy { icon("Bike",
        "M1.7 16a4 4 0 1 0 8 0a4 4 0 1 0 -8 0 M14.3 16a4 4 0 1 0 8 0a4 4 0 1 0 -8 0 M11.9 12.7Q9.3 9.8 12 6Q15.1 9.5 17.6 9.5",
        "M12.8 3.4a2 2 0 1 0 4 0a2 2 0 1 0 -4 0",2.3f) }
    val navigation by lazy { icon("Directions",
        "M4.3 9.7L18.2 3.2Q21 2 20.4 5L14.7 20.1Q13.8 22.2 12.8 20.1L10.2 13.6L4.6 11.9Q2 11.1 4.3 9.7Z") }
}
