package com.example.hardware

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Structured output returned by [RootShellManager] shell invocations.
 */
data class ShellCommandResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean = false,
    val suBinaryPath: String? = null
) {
    val isSuccess: Boolean
        get() = exitCode == 0 && !timedOut
}

/**
 * Utility manager for executing superuser (`su`) and standard (`sh`) shell commands safely.
 *
 * Uses a single persistent interactive `su` session by default so Magisk/KernelSU only prompts
 * or displays a SuperUser toast **once** for the entire app lifecycle rather than on every
 * command or sysfs poll.
 */
class RootShellManager(
    private val extraSuSearchPaths: List<String> = emptyList(),
    private val includeStandardSuPaths: Boolean = true,
    private val enableShellFallbackLookup: Boolean = true,
    private val usePersistentSession: Boolean = true,
    private val systemPathProvider: () -> String? = { System.getenv("PATH") },
    private val processStarter: (List<String>) -> Process = { cmd ->
        ProcessBuilder(cmd).redirectErrorStream(false).start()
    }
) {
    companion object {
        const val DEFAULT_TIMEOUT_MS: Long = 3000L
        const val DEFAULT_MAX_OUTPUT_BYTES: Int = 512 * 1024

        private const val EOF_SENTINEL = "__PHOTON_SU_STREAM_EOF__"
        private val commandSequence = AtomicLong(0L)

        /**
         * Process-wide shared instance so RootHardwareBridge, CommandExecutor, SensorStateMonitor,
         * and diagnostics all reuse ONE single persistent `su` shell session (preventing repeated
         * Magisk "Superuser access granted" popups).
         */
        val shared: RootShellManager = RootShellManager()

        /** Standard Android binary locations for Magisk, KernelSU, APatch, and LineageOS `su`. */
        val STANDARD_SU_PATHS: List<String> = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/su/bin/su",
            "/vendor/bin/su",
            "/odm/bin/su",
            "/debug_ramdisk/su",
            "/apex/com.android.runtime/bin/su",
            "/data/local/su",
            "/data/local/bin/su",
            "/data/local/xbin/su"
        )

        private val SAFE_SYSFS_PATH_REGEX = Regex("""^/(sys|proc|dev)/[a-zA-Z0-9._/@:+-]+(?:/[a-zA-Z0-9._/@:+-]+)*$""")
        private val SAFE_PROP_KEY_REGEX = Regex("""^[a-zA-Z0-9._-]{1,128}$""")

        /**
         * Safely quotes an argument for POSIX `sh`/`su` using single quotes so metacharacters
         * cannot be interpreted by the shell.
         */
        fun shellQuote(value: String): String {
            return "'" + value.replace("'", "'\\''") + "'"
        }

        fun isValidHardwareNodePath(path: String): Boolean {
            return SAFE_SYSFS_PATH_REGEX.matches(path) && !path.contains("..")
        }

        fun isValidPropertyKey(key: String): Boolean {
            return SAFE_PROP_KEY_REGEX.matches(key)
        }
    }

    private class PersistentSuSession(
        val suPath: String,
        val process: Process
    ) {
        val writer = OutputStreamWriter(process.outputStream, StandardCharsets.UTF_8)
        val stdoutLines = LinkedBlockingQueue<String>()
        val stderrLines = LinkedBlockingQueue<String>()

        @Volatile
        var closed: Boolean = false

        private val stdoutThread = thread(start = true, isDaemon = true, name = "photon-su-stdout") {
            runCatching {
                BufferedReader(InputStreamReader(process.inputStream, StandardCharsets.UTF_8)).use { br ->
                    while (true) {
                        val line = br.readLine() ?: break
                        stdoutLines.offer(line)
                    }
                }
            }
            stdoutLines.offer(EOF_SENTINEL)
        }

        private val stderrThread = thread(start = true, isDaemon = true, name = "photon-su-stderr") {
            runCatching {
                BufferedReader(InputStreamReader(process.errorStream, StandardCharsets.UTF_8)).use { br ->
                    while (true) {
                        val line = br.readLine() ?: break
                        stderrLines.offer(line)
                    }
                }
            }
            stderrLines.offer(EOF_SENTINEL)
        }

        fun isAlive(): Boolean {
            if (closed) return false
            return runCatching { process.isAlive }.getOrDefault(false)
        }

        fun close() {
            if (closed) return
            closed = true
            runCatching {
                writer.write("exit\n")
                writer.flush()
            }
            runCatching { writer.close() }
            runCatching {
                if (!process.waitFor(200L, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly()
                }
            }.onFailure {
                runCatching { process.destroyForcibly() }
            }
            stdoutThread.interrupt()
            stderrThread.interrupt()
        }
    }

    @Volatile
    private var cachedSuBinaryPath: String? = null

    private val persistentLock = Any()

    @Volatile
    private var persistentSession: PersistentSuSession? = null

    /**
     * Closes any active persistent interactive `su` session cleanly.
     */
    fun closePersistentSession() {
        synchronized(persistentLock) {
            persistentSession?.close()
            persistentSession = null
        }
    }

    /**
     * Searches known Android root paths and `$PATH` directories for an executable `su` binary.
     * Falls back to POSIX `command -v su` / `which su` if filesystem visibility is restricted.
     */
    fun findSuBinaryPath(forceRefresh: Boolean = false): String? {
        if (!forceRefresh) {
            cachedSuBinaryPath?.let { cached ->
                val f = File(cached)
                if (f.exists() && f.isFile && f.canExecute()) return cached
            }
        }

        val candidates = LinkedHashSet<String>()
        candidates.addAll(extraSuSearchPaths)
        if (includeStandardSuPaths) {
            candidates.addAll(STANDARD_SU_PATHS)
        }

        systemPathProvider()?.split(File.pathSeparatorChar)
            ?.asSequence()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.forEach { dir ->
                candidates.add(File(dir, "su").path)
            }

        for (candidate in candidates) {
            val file = File(candidate)
            if (file.exists() && file.isFile && file.canExecute()) {
                cachedSuBinaryPath = file.absolutePath
                return file.absolutePath
            }
        }

        if (enableShellFallbackLookup) {
            val lookupRes = executeShellBlocking("command -v su 2>/dev/null || which su 2>/dev/null", timeoutMs = 1000L)
            val resolved = lookupRes.stdout.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.startsWith("/") && it.endsWith("/su") }

            if (resolved != null) {
                cachedSuBinaryPath = resolved
                return resolved
            }
        }

        cachedSuBinaryPath = null
        return null
    }

    /**
     * Quick check verifying whether a `su` binary is present on the device.
     */
    fun isSuBinaryPresent(forceRefresh: Boolean = false): Boolean {
        return findSuBinaryPath(forceRefresh = forceRefresh) != null
    }

    /**
     * Verifies both presence of the `su` binary and an active superuser grant (`uid=0`).
     */
    suspend fun isRootGranted(timeoutMs: Long = 2500L): Boolean = withContext(Dispatchers.IO) {
        if (!isSuBinaryPresent()) return@withContext false
        val idResult = executeRootBlocking("id", timeoutMs = timeoutMs)
        idResult.isSuccess && idResult.stdout.contains("uid=0")
    }

    /**
     * Queries the installed `su` binary version string (e.g. Magisk / KernelSU version).
     */
    suspend fun getSuVersion(timeoutMs: Long = 1500L): String? = withContext(Dispatchers.IO) {
        val suPath = findSuBinaryPath() ?: return@withContext null
        val res = runProcessBlocking(listOf(suPath, "-v"), timeoutMs = timeoutMs, suBinaryPath = suPath)
        res.stdout.trim().ifBlank { null }
    }

    /**
     * Executes a single command with superuser privileges on [Dispatchers.IO].
     * When [usePersistentSession] is true, reuses a single persistent `su` process to avoid
     * repeated Magisk SuperUser granted toast popups.
     */
    suspend fun executeRoot(
        command: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        maxOutputBytes: Int = DEFAULT_MAX_OUTPUT_BYTES
    ): ShellCommandResult = withContext(Dispatchers.IO) {
        executeRootBlocking(command = command, timeoutMs = timeoutMs, maxOutputBytes = maxOutputBytes)
    }

    /**
     * Blocking variant of [executeRoot] for callers already running on a background I/O thread.
     */
    fun executeRootBlocking(
        command: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        maxOutputBytes: Int = DEFAULT_MAX_OUTPUT_BYTES
    ): ShellCommandResult {
        if (command.isBlank()) {
            return ShellCommandResult(exitCode = -1, stdout = "", stderr = "Comando vazio")
        }
        val suPath = findSuBinaryPath()
            ?: return ShellCommandResult(
                exitCode = -1,
                stdout = "",
                stderr = "Binário 'su' não encontrado no dispositivo",
                suBinaryPath = null
            )

        if (usePersistentSession) {
            return executeOnPersistentSession(
                suPath = suPath,
                command = command,
                timeoutMs = timeoutMs,
                maxOutputBytes = maxOutputBytes
            )
        }

        return runProcessBlocking(
            commandArgs = listOf(suPath, "-c", command),
            timeoutMs = timeoutMs,
            maxOutputBytes = maxOutputBytes,
            suBinaryPath = suPath
        )
    }

    /**
     * Executes multiple commands sequentially inside the persistent `su` session (or a single
     * batched `su` process if persistent mode is disabled).
     */
    suspend fun executeRootBatch(
        commands: List<String>,
        timeoutMs: Long = 5000L,
        maxOutputBytes: Int = DEFAULT_MAX_OUTPUT_BYTES
    ): ShellCommandResult = withContext(Dispatchers.IO) {
        val cleanCommands = commands.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanCommands.isEmpty()) {
            return@withContext ShellCommandResult(exitCode = 0, stdout = "", stderr = "")
        }
        val suPath = findSuBinaryPath()
            ?: return@withContext ShellCommandResult(
                exitCode = -1,
                stdout = "",
                stderr = "Binário 'su' não encontrado no dispositivo",
                suBinaryPath = null
            )

        if (usePersistentSession) {
            return@withContext executeOnPersistentSession(
                suPath = suPath,
                command = cleanCommands.joinToString("\n"),
                timeoutMs = timeoutMs,
                maxOutputBytes = maxOutputBytes
            )
        }

        val script = buildString {
            cleanCommands.forEach { cmd ->
                append(cmd)
                append('\n')
            }
            append("exit\n")
        }

        runProcessBlocking(
            commandArgs = listOf(suPath),
            stdinPayload = script,
            timeoutMs = timeoutMs,
            maxOutputBytes = maxOutputBytes,
            suBinaryPath = suPath
        )
    }

    /**
     * Executes a non-privileged shell command (`sh -c <command>`) on [Dispatchers.IO].
     */
    suspend fun executeShell(
        command: String,
        timeoutMs: Long = 2000L,
        maxOutputBytes: Int = DEFAULT_MAX_OUTPUT_BYTES
    ): ShellCommandResult = withContext(Dispatchers.IO) {
        executeShellBlocking(command = command, timeoutMs = timeoutMs, maxOutputBytes = maxOutputBytes)
    }

    /**
     * Blocking variant of [executeShell].
     */
    fun executeShellBlocking(
        command: String,
        timeoutMs: Long = 2000L,
        maxOutputBytes: Int = DEFAULT_MAX_OUTPUT_BYTES
    ): ShellCommandResult {
        if (command.isBlank()) {
            return ShellCommandResult(exitCode = -1, stdout = "", stderr = "Comando vazio")
        }
        return runProcessBlocking(
            commandArgs = listOf("sh", "-c", command),
            timeoutMs = timeoutMs,
            maxOutputBytes = maxOutputBytes,
            suBinaryPath = null
        )
    }

    /**
     * Starts a persistent, unbuffered superuser [Process] (e.g. `cat /dev/input/event5` for the
     * physical optical ring evdev stream). The caller owns closing/destroying the returned [Process].
     */
    fun startRootProcess(command: String): Process? {
        if (command.isBlank()) return null
        val suPath = findSuBinaryPath() ?: return null
        return runCatching {
            processStarter(listOf(suPath, "-c", command))
        }.getOrNull()
    }

    /**
     * Safely reads a kernel `sysfs`, `proc`, or `dev` node using superuser privileges.
     */
    suspend fun readSysfsNode(path: String, timeoutMs: Long = 1500L): String? = withContext(Dispatchers.IO) {
        if (!isValidHardwareNodePath(path)) return@withContext null
        val res = executeRootBlocking("cat ${shellQuote(path)} 2>/dev/null", timeoutMs = timeoutMs)
        if (res.isSuccess) res.stdout.trim() else null
    }

    /**
     * Safely writes a value to a kernel `sysfs` or `proc` driver node using superuser privileges.
     */
    suspend fun writeSysfsNode(
        path: String,
        value: String,
        timeoutMs: Long = 1500L
    ): ShellCommandResult = withContext(Dispatchers.IO) {
        if (!isValidHardwareNodePath(path) || (!path.startsWith("/sys/") && !path.startsWith("/proc/"))) {
            return@withContext ShellCommandResult(
                exitCode = -1,
                stdout = "",
                stderr = "Caminho sysfs/proc inválido: $path"
            )
        }
        val cmd = "printf '%s' ${shellQuote(value)} > ${shellQuote(path)}"
        executeRootBlocking(cmd, timeoutMs = timeoutMs)
    }

    /**
     * Reads an Android system/vendor property via `getprop` (optionally elevated via `su`).
     */
    suspend fun getSystemProperty(
        key: String,
        useRoot: Boolean = true,
        timeoutMs: Long = 1500L
    ): String = withContext(Dispatchers.IO) {
        if (!isValidPropertyKey(key)) return@withContext ""
        val cmd = "getprop ${shellQuote(key)}"
        val res = if (useRoot) {
            executeRootBlocking(cmd, timeoutMs = timeoutMs)
        } else {
            executeShellBlocking(cmd, timeoutMs = timeoutMs)
        }
        res.stdout.trim()
    }

    /**
     * Updates an Android system/vendor property via root `setprop`.
     */
    suspend fun setSystemProperty(
        key: String,
        value: String,
        timeoutMs: Long = 2500L
    ): ShellCommandResult = withContext(Dispatchers.IO) {
        if (!isValidPropertyKey(key)) {
            return@withContext ShellCommandResult(
                exitCode = -1,
                stdout = "",
                stderr = "Chave de propriedade inválida: $key"
            )
        }
        executeRootBlocking("setprop ${shellQuote(key)} ${shellQuote(value)}", timeoutMs = timeoutMs)
    }

    private fun executeOnPersistentSession(
        suPath: String,
        command: String,
        timeoutMs: Long,
        maxOutputBytes: Int
    ): ShellCommandResult {
        synchronized(persistentLock) {
            val session = getOrCreatePersistentSessionLocked(suPath)
                ?: return ShellCommandResult(
                    exitCode = -1,
                    stdout = "",
                    stderr = "Não foi possível abrir sessão persistente su",
                    suBinaryPath = suPath
                )

            // Flush any stray stale lines before sending next command
            session.stdoutLines.clear()
            session.stderrLines.clear()

            val seq = commandSequence.incrementAndGet()
            val outMarkerPrefix = "__PHOTON_SU_END_${seq}:"
            val errMarker = "__PHOTON_SU_ERR_${seq}__"

            // Run inside a POSIX subshell `(...)` so commands containing `exit N` never kill the persistent su session.
            val payload = buildString {
                append("(\n")
                append(command)
                append("\n)\n")
                append("__photon_rc=\$?\n")
                append("printf '\\n").append(outMarkerPrefix).append("%d__\\n' \"\$__photon_rc\"\n")
                append("printf '\\n").append(errMarker).append("\\n' >&2\n")
            }

            val writeOk = runCatching {
                session.writer.write(payload)
                session.writer.flush()
                true
            }.getOrDefault(false)

            if (!writeOk) {
                resetPersistentSessionLocked()
                return ShellCommandResult(
                    exitCode = -1,
                    stdout = "",
                    stderr = "Sessão su encerrada ao enviar comando",
                    suBinaryPath = suPath
                )
            }

            val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceAtLeast(150L))
            val stdoutSb = StringBuilder()
            val stderrSb = StringBuilder()
            var exitCode: Int? = null
            var hitEof = false

            while (exitCode == null) {
                val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime())
                if (remainingMs <= 0L) {
                    drainAvailableStderr(session, stderrSb, errMarker, maxOutputBytes)
                    resetPersistentSessionLocked()
                    return ShellCommandResult(
                        exitCode = -1,
                        stdout = stdoutSb.toString(),
                        stderr = stderrSb.toString().ifBlank { "timeout" },
                        timedOut = true,
                        suBinaryPath = suPath
                    )
                }

                val line = runCatching {
                    session.stdoutLines.poll(remainingMs.coerceAtMost(250L), TimeUnit.MILLISECONDS)
                }.getOrNull() ?: continue

                if (line == EOF_SENTINEL) {
                    hitEof = true
                    break
                }

                val markerIdx = line.indexOf(outMarkerPrefix)
                if (markerIdx >= 0) {
                    if (markerIdx > 0 && stdoutSb.length < maxOutputBytes) {
                        if (stdoutSb.isNotEmpty()) stdoutSb.append('\n')
                        stdoutSb.append(line.substring(0, markerIdx))
                    }
                    val codeText = line.substring(markerIdx + outMarkerPrefix.length).substringBefore("__").trim()
                    exitCode = codeText.toIntOrNull() ?: 0
                } else if (stdoutSb.length < maxOutputBytes) {
                    if (stdoutSb.isNotEmpty()) stdoutSb.append('\n')
                    stdoutSb.append(line)
                }
            }

            if (hitEof) {
                drainAvailableStderr(session, stderrSb, errMarker, maxOutputBytes)
                val procExit = runCatching { session.process.exitValue() }.getOrDefault(13)
                resetPersistentSessionLocked()
                return ShellCommandResult(
                    exitCode = if (procExit == 0) -1 else procExit,
                    stdout = stdoutSb.toString(),
                    stderr = stderrSb.toString().ifBlank { "Permission denied" },
                    timedOut = false,
                    suBinaryPath = suPath
                )
            }

            // Collect matching stderr lines up to errMarker (brief bounded wait)
            val errDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(180L)
            while (true) {
                val remMs = TimeUnit.NANOSECONDS.toMillis(errDeadline - System.nanoTime())
                if (remMs <= 0L) break
                val errLine = runCatching {
                    session.stderrLines.poll(remMs.coerceAtMost(50L), TimeUnit.MILLISECONDS)
                }.getOrNull() ?: break
                if (errLine == EOF_SENTINEL || errLine.contains(errMarker)) break
                if (stderrSb.length < maxOutputBytes) {
                    if (stderrSb.isNotEmpty()) stderrSb.append('\n')
                    stderrSb.append(errLine)
                }
            }

            return ShellCommandResult(
                exitCode = exitCode ?: -1,
                stdout = stdoutSb.toString(),
                stderr = stderrSb.toString(),
                timedOut = false,
                suBinaryPath = suPath
            )
        }
    }

    private fun drainAvailableStderr(
        session: PersistentSuSession,
        target: StringBuilder,
        errMarker: String,
        maxBytes: Int
    ) {
        while (true) {
            val errLine = session.stderrLines.poll() ?: break
            if (errLine == EOF_SENTINEL || errLine.contains(errMarker)) break
            if (target.length < maxBytes) {
                if (target.isNotEmpty()) target.append('\n')
                target.append(errLine)
            }
        }
    }

    private fun getOrCreatePersistentSessionLocked(suPath: String): PersistentSuSession? {
        val existing = persistentSession
        if (existing != null && existing.suPath == suPath && existing.isAlive()) {
            return existing
        }
        resetPersistentSessionLocked()
        return runCatching {
            val proc = processStarter(listOf(suPath))
            PersistentSuSession(suPath = suPath, process = proc).also {
                persistentSession = it
            }
        }.getOrNull()
    }

    private fun resetPersistentSessionLocked() {
        persistentSession?.close()
        persistentSession = null
    }

    private fun runProcessBlocking(
        commandArgs: List<String>,
        stdinPayload: String? = null,
        timeoutMs: Long,
        maxOutputBytes: Int = DEFAULT_MAX_OUTPUT_BYTES,
        suBinaryPath: String?
    ): ShellCommandResult {
        var process: Process? = null
        return runCatching {
            val proc = processStarter(commandArgs)
            process = proc

            val stdoutBuffer = ByteArrayOutputStream()
            val stderrBuffer = ByteArrayOutputStream()

            val stdoutReader = thread(start = true, isDaemon = true, name = "root-shell-stdout") {
                drainStream(proc.inputStream, stdoutBuffer, maxOutputBytes)
            }
            val stderrReader = thread(start = true, isDaemon = true, name = "root-shell-stderr") {
                drainStream(proc.errorStream, stderrBuffer, maxOutputBytes)
            }

            if (stdinPayload != null) {
                runCatching {
                    proc.outputStream.use { os ->
                        os.write(stdinPayload.toByteArray(StandardCharsets.UTF_8))
                        os.flush()
                    }
                }
            } else {
                runCatching { proc.outputStream.close() }
            }

            val finished = proc.waitFor(timeoutMs.coerceAtLeast(100L), TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroyForcibly()
                stdoutReader.join(250L)
                stderrReader.join(250L)
                return ShellCommandResult(
                    exitCode = -1,
                    stdout = stdoutBuffer.toString(StandardCharsets.UTF_8.name()),
                    stderr = stderrBuffer.toString(StandardCharsets.UTF_8.name()).ifBlank { "timeout" },
                    timedOut = true,
                    suBinaryPath = suBinaryPath
                )
            }

            stdoutReader.join(500L)
            stderrReader.join(500L)

            ShellCommandResult(
                exitCode = proc.exitValue(),
                stdout = stdoutBuffer.toString(StandardCharsets.UTF_8.name()),
                stderr = stderrBuffer.toString(StandardCharsets.UTF_8.name()),
                timedOut = false,
                suBinaryPath = suBinaryPath
            )
        }.getOrElse { ex ->
            runCatching { process?.destroyForcibly() }
            ShellCommandResult(
                exitCode = -1,
                stdout = "",
                stderr = ex.message ?: "erro ao executar shell",
                timedOut = false,
                suBinaryPath = suBinaryPath
            )
        }
    }

    private fun drainStream(stream: InputStream, target: ByteArrayOutputStream, maxBytes: Int) {
        runCatching {
            stream.use { input ->
                val chunk = ByteArray(4096)
                var captured = 0
                while (true) {
                    val read = input.read(chunk)
                    if (read <= 0) break
                    if (captured < maxBytes) {
                        val toWrite = minOf(read, maxBytes - captured)
                        target.write(chunk, 0, toWrite)
                        captured += toWrite
                    }
                }
            }
        }
    }
}
