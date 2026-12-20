package dev.dubr1k.gigaam.ai

import org.junit.Test
import java.io.File

class AiPipelineTest {
    @Test fun pipeline() = pipelineChecks()
    @Test fun library() = checkLibrary(File("src/main/res").takeIf { it.isDirectory } ?: File("android/app/src/main/res"))
}