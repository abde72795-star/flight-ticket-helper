
package eu.kanade.tachiyomi.ui.reader.translate.ascent

internal class FakeInferenceSession(
    override val inputNames: Set<String> = setOf("input"),
) : AscentInferenceSession {
    override fun run(
        inputName: String,
        input: FloatArray,
        inputShape: LongArray,
    ): AscentInferenceTensor = error("Fake inference session must not execute in these tests")

    override fun close() = Unit
}
