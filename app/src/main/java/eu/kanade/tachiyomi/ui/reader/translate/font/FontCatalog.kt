package eu.kanade.tachiyomi.ui.reader.translate.font

/**
 * Curated Arabic font library. Font binaries and OFL notices are fetched from the official
 * google/fonts repository; no third-party font mirror is used.
 */
data class FontCatalogEntry(
    val id: String,
    val name: String,
    val family: String,
    val style: String,
    val downloadUrl: String,
    val licenseUrl: String = "https://raw.githubusercontent.com/google/fonts/main/ofl/${id}/OFL.txt",
)

data class BundledFontAsset(
    val id: String,
    val name: String,
    val assetName: String,
    val downloadUrl: String,
)

object FontCatalog {
    val bundled = listOf(
        BundledFontAsset("builtin_cairoplay", "Cairo Play", "CairoPlay.ttf", "https://raw.githubusercontent.com/google/fonts/main/ofl/cairoplay/CairoPlay%5Bslnt%2Cwght%5D.ttf"),
        BundledFontAsset("builtin_firjar", "Firjar", "Firjar.ttf", "https://raw.githubusercontent.com/google/fonts/main/ofl/firjar/Firjar%5Bwdth%2Cwght%5D.ttf"),
        BundledFontAsset("builtin_lemonada", "Lemonada", "Lemonada.ttf", "https://raw.githubusercontent.com/google/fonts/main/ofl/lemonada/Lemonada%5Bwght%5D.ttf"),
        BundledFontAsset("builtin_notokufi", "Noto Kufi Arabic", "NotoKufiArabic.ttf", "https://raw.githubusercontent.com/google/fonts/main/ofl/notokufiarabic/NotoKufiArabic%5Bwght%5D.ttf"),
        BundledFontAsset("builtin_reemkufi", "Reem Kufi", "ReemKufi.ttf", "https://raw.githubusercontent.com/google/fonts/main/ofl/reemkufi/ReemKufi%5Bwght%5D.ttf"),
        BundledFontAsset("builtin_tajawal", "Tajawal", "Tajawal.ttf", "https://raw.githubusercontent.com/google/fonts/main/ofl/tajawal/Tajawal-Regular.ttf"),
        BundledFontAsset("builtin_zain", "Zain", "Zain.ttf", "https://raw.githubusercontent.com/google/fonts/main/ofl/zain/Zain-Regular.ttf"),
    )

    val entries = listOf(
        FontCatalogEntry("cairo", "Cairo", "كوفي حديث", "متوازن", "https://raw.githubusercontent.com/google/fonts/main/ofl/cairo/Cairo%5Bslnt%2Cwght%5D.ttf"),
        FontCatalogEntry("alexandria", "Alexandria", "هندسي", "واضح", "https://raw.githubusercontent.com/google/fonts/main/ofl/alexandria/Alexandria%5Bwght%5D.ttf"),
        FontCatalogEntry("amiri", "Amiri", "نسخي", "كلاسيكي", "https://raw.githubusercontent.com/google/fonts/main/ofl/amiri/Amiri-Regular.ttf"),
        FontCatalogEntry("changa", "Changa", "عرض", "عريض", "https://raw.githubusercontent.com/google/fonts/main/ofl/changa/Changa%5Bwght%5D.ttf"),
        FontCatalogEntry("elmessiri", "El Messiri", "عرض", "أنيق", "https://raw.githubusercontent.com/google/fonts/main/ofl/elmessiri/ElMessiri%5Bwght%5D.ttf"),
        FontCatalogEntry("harmattan", "Harmattan", "قراءة", "خفيف", "https://raw.githubusercontent.com/google/fonts/main/ofl/harmattan/Harmattan-Regular.ttf"),
        FontCatalogEntry("lalezar", "Lalezar", "عرض", "كوميك", "https://raw.githubusercontent.com/google/fonts/main/ofl/lalezar/Lalezar-Regular.ttf"),
        FontCatalogEntry("mada", "Mada", "Sans", "عملي", "https://raw.githubusercontent.com/google/fonts/main/ofl/mada/Mada%5Bwght%5D.ttf"),
        FontCatalogEntry("marhey", "Marhey", "عرض", "مرح", "https://raw.githubusercontent.com/google/fonts/main/ofl/marhey/Marhey%5Bwght%5D.ttf"),
        FontCatalogEntry("markazitext", "Markazi Text", "نسخي", "مريح", "https://raw.githubusercontent.com/google/fonts/main/ofl/markazitext/MarkaziText%5Bwght%5D.ttf"),
        FontCatalogEntry("notosansarabic", "Noto Sans Arabic", "Sans", "واسع التغطية", "https://raw.githubusercontent.com/google/fonts/main/ofl/notosansarabic/NotoSansArabic%5Bwdth%2Cwght%5D.ttf"),
        FontCatalogEntry("readexpro", "Readex Pro", "Sans", "حديث", "https://raw.githubusercontent.com/google/fonts/main/ofl/readexpro/ReadexPro%5BHEXP%2Cwght%5D.ttf"),
        FontCatalogEntry("rubik", "Rubik", "Sans", "مستدير", "https://raw.githubusercontent.com/google/fonts/main/ofl/rubik/Rubik%5Bwght%5D.ttf"),
        FontCatalogEntry("vazirmatn", "Vazirmatn", "Sans", "مقروء", "https://raw.githubusercontent.com/google/fonts/main/ofl/vazirmatn/Vazirmatn%5Bwght%5D.ttf"),
        FontCatalogEntry("scheherazadenew", "Scheherazade New", "نسخي", "تقليدي", "https://raw.githubusercontent.com/google/fonts/main/ofl/scheherazadenew/ScheherazadeNew-Regular.ttf"),
    )

    fun licenseUrlFor(entry: FontCatalogEntry) =
        "https://raw.githubusercontent.com/google/fonts/main/ofl/${entry.id}/OFL.txt"
}
