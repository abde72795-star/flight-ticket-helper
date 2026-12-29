package eu.kanade.tachiyomi.ui.browse.globalsearch

import eu.kanade.tachiyomi.ui.browse.source.globalsearch.group.LastChapterResolver
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.group.LastChapterResolver.Item
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.group.SearchGrouping
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.group.TitleNormalizer
import eu.kanade.tachiyomi.ui.browse.source.trust.SourceTrust
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga

// KMK -->
class LastChapterLogicTest {

    @Test
    fun `identical titles normalize equal`() {
        TitleNormalizer.normalize("One-Punch Man!") shouldBe TitleNormalizer.normalize("one punch  man")
        TitleNormalizer.normalize("Café") shouldBe TitleNormalizer.normalize("cafe")
    }

    @Test
    fun `similar titles stay different`() {
        (TitleNormalizer.normalize("Solo Leveling") == TitleNormalizer.normalize("Solo Leveling Ragnarok")) shouldBe false
        (TitleNormalizer.normalize("Title 2") == TitleNormalizer.normalize("Title")) shouldBe false
    }

    @Test
    fun `decimal chapter wins over base`() {
        val result = LastChapterResolver.resolve("X", listOf(Item("Chapter 10", 10f), Item("Chapter 10.5", 10.5f)))
        result?.label shouldBe "10.5"
    }

    @Test
    fun `unnumbered chapters fall back to name`() {
        val result = LastChapterResolver.resolve("X", listOf(Item("Special", -1f)))
        result?.label shouldBe "Special"
        result?.number shouldBe null
    }

    @Test
    fun `relevance keeps cross-source title variants and rejects unrelated titles`() {
        val query = TitleNormalizer.normalize("Maxed Out Leveling").split(' ').filter { it.isNotEmpty() }
        SearchGrouping.isRelevant(query, "Leveling Beyond the Max") shouldBe true
        SearchGrouping.isRelevant(query, "Maxed Out Newbie") shouldBe false
        SearchGrouping.isRelevant(query, "A Ghostly Song") shouldBe false
        SearchGrouping.isRelevant(query, "After the Insomnia Was Cured") shouldBe false
    }

    @Test
    fun `relevance allows title prefixes but rejects unrelated solo results`() {
        val tokens = TitleNormalizer.normalize("Solo Leveling").split(' ').filter { it.isNotEmpty() }
        SearchGrouping.isRelevant(tokens, "Solo Leveling: Ragnarok") shouldBe true
        SearchGrouping.isRelevant(tokens, "Solo Max-Level Newbie") shouldBe false
    }

    @Test
    fun `short single word searches remain filtered`() {
        val tokens = TitleNormalizer.normalize("X").split(' ').filter { it.isNotEmpty() }
        SearchGrouping.isRelevant(tokens, "X") shouldBe true
        SearchGrouping.isRelevant(tokens, "After Being Reborn") shouldBe false
    }

    @Test
    fun `search results discard unrelated titles returned by a source`() {
        val matching = Manga.create().copy(
            id = 1L,
            ogTitle = "Goblin's Ascent: From Goblin to God",
        )
        val unrelated = Manga.create().copy(
            id = 2L,
            ogTitle = "A Flowery Path for a Devastated",
        )

        SearchGrouping.filterRelevant(
            listOf(matching, unrelated),
            "Goblin's Ascent",
        ) shouldBe listOf(matching)
    }

    @Test
    fun `trust all keeps bulk exclusions untouched`() {
        val untrusted = setOf("1", "2", "3")
        SourceTrust.trust(untrusted, listOf(1L, 2L, 3L), excluded = setOf("2")) shouldBe setOf("2")
    }

    @Test
    fun `untrust adds and selectable skips excluded`() {
        SourceTrust.untrust(emptySet(), listOf(5L)) shouldBe setOf("5")
        SourceTrust.selectable(listOf(1L, 2L, 3L, 4L), excluded = setOf("2"), limit = 2) shouldBe setOf(1L, 3L)
        SourceTrust.isTrusted(7L, setOf("7")) shouldBe false
        SourceTrust.isTrusted(8L, setOf("7")) shouldBe true
    }

    @Test
    fun `empty list gives null`() {
        LastChapterResolver.resolve("X", emptyList()) shouldBe null
    }
}
// KMK <--
