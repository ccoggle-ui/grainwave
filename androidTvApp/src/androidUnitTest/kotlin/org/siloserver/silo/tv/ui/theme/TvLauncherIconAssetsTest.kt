package org.siloserver.silo.tv.ui.theme

// GRAINWAVE-SEAM: Replaced deleted Silo PNG tests with Grainwave vector & Fire TV crop assertions (exceeds 15-line seam cap because 3 upstream tests read deleted Silo PNGs).
import java.io.File
import javax.imageio.ImageIO
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.w3c.dom.Element

class TvLauncherIconAssetsTest {

    @Test
    fun adaptiveIconUsesVectorForegroundBackgroundAndMonochrome() {
        val v26 = File("src/androidMain/res/mipmap-anydpi-v26/ic_launcher.xml").readText()
        val v33 = File("src/androidMain/res/mipmap-anydpi-v33/ic_launcher.xml").readText()
        assertTrue(v26.contains("""@drawable/ic_launcher_background""") && v26.contains("""@drawable/ic_launcher_foreground"""))
        assertTrue(v33.contains("""@drawable/ic_launcher_monochrome"""))

        val fgFile = File("src/androidMain/res/drawable/ic_launcher_foreground.xml")
        assertTrue(fgFile.readText().contains("#E0A526"))
        assertTrue(File("src/androidMain/res/drawable/ic_launcher_background.xml").readText().contains("#1C1F24"))
        assertTrue(File("src/androidMain/res/drawable/ic_launcher_monochrome.xml").readText().contains("#FFFFFF"))

        val maxRadius = parseXml(fgFile).childElements("path").flatMap { path ->
            pathPoints(path.androidAttr("pathData")).map { (x, y) -> hypot(x - 54.0, y - 54.0) }
        }.maxOrNull() ?: 0.0
        assertTrue(maxRadius in 1.0..33.0, "Adaptive foreground paths must fit inside 33dp safe zone radius: $maxRadius")
    }

    @Test
    fun legacyTvLauncherIconsAreOpaqueSquaresAtRequiredDensities() {
        val expected = mapOf(
            "mipmap-mdpi/ic_launcher.png" to 80,
            "mipmap-hdpi/ic_launcher.png" to 120,
            "mipmap-xhdpi/ic_launcher.png" to 160,
            "mipmap-xxhdpi/ic_launcher.png" to 240,
            "mipmap-xxxhdpi/ic_launcher.png" to 320,
        )

        expected.forEach { (path, size) ->
            val image = ImageIO.read(File("src/androidMain/res/$path"))
            assertEquals(size, image.width, path)
            assertEquals(size, image.height, path)
            assertFalse(image.colorModel.hasAlpha(), "$path must be opaque for legacy TV launchers.")
            assertEquals(255, image.alphaAt(0, 0), "$path top-left corner must be opaque.")
            assertEquals(255, image.alphaAt(size - 1, size - 1), "$path bottom-right corner must be opaque.")
        }
    }

    @Test
    fun legacyTvLauncherIconContainsCenteredColorSiloMark() {
        val icon = ImageIO.read(File("src/androidMain/res/mipmap-xxxhdpi/ic_launcher.png"))
        val accentPixels = buildList {
            for (y in 0 until icon.height) {
                for (x in 0 until icon.width) {
                    val rgb = icon.getRGB(x, y)
                    if (rgb.red() > 180 && rgb.red() > rgb.blue() * 1.15 && rgb.green() < 180) {
                        add(x to y)
                    }
                }
            }
        }

        assertTrue(accentPixels.size > icon.width * icon.height / 100)
        val averageX = accentPixels.sumOf { it.first }.toDouble() / accentPixels.size
        assertTrue(
            averageX in icon.width * 0.42..icon.width * 0.58,
            "Brand accent must remain centered: $averageX",
        )

        var nearWhitePixels = 0
        for (y in 0 until icon.height) {
            for (x in 0 until icon.width) {
                val rgb = icon.getRGB(x, y)
                if (rgb.red() > 230 && rgb.green() > 230 && rgb.blue() > 230) nearWhitePixels++
            }
        }
        assertTrue(
            nearWhitePixels < icon.width * icon.height / 50,
            "Square launcher icon must not bake in the white banner wordmark: $nearWhitePixels pixels",
        )
    }

