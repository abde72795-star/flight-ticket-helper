package eu.kanade.tachiyomi.ui.reader.ascent

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.util.Log
import java.io.Closeable

/**
 * Kotlin port of Ascent's p4p class.
 *
 * Source: Ascent_Engine_Extraction/source/p000_p4p.java.part01.txt
 * Original method: p4p.m32718f(int rowStart, int rowEnd, int width)
 *
 * Behaviour copied from Ascent:
 * 1. Retain the original encoded page bytes.
 * 2. Attempt BitmapRegionDecoder.decodeRegion(Rect(0, rowStart, width, rowEnd)).
 * 3. If the platform decoder returns extra rows above the requested interval,
 *    crop the exact requested interval out of the decoded bitmap.
 * 4. If region decoding is unavailable or returns an unusable region,
 *    lazily decode the whole source image once, retain it, and crop the row
 *    interval from that cached full bitmap.
 * 5. Recycle the region decoder and cached full bitmap on close().
 *
 * This deliberately preserves Ascent's full-bitmap fallback. It is not a
 * "region-only" decoder and does not promise lower peak memory on formats or
 * devices where decodeRegion fails.
 */
@Suppress("DEPRECATION")
internal class AscentPageRegionDecoder(
    private val encodedPage: ByteArray,
) : Closeable {

    private val regionDecoder: BitmapRegionDecoder? =
        try {
            BitmapRegionDecoder.newInstance(
                encodedPage,
                0,
                encodedPage.size,
                false,
            )
        } catch (_: Throwable) {
            null
        }

    private var decodedWholePage: Bitmap? = null

    private var loggedAdjustedRegion = false

    /**
     * Returns the requested vertical strip, or null if neither region decoding
     * nor the full-image fallback can produce it.
     *
     * The [rowEndExclusive] value is the bottom edge, matching Android Rect's
     * exclusive right/bottom convention and Ascent's original decode call.
     */
    fun decodeRows(
        rowStart: Int,
        rowEndExclusive: Int,
        requestedWidth: Int,
    ): Bitmap? {
        val requestedHeight = rowEndExclusive - rowStart

        val regionResult = try {
            regionDecoder?.decodeRegion(
                Rect(
                    0,
                    rowStart,
                    requestedWidth,
                    rowEndExclusive,
                ),
                BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                },
            )
        } catch (_: Throwable) {
            null
        }

        var region = regionResult

        if (region != null) {
            if (
                region.width != requestedWidth ||
                region.height != requestedHeight
            ) {
                var extraTopRows = region.height - requestedHeight

                if (extraTopRows < 0 || extraTopRows > rowStart) {
                    extraTopRows = -1
                }

                if (extraTopRows < 0 || region.width < requestedWidth) {
                    Log.w(
                        TAG,
                        "rows $rowStart..$rowEndExclusive came back " +
                            "${region.width}x${region.height}: cut from the whole page",
                    )
                    region.recycle()
                    region = null
                } else {
                    if (!loggedAdjustedRegion) {
                        loggedAdjustedRegion = true
                        Log.i(
                            TAG,
                            "rows $rowStart..$rowEndExclusive came back from row " +
                                "${rowStart - extraTopRows}: cut to the rows asked for",
                        )
                    }

                    val cropped = try {
                        Bitmap.createBitmap(
                            region,
                            0,
                            extraTopRows,
                            requestedWidth,
                            requestedHeight,
                        )
                    } catch (_: OutOfMemoryError) {
                        null
                    }

                    if (cropped !== region) {
                        region.recycle()
                    }

                    region = cropped
                }
            }

            if (region != null) {
                return region
            }
        }

        var fullPage = decodedWholePage

        if (fullPage == null) {
            fullPage = try {
                BitmapFactory.decodeByteArray(
                    encodedPage,
                    0,
                    encodedPage.size,
                )
            } catch (_: Throwable) {
                null
            }

            if (fullPage != null) {
                decodedWholePage = fullPage
            } else {
                return null
            }
        }

        if (
            rowEndExclusive > fullPage.height ||
            requestedWidth > fullPage.width
        ) {
            return null
        }

        return try {
            Bitmap.createBitmap(
                fullPage,
                0,
                rowStart,
                requestedWidth,
                requestedHeight,
            )
        } catch (_: Throwable) {
            null
        }
    }

    override fun close() {
        try {
            regionDecoder?.recycle()
        } catch (_: Throwable) {
            // Match Ascent's best-effort native decoder cleanup.
        }

        decodedWholePage?.recycle()
        decodedWholePage = null
    }

    private companion object {
        const val TAG = "PageTranslator"
    }
}
