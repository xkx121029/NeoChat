package com.neochat.protocol.support

import com.neochat.protocol.Json
import com.neochat.protocol.JsonValue
import com.neochat.protocol.StreamConfig
import com.neochat.protocol.StreamEvent
import com.neochat.protocol.StreamProtocol
import com.neochat.protocol.StreamSession
import com.neochat.protocol.asObjOrNull
import com.neochat.protocol.boolOrNull
import com.neochat.protocol.field
import com.neochat.protocol.stringOrNull
import com.neochat.protocol.toJsonLines
import com.neochat.protocol.boolOrNull
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/** 直接读 `spec/conformance/samples/` 的样本（CASES.md §0 的输入形态）。 */
internal object SampleFiles {

    val root: Path by lazy { locate() }

    fun dir(case: String): Path = root.resolve(case)

    fun meta(case: String): JsonValue.Obj = read(Json.parse(text(dir(case).resolve("meta.json"))))

    fun stream(case: String): ByteArray = Files.readAllBytes(dir(case).resolve("stream.sse"))

    fun expectedLines(case: String): List<String> =
        text(dir(case).resolve("expected.jsonl")).lineSequence().filter { it.isNotBlank() }.toList()

    fun protocol(case: String): StreamProtocol = when (val wire = meta(case).field("protocol")?.stringOrNull()) {
        "anthropic" -> StreamProtocol.ANTHROPIC
        "gemini" -> StreamProtocol.GEMINI
        "openai", "openai_compatible", "openrouter", "responses" -> StreamProtocol.OPENAI_CHAT
        else -> error("unknown protocol $wire")
    }

    fun config(case: String): StreamConfig {
        val meta = meta(case)
        val provider = meta.field("provider")?.asObjOrNull()
        return StreamConfig(
            provider = provider?.field("name")?.stringOrNull(),
            model = provider?.field("model")?.stringOrNull(),
            cumulativeStream = meta.field("cumulative_stream")?.boolOrNull() ?: false,
            protocol = protocol(case),
        )
    }

    fun pattern(case: String): ChunkPattern = when (
        val raw = meta(case).field("chunk_pattern")?.stringOrNull() ?: "whole"
    ) {
        "whole" -> ChunkPattern.Whole
        "lines" -> ChunkPattern.Lines
        else -> when {
            raw.startsWith("bytes:") -> ChunkPattern.Bytes(raw.removePrefix("bytes:").toInt())
            raw.startsWith("fixed:") -> ChunkPattern.Bytes(raw.removePrefix("fixed:").toInt())
            raw.startsWith("random:") -> ChunkPattern.RandomSlices(raw.removePrefix("random:").toLong())
            else -> error("unknown chunk_pattern $raw")
        }
    }

    /** 按 meta.json 的切片方式喂入样本，返回事件序列。 */
    fun run(case: String, chunk: ChunkPattern = pattern(case)): RunResult {
        val session = StreamSession(config(case))
        slice(stream(case), chunk).forEach { piece -> session.feed(piece) }
        session.endOfStream()
        return RunResult(session.events(), session.trace.snapshot())
    }

    /**
     * 与 `expected.jsonl` 逐条比对。返回空串表示一致，否则返回差异描述。
     *
     * 允许的差异只有 CASES.md §0 列出的非确定性字段；`causes` / `raw` 的措辞差异
     * 由调用方显式打开（见各测试里的注释），不当成通行例外。
     */
    fun compare(
        events: List<StreamEvent>,
        expected: List<String>,
        dropFields: Set<String> = emptySet(),
    ): String {
        val actual = events.map { canonical(it.toJson(), dropFields) }
        val wanted = expected.map { canonical(Json.parse(it).asObjOrNull()!!, dropFields) }
        if (actual == wanted) return ""
        val report = StringBuilder()
        val size = maxOf(actual.size, wanted.size)
        for (index in 0 until size) {
            val left = actual.getOrNull(index)?.let { Json.write(it) } ?: "<missing>"
            val right = wanted.getOrNull(index)?.let { Json.write(it) } ?: "<missing>"
            if (left != right) report.append("  #$index actual=$left\n        expected=$right\n")
        }
        return report.toString()
    }

    /**
     * 事件序列的规范字节行：按 CASES.md §0 剔除 `trace_id` / `request_id` 后逐条序列化。
     * 两次运行的 `trace_id` 必然不同（UUIDv7），比对切包一致性时必须走这里而不是 `lines`。
     */
    fun canonicalLines(events: List<StreamEvent>, dropFields: Set<String> = emptySet()): List<String> =
        events.map { Json.write(canonical(it.toJson(), dropFields)) }

    private fun canonical(event: JsonValue.Obj, dropFields: Set<String>): JsonValue.Obj {
        val error = event.field("error")?.asObjOrNull() ?: return event
        val cleaned = error.fields
            .filterKeys { it != "trace_id" && it != "request_id" && it !in dropFields }
        val fields = LinkedHashMap(event.fields)
        fields["error"] = JsonValue.Obj(cleaned)
        return JsonValue.Obj(fields)
    }

    private fun read(value: JsonValue): JsonValue.Obj = value.asObjOrNull() ?: error("expected a JSON object")

    private fun text(path: Path): String = String(Files.readAllBytes(path), Charsets.UTF_8)

    private fun locate(): Path {
        var candidate: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (candidate != null) {
            val probe = candidate.resolve("spec").resolve("conformance").resolve("samples")
            if (Files.isDirectory(probe)) return probe
            candidate = candidate.parent
        }
        error("spec/conformance/samples not found above ${System.getProperty("user.dir")}")
    }
}

/** 事件序列 → JSON Lines（键排序），用于打印。 */
internal fun List<StreamEvent>.render(): String = toJsonLines().trimEnd()