    @Test
    fun tvBannerIsVectorAtRequired320x180Dimensions() {
        val banner = File("src/androidMain/res/drawable/tv_banner.xml").readText()
        assertTrue(banner.contains("""android:width="320dp"""") && banner.contains("""android:height="180dp""""))
        assertTrue(banner.contains("#1C1F24") && banner.contains("#E0A526") && banner.contains("#F4F5F7"))
        assertFalse(banner.contains("""fillType="evenOdd""""), "Wordmark contours overlap and require nonZero fill.")
    }

    @Test
    fun tvBannerKeepsColorMarkInsideTheFireTvSquareSafeArea() {
        val points = parseXml(File("src/androidMain/res/drawable/tv_banner.xml")).childElements("group").flatMap { g ->
            val tx = g.androidAttr("translateX").toDoubleOrNull() ?: 0.0
            val ty = g.androidAttr("translateY").toDoubleOrNull() ?: 0.0
            val sx = g.androidAttr("scaleX").toDoubleOrNull() ?: 1.0
            val sy = g.androidAttr("scaleY").toDoubleOrNull() ?: 1.0
            g.childElements("path").flatMap { p ->
                pathPoints(p.androidAttr("pathData")).map { (x, y) -> (tx + sx * x) to (ty + sy * y) }
            }
        }
        assertTrue(points.isNotEmpty(), "TV banner must contain foreground artwork groups.")
        val minX = points.minOf { it.first }
        val maxX = points.maxOf { it.first }
        val minY = points.minOf { it.second }
        val maxY = points.maxOf { it.second }
        assertTrue(minX >= 70.0 && maxX <= 250.0, "Banner artwork must fit inside Fire TV's centered square crop (70..250): $minX..$maxX")
        assertTrue(minY >= 0.0 && maxY <= 180.0, "Banner artwork must stay within 0..180 height: $minY..$maxY")
    }
}

private fun java.awt.image.BufferedImage.alphaAt(x: Int, y: Int): Int =
    if (colorModel.hasAlpha()) {
        (getRGB(x, y) ushr 24) and 0xff
    } else {
        255
    }

private fun Int.red(): Int = (this ushr 16) and 0xff

private fun Int.green(): Int = (this ushr 8) and 0xff

private fun Int.blue(): Int = this and 0xff

private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

private fun parseXml(file: File): Element =
    DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(file).documentElement

private fun Element.androidAttr(name: String): String = getAttributeNS(ANDROID_NS, name)

private fun Element.childElements(tag: String): List<Element> =
    (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }.filter { it.tagName == tag }

private fun pathPoints(pathData: String): List<Pair<Double, Double>> {
    val tokens = Regex("""[MLHVQCZmlhvqcz]|[-+]?(?:\d*\.\d+|\d+)""").findAll(pathData).map { it.value }.toList()
    val pts = mutableListOf<Pair<Double, Double>>()
    var i = 0; var cmd = ""; var cx = 0.0; var cy = 0.0; var sx = 0.0; var sy = 0.0
    while (i < tokens.size) {
        val t = tokens[i]
        if (t.length == 1 && t[0].isLetter()) { cmd = t; i++; if (cmd == "Z" || cmd == "z") { cx = sx; cy = sy }; continue }
        when (cmd) {
            "M", "L" -> { cx = tokens[i].toDouble(); cy = tokens[i + 1].toDouble(); i += 2; if (cmd == "M") { sx = cx; sy = cy; cmd = "L" }; pts.add(cx to cy) }
            "H" -> { cx = tokens[i++].toDouble(); pts.add(cx to cy) }
            "V" -> { cy = tokens[i++].toDouble(); pts.add(cx to cy) }
            "Q" -> { pts.add(tokens[i].toDouble() to tokens[i + 1].toDouble()); cx = tokens[i + 2].toDouble(); cy = tokens[i + 3].toDouble(); i += 4; pts.add(cx to cy) }
            "C" -> { pts.add(tokens[i].toDouble() to tokens[i + 1].toDouble()); pts.add(tokens[i + 2].toDouble() to tokens[i + 3].toDouble()); cx = tokens[i + 4].toDouble(); cy = tokens[i + 5].toDouble(); i += 6; pts.add(cx to cy) }
            else -> error("Unsupported SVG path command '$cmd' in pathData")
        }
    }
    return pts
}
