package dev.dubr1k.gigaam.ai

import kotlinx.coroutines.runBlocking

internal fun pipelineChecks() = runBlocking {
    check(endpoint(" https://EXAMPLE.org/v1/ ") == "https://example.org/v1")
    for (bad in listOf("http://test", "https://key@evil", "https://evil?key", "https://test/#x",
        "https://test/a/../b", "https://test/%2f", "https://test\\@evil")) {
        check(runCatching { endpoint(bad) }.isFailure)
    }
    val source = "a\nbbb\nccc\n" + "🎤Привет ".repeat(900)
    check(splitTurns(source, 7).first() == "a\nbbb\n")
    for (size in 7..80) {
        val parts = splitTurns(source, size)
        check(parts.joinToString("") == source)
        check(parts.all { it.isNotEmpty() && it.toByteArray().size <= size && it.toByteArray().decodeToString() == it })
    }
    val model = AiModel("chat", 4096, 0.000001, 0.000002)
    val plan = Plan(source, "Summarize", model, true)
    check(plan.parts.size > 2 && plan.steps == 2 * plan.parts.size - 1)
    check(plan.cost()!! > 0 && plan.copy(model = AiModel("x")).cost() == null)
    val saved = mutableListOf<String>()
    val sent = mutableListOf<String>()
    suspend fun attempt(fail: Int) = plan.execute(saved.toList(), { saved.add(it) }) { sys, input, limit ->
        if (saved.size == fail) error("offline")
        check(sys.toByteArray().size + input.toByteArray().size + limit <= 4096)
        sent.add(input)
        "answer${sent.size}"
    }
    check(runCatching { attempt(plan.parts.size + 1) }.isFailure)
    check(saved.size == plan.parts.size + 1)
    check(attempt(-1) == "answer${plan.steps}")
    check(sent.size == plan.steps && sent.take(plan.parts.size) == plan.parts)
    check(sent.last().contains("answer"))
    val edit = plan.copy(merge = false)
    check(edit.execute(emptyList(), {}) { _, input, _ -> input }.replace("\n\n", "") == source.replace("\n\n", ""))
    check(runCatching { edit.execute(emptyList(), { error("saved blank") }) { _, _, _ -> " " } }.isFailure)
    println("Endpoint, Unicode, budgeting, merge and retry passed")
}