package com.terrapaver.util

import net.fabricmc.loader.api.FabricLoader
import net.minecraft.server.MinecraftServer
import org.slf4j.LoggerFactory
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

object TerraPaverLog {
    private const val MAX_RING_LINES = 200
    private const val MAX_FILE_BYTES = 512L * 1024L // 512 KB cap per file (~1 MB max with 1 backup)
    private val slf4j = LoggerFactory.getLogger("TerraPaver")
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
    private val lock = Any()
    private val ring = ArrayDeque<String>(MAX_RING_LINES + 4)

    private fun logFile(): Path =
        FabricLoader.getInstance().gameDir.resolve("logs").resolve("terrapaver-diag.log")

    private fun prevLogFile(): Path =
        FabricLoader.getInstance().gameDir.resolve("logs").resolve("terrapaver-diag.prev.log")

    fun info(tag: String, msg: String) {
        record("INFO", tag, msg, null)
        slf4j.info("[$tag] $msg")
    }

    fun warn(tag: String, msg: String) {
        record("WARN", tag, msg, null)
        slf4j.warn("[$tag] $msg")
    }

    fun error(tag: String, msg: String, err: Throwable? = null) {
        record("ERROR", tag, msg, err)
        if (err != null) {
            slf4j.error("[$tag] $msg", err)
        } else {
            slf4j.error("[$tag] $msg")
        }
    }

    private fun record(level: String, tag: String, msg: String, err: Throwable?) {
        val ts = LocalDateTime.now().format(timeFmt)
        val sanitized = if (msg.length > 420) msg.substring(0, 420) + "..." else msg
        val line = "[$ts][$level][$tag] $sanitized"

        val extra = if (err != null) {
            val sw = StringWriter()
            err.printStackTrace(PrintWriter(sw))
            val traceLines = sw.toString().lines().take(12).joinToString(" | ")
            if (traceLines.length > 800) traceLines.substring(0, 800) + "..." else traceLines
        } else null

        synchronized(lock) {
            pushRing(line)
            if (extra != null) pushRing("  trace: $extra")

            try {
                val p = logFile()
                Files.createDirectories(p.parent)
                if (Files.exists(p) && Files.size(p) >= MAX_FILE_BYTES) {
                    Files.move(p, prevLogFile(), StandardCopyOption.REPLACE_EXISTING)
                }
                val out = buildString {
                    append(line).append('\n')
                    if (extra != null) append("  trace: ").append(extra).append('\n')
                }
                Files.writeString(
                    p,
                    out,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.APPEND
                )
            } catch (_: Exception) {
                // Never crash gameplay because of logging I/O
            }
        }
    }

    private fun pushRing(line: String) {
        if (ring.size >= MAX_RING_LINES) {
            ring.removeFirst()
        }
        ring.addLast(line)
    }

    fun recentLines(count: Int = 12): List<String> {
        synchronized(lock) {
            val n = count.coerceIn(1, MAX_RING_LINES)
            val skip = (ring.size - n).coerceAtLeast(0)
            return ring.drop(skip)
        }
    }

    fun dumpReport(server: MinecraftServer?): Path {
        val reportPath = FabricLoader.getInstance().gameDir.resolve("logs").resolve("terrapaver-diag-report.txt")
        val lines = synchronized(lock) { ring.toList() }
        val sb = StringBuilder(4096)
        sb.append("=== TerraPaver Diagnostic Report ===\n")
        sb.append("Generated: ").append(LocalDateTime.now()).append('\n')
        if (server != null) {
            sb.append("MC Version: ").append(server.serverVersion)
                .append(" | Players: ").append(server.playerCount)
                .append(" | Loaded Levels: ").append(server.allLevels.count())
                .append('\n')
        }
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
        val maxMb = rt.maxMemory() / (1024L * 1024L)
        sb.append("JVM Memory: ").append(usedMb).append(" MB / ").append(maxMb).append(" MB\n")
        sb.append("Ring Entries (max ").append(MAX_RING_LINES).append("): ").append(lines.size).append('\n')
        sb.append("------------------------------------\n")
        for (l in lines) sb.append(l).append('\n')

        try {
            Files.createDirectories(reportPath.parent)
            Files.writeString(reportPath, sb.toString())
        } catch (_: Exception) {
        }
        return reportPath
    }
}
