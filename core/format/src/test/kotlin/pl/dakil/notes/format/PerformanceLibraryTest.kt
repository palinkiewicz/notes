package pl.dakil.notes.format

import org.junit.Test
import pl.dakil.notes.model.BlendId
import pl.dakil.notes.model.BlockId
import pl.dakil.notes.model.ImageBlock
import pl.dakil.notes.model.Rect
import pl.dakil.notes.model.Stroke
import pl.dakil.notes.model.ToolId
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.sin

/** Opt-in fixture generator for a scratch emulator. Never writes into an existing library. */
class PerformanceLibraryTest {
    @Test
    fun `generate a mixed library for frame timing`() {
        val root = File(System.getenv("DAKNOTE_FIXTURES") ?: return)
        check(root.mkdirs())
        val photos = List(30) { page ->
            val image = BufferedImage(1200, 900, BufferedImage.TYPE_INT_RGB)
            for (y in 0 until 900) for (x in 0 until 1200) {
                image.setRGB(x, y, (x + page * 12) * 65536 + y * 256 + x / 5)
            }
            ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
        }
        fun write(name: String, pages: Int, columns: Int) {
            val priority = when (name) {
                "Dense" -> 3L
                "Stress" -> 2L
                else -> 0L
            }
            val note = DakNote.newNote(title = name, now = 1_755_100_000_000L + priority)
            val h = note.sheet.format.height
            val strokes = List(pages * 40 * columns) { i ->
                val x = 20f + (i % columns) * 420f / columns
                val y = (i / (40 * columns) + (i / columns % 40 + 1) / 42f) * h
                Stroke(ToolId.PEN, 0xff143268.toInt(), 1.2f, BlendId.NORMAL,
                    FloatArray(24) { x + (it / 24f + 0.18f * sin(it * 0.6f)) * 420f / columns },
                    FloatArray(24) { y + 4f * sin(it * 0.6f + i % 7) },
                    FloatArray(24) { 0.7f + 0.3f * sin(it * 0.3f) })
            }
            val ink = note.sheet.inkLayers().single().copy(strokes = strokes)
            val pictures = List(pages) { p ->
                val top = p * h + 40
                ImageBlock(BlockId("picture$p"), 0, Rect(450f, top, 570f, top + 90),
                    src = DakNote.mediaEntry("photo$p.jpg"), mimeType = "image/jpeg", bytes = photos[p])
            }
            File(root, "$name.daknote").outputStream().use {
                DakNoteWriter.write(note.copy(sheet = note.sheet.copy(blocks = pictures + ink)), it)
            }
        }
        repeat(50) { File(root, "Folder $it").mkdir() }
        repeat(223) {
            File(root, "Text $it.md").apply {
                writeText("# Lecture $it\n" + "Example paragraph ".repeat(30))
                check(setLastModified(1_750_000_000_000L))
            }
            write("Ink $it", 1, 15)
        }
        write("Stress", 30, 55)
        write("Dense", 10, 30)
        write("Empty", 0, 0)
        File(root, "Control").mkdir()
    }
}
