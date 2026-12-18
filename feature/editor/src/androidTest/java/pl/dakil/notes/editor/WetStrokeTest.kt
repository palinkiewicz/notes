package pl.dakil.notes.editor

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.dakil.notes.ink.StrokeBuilder
import pl.dakil.notes.model.InputConfig
import pl.dakil.notes.model.PointerSample
import pl.dakil.notes.model.ToolSpec
import pl.dakil.notes.model.ToolType
import pl.dakil.notes.ui.sheet.StrokeRenderer

class WetStrokeTest {
    @Test
    fun incrementalPenMatchesCommittedPathEvenWhenTheBuilderIsReused() {
        val builder = StrokeBuilder()
        val renderer = StrokeRenderer()
        fun paint(wet: Boolean): ImageBitmap {
            val bitmap = ImageBitmap(256, 128)
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap), Size(256f, 128f)) {
                with(renderer) {
                    if (wet) drawWetStroke(builder, 1f) { it }
                    else drawStrokes(listOf(builder.finish(null)!!), 1f)
                }
            }
            return bitmap
        }
        repeat(2) { row ->
            fun at(i: Int) = PointerSample(
                x = 10f + i * 4f, y = 20f + row * 50f + (i % 5) * 6f,
                pressure = 1f, toolType = ToolType.STYLUS, timeMs = 8L * i,
            )
            builder.start(ToolSpec.PEN.copy(pressureInfluence = 0f, speedInfluence = 0f), InputConfig(), at(0))
            for (i in 1..50) {
                builder.add(at(i))
                if (builder.pointCount > 1 && (i <= 4 || i % 5 == 0)) {
                    assertTrue("row $row sample $i", paint(true).asAndroidBitmap().sameAs(paint(false).asAndroidBitmap()))
                }
            }
        }
    }
}
