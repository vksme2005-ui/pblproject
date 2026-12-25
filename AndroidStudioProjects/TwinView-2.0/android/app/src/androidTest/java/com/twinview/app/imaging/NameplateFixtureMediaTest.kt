package com.twinview.app.imaging

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Not a check: publishes clearly labelled SYNTHETIC nameplate pictures to the emulator gallery
 * (Pictures/TwinView synthetic test plates) so the Identify Machine flow can be walked through
 * by hand. The values are invented test data, not real equipment. Run on an emulator only.
 */
@RunWith(AndroidJUnit4::class)
class NameplateFixtureMediaTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    private fun photo(lines: List<String>): Bitmap {
        val w = 1600; val h = 1200
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(70, 74, 80)) // machine housing
        val plate = Paint().apply { color = Color.rgb(226, 228, 222) }
        val left = 140f; val top = 180f; val right = w - 140f; val bottom = h - 180f
        c.drawRoundRect(left, top, right, bottom, 24f, 24f, plate)
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 10f; color = Color.DKGRAY }
        c.drawRoundRect(left + 20, top + 20, right - 20, bottom - 20, 16f, 16f, border)
        val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(150, 30, 30); textSize = 30f; typeface = Typeface.DEFAULT_BOLD }
        c.drawText("SYNTHETIC TEST PLATE - NOT REAL EQUIPMENT", left + 50, top + 70, small)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 58f; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
        lines.forEachIndexed { i, s -> c.drawText(s, left + 50, top + 170 + i * 95f, p) }
        return bmp
    }

    private fun publish(name: String, lines: List<String>) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/TwinView synthetic test plates")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        assertNotNull(uri)
        val bmp = photo(lines)
        ctx.contentResolver.openOutputStream(uri!!)!!.use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        bmp.recycle()
    }

    @Test fun publishSyntheticNameplatesToGallery() {
        assumeTrue("emulator only", Build.FINGERPRINT.contains("generic") || Build.PRODUCT.contains("sdk") || Build.HARDWARE.contains("ranchu"))
        publish("SYNTHETIC_TEST_PLATE_IEC.jpg", listOf(
            "SIEMENS",
            "3~ MOT. TYPE 1LE1003-1DB23",
            "SER. NO. TST2026-0001",
            "400 V  50 Hz  7.5 kW",
            "14.6 A  cos phi 0.83",
            "1460 rpm  IP55  Th.Cl. F",
            "IE3 91.0%",
        ))
        publish("SYNTHETIC_TEST_PLATE_NEMA.jpg", listOf(
            "MODEL EM3615T  SER 7F21A0093",
            "HP 5  VOLTS 230/460  AMPS 13.4/6.7",
            "RPM 1750  HZ 60  PH 3",
            "INSUL CLASS F  NEMA NOM EFF 89.5",
        ))
    }
}
