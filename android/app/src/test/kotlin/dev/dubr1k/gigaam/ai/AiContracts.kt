package dev.dubr1k.gigaam.ai

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

internal fun checkLibrary(dir: File) {
    for (locale in listOf("values", "values-en")) {
        val file = File(dir, "$locale/ai.xml")
        check(file.isFile) { "Missing AI library: $file" }
        val arrays = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            .getElementsByTagName("string-array")
        check(arrays.length == 2)
        repeat(2) { index ->
            val items = (arrays.item(index) as org.w3c.dom.Element).getElementsByTagName("item")
            check(items.length == 10)
            check((0 until 10).map { items.item(it).textContent.trim() }.toSet().size == 10)
            if (index == 1) check("{language}" in items.item(9).textContent)
        }
    }
}

fun main() {
    checkLibrary(File("android/app/src/main/res"))
    pipelineChecks()
}