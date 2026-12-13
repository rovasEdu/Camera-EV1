package com.example.hardware

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Categorized failure reasons returned by [CommandExecutor].
 */
enum class ExecutionErrorReason {
    SU_BINARY_MISSING,
    ROOT_DENIED,
    INVALID_INPUT,
    TIMEOUT,
    COMMAND_FAILED,
    PARSE_ERROR,
    EXCEPTION
}

/**
 * Typed result wrapper for shell command chains and hardware inspections.
 */
sealed class ExecutionOutcome<out T> {
    data class Success<T>(
        val data: T,
        val rawOutput: String,
        val durationMs: Long,
        val warnings: List<String> = emptyList()
    ) : ExecutionOutcome<T>()

    data class Failure(
        val reason: ExecutionErrorReason,
        val message: String,
        val exitCode: Int = -1,
        val stderr: String = "",
        val partialOutput: String = ""
    ) : ExecutionOutcome<Nothing>()

    val isSuccess: Boolean
        get() = this is Success
}

/**
 * Single step inside a multi-command execution chain.
 */
data class ChainStep(
    val id: String,
    val command: String,
    val required: Boolean = true,
    val timeoutMs: Long = RootShellManager.DEFAULT_TIMEOUT_MS
)

/**
 * Result of executing one [ChainStep].
 */
data class ChainStepResult(
    val id: String,
    val command: String,
    val result: ShellCommandResult,
    val succeeded: Boolean
)

/**
 * Aggregated result of executing a sequential [ChainStep] pipeline.
 */
data class CommandChainReport(
    val steps: List<ChainStepResult>,
    val allRequiredSucceeded: Boolean,
    val abortedAtStepId: String? = null
)

/**
 * Parsed representation of a single readable kernel sysfs node (e.g. under `/sys/class/camera/`).
 */
data class CameraSensorSysfsEntry(
    val path: String,
    val nodeName: String,
    val rawValue: String,
    val parsedKeyValues: Map<String, String>
)

/**
 * Aggregated camera sensor hardware report parsed from `/sys/class/camera/` (or custom sysfs root).
 */
data class CameraSysfsReport(
    val basePath: String,
    val entries: List<CameraSensorSysfsEntry>,
    val sensorParameters: Map<String, String>,
    val detectedSensors: List<String>
)

/**
 * Singleton orchestrator encapsulating [RootShellManager] to execute complex superuser
 * command chains (such as inspecting `/sys/class/camera/` sysfs nodes for sensor parameters)
 * with structured error handling and deterministic output parsing.
 */
object CommandExecutor {

    private const val NODE_START_PREFIX = "<<<NODE:"
    private const val NODE_START_SUFFIX = ">>>"
    private const val NODE_END_MARKER = "<<<END>>>"
    private const val NODE_ERR_PREFIX = "<<<ERR:"

    const val DEFAULT_CAMERA_SYSFS_PATH = "/sys/class/camera"

    @Volatile
    private var shellManager: RootShellManager = RootShellManager.shared

    @Volatile
    private var allowedSysfsPrefixes: Set<String> = setOf("/sys/", "/proc/")

    /**
     * Replaces the underlying [RootShellManager] instance (useful for custom search paths or tests).
     */
    fun configure(
        manager: RootShellManager,
        allowedPrefixes: Set<String> = setOf("/sys/", "/proc/")
    ) {
        shellManager = manager
        allowedSysfsPrefixes = allowedPrefixes
    }

    /**
     * Restores the shared [RootShellManager] instance and strict `/sys/`, `/proc/` path rules.
     */
    fun reset() {
        shellManager = RootShellManager.shared
        allowedSysfsPrefixes = setOf("/sys/", "/proc/")
    }

    /**
     * Returns the currently configured [RootShellManager].
     */
    fun currentShellManager(): RootShellManager = shellManager

    /**
     * Checks whether the `su` binary is available on the device.
     */
    fun isSuAvailable(forceRefresh: Boolean = false): Boolean =
        shellManager.isSuBinaryPresent(forceRefresh = forceRefresh)

    /**
     * Executes a single command and wraps the result in a typed [ExecutionOutcome] using [parser].
     */
    suspend fun <T> executeAndParse(
        command: String,
        useRoot: Boolean = true,
        timeoutMs: Long = RootShellManager.DEFAULT_TIMEOUT_MS,
        parser: (stdout: String) -> T
    ): ExecutionOutcome<T> = withContext(Dispatchers.IO) {
        if (command.isBlank()) {
            return@withContext ExecutionOutcome.Failure(
                reason = ExecutionErrorReason.INVALID_INPUT,
                message = "Command cannot be blank."
            )
        }
        if (useRoot && !shellManager.isSuBinaryPresent()) {
            return@withContext ExecutionOutcome.Failure(
                reason = ExecutionErrorReason.SU_BINARY_MISSING,
                message = "Superuser binary 'su' not found on device."
            )
        }

        val startMs = System.currentTimeMillis()
        val result = if (useRoot) {
            shellManager.executeRoot(command, timeoutMs = timeoutMs)
        } else {
            shellManager.executeShell(command, timeoutMs = timeoutMs)
        }
        val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)

        mapShellResult(result)?.let { return@withContext it }

        runCatching {
            val parsed = parser(result.stdout)
            ExecutionOutcome.Success(
                data = parsed,
                rawOutput = result.stdout,
                durationMs = elapsedMs
            )
        }.getOrElse { ex ->
            ExecutionOutcome.Failure(
                reason = ExecutionErrorReason.PARSE_ERROR,
                message = "Failed to parse command output: ${ex.message ?: ex.javaClass.simpleName}",
                exitCode = result.exitCode,
                stderr = result.stderr,
                partialOutput = result.stdout
            )
        }
    }

    /**
     * Executes an ordered chain of [ChainStep] commands sequentially, tracking every step's output
     * and optionally aborting on the first failed required step.
     */
    suspend fun executeChain(
        steps: List<ChainStep>,
        stopOnRequiredFailure: Boolean = true,
        useRoot: Boolean = true
    ): ExecutionOutcome<CommandChainReport> = withContext(Dispatchers.IO) {
        if (steps.isEmpty()) {
            return@withContext ExecutionOutcome.Failure(
                reason = ExecutionErrorReason.INVALID_INPUT,
                message = "Command chain must contain at least one step."
            )
        }
        if (steps.any { it.id.isBlank() || it.command.isBlank() }) {
            return@withContext ExecutionOutcome.Failure(
                reason = ExecutionErrorReason.INVALID_INPUT,
                message = "Every chain step must have a non-blank id and command."
            )
        }
        if (useRoot && !shellManager.isSuBinaryPresent()) {
            return@withContext ExecutionOutcome.Failure(
                reason = ExecutionErrorReason.SU_BINARY_MISSING,
                message = "Superuser binary 'su' not found on device."
            )
        }

        val startMs = System.currentTimeMillis()
        val stepResults = mutableListOf<ChainStepResult>()
        val warnings = mutableListOf<String>()
        val combinedStdout = StringBuilder()
        var abortedAt: String? = null
        var firstRequiredFailure: ChainStepResult? = null

        for (step in steps) {
            val res = if (useRoot) {
                shellManager.executeRoot(step.command, timeoutMs = step.timeoutMs)
            } else {
                shellManager.executeShell(step.command, timeoutMs = step.timeoutMs)
            }
            val succeeded = res.isSuccess
            val entry = ChainStepResult(
                id = step.id,
                command = step.command,
                result = res,
                succeeded = succeeded
            )
            stepResults += entry
            if (res.stdout.isNotBlank()) {
                if (combinedStdout.isNotEmpty()) combinedStdout.append('\n')
                combinedStdout.append('[').append(step.id).append("]\n").append(res.stdout.trimEnd())
            }

            if (!succeeded) {
                if (step.required) {
                    if (firstRequiredFailure == null) firstRequiredFailure = entry
                    if (stopOnRequiredFailure) {
                        abortedAt = step.id
                        break
                    }
                } else {
                    warnings += "Optional step '${step.id}' failed (exit=${res.exitCode}): ${res.stderr.ifBlank { "no stderr" }}"
                }
            }
        }

        val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
        val allRequiredOk = firstRequiredFailure == null
        val report = CommandChainReport(
            steps = stepResults,
            allRequiredSucceeded = allRequiredOk,
            abortedAtStepId = abortedAt
        )

        if (!allRequiredOk && stopOnRequiredFailure) {
            val failed = firstRequiredFailure!!
            val reason = classifyFailureReason(failed.result)
            return@withContext ExecutionOutcome.Failure(
                reason = reason,
                message = "Required step '${failed.id}' failed: ${failed.result.stderr.ifBlank { "exitCode=${failed.result.exitCode}" }}",
                exitCode = failed.result.exitCode,
                stderr = failed.result.stderr,
                partialOutput = combinedStdout.toString()
            )
        }

        ExecutionOutcome.Success(
            data = report,
            rawOutput = combinedStdout.toString(),
            durationMs = elapsedMs,
            warnings = warnings
        )
    }

    /**
     * Executes multiple root commands inside a single `su` process via stdin batching
     * and returns non-blank output lines.
     */
    suspend fun executeAtomicRootBatch(
        commands: List<String>,
        timeoutMs: Long = 5000L
    ): ExecutionOutcome<List<String>> = withContext(Dispatchers.IO) {
        val clean = commands.map { it.trim() }.filter { it.isNotEmpty() }
        if (clean.isEmpty()) {
            return@withContext ExecutionOutcome.Failure(
                reason = ExecutionErrorReason.INVALID_INPUT,
                message = "Batch command list cannot be empty."
            )
        }
        if (!shellManager.isSuBinaryPresent()) {
            return@withContext ExecutionOutcome.Failure(
                reason = ExecutionErrorReason.SU_BINARY_MISSING,
                message = "Superuser binary 'su' not found on device."
            )
        }

        val startMs = System.currentTimeMillis()
        val res = shellManager.executeRootBatch(clean, timeoutMs = timeoutMs)
        val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)

        mapShellResult(res)?.let { return@withContext it }

        val lines = res.stdout.lineSequence()
            .map { it.trimEnd() }
            .filter { it.isNotBlank() }
            .toList()

        ExecutionOutcome.Success(
            data = lines,
            rawOutput = res.stdout,
            durationMs = elapsedMs
        )
    }

    /**
     * Scans a camera sysfs tree (default `/sys/class/camera`) in a single superuser command chain,
     * reads readable sensor parameter files with unambiguous delimiters, and parses structured
     * sensor parameters and detected camera module descriptors.
     */
    suspend fun inspectCameraSysfs(
        basePath: String = DEFAULT_CAMERA_SYSFS_PATH,
        maxDepth: Int = 3,
        maxNodes: Int = 64,
        timeoutMs: Long = 4000L
    ): ExecutionOutcome<CameraSysfsReport> = withContext(Dispatchers.IO) {
        val normalizedBase = basePath.trimEnd('/').ifBlank { DEFAULT_CAMERA_SYSFS_PATH }
        if (!isAllowedSysfsInspectPath(normalizedBase)) {
            return@withContext ExecutionOutcome.Failure(
                reason = ExecutionErrorReason.INVALID_INPUT,
                message = "Invalid camera sysfs base path: $basePath"
            )
        }
        if (!shellManager.isSuBinaryPresent()) {
            return@withContext ExecutionOutcome.Failure(
                reason = ExecutionErrorReason.SU_BINARY_MISSING,
                message = "Superuser binary 'su' not found on device."
            )
        }

        val safeDepth = maxDepth.coerceIn(1, 5)
        val safeMaxNodes = maxNodes.coerceIn(1, 256)
        val quotedBase = RootShellManager.shellQuote(normalizedBase)

        // Complex single-shell command chain:
        // 1. Verify directory existence
        // 2. Discover candidate readable sysfs files (up to maxDepth, capped at maxNodes)
        // 3. Emit sentinel-delimited node contents so multi-line files parse cleanly
        val commandChain = buildString {
            append("if [ ! -d ").append(quotedBase).append(" ]; then ")
            append("printf '%s\\n' '${NODE_ERR_PREFIX}DIR_NOT_FOUND>>>'; exit 2; fi; ")
            append("count=0; ")
            append("find ").append(quotedBase)
            append(" -maxdepth ").append(safeDepth)
            append(" \\( -type f -o -type l \\) 2>/dev/null | sort | while IFS= read -r f; do ")
            append("if [ \"\$count\" -ge ").append(safeMaxNodes).append(" ]; then break; fi; ")
            append("if [ -r \"\$f\" ] && [ ! -d \"\$f\" ]; then ")
            append("printf '${NODE_START_PREFIX}%s${NODE_START_SUFFIX}\\n' \"\$f\"; ")
            append("head -c 4096 \"\$f\" 2>/dev/null || printf '${NODE_ERR_PREFIX}READ_FAILED>>>'; ")
            append("printf '\\n${NODE_END_MARKER}\\n'; ")
            append("count=\$((count + 1)); ")
            append("fi; ")
            append("done")
        }

        val startMs = System.currentTimeMillis()
        val res = shellManager.executeRoot(commandChain, timeoutMs = timeoutMs)
        val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)

        if (res.stdout.contains("${NODE_ERR_PREFIX}DIR_NOT_FOUND>>>")) {
            return@withContext ExecutionOutcome.Failure(
                reason = ExecutionErrorReason.COMMAND_FAILED,
                message = "Camera sysfs directory does not exist: $normalizedBase",
                exitCode = res.exitCode,
                stderr = res.stderr,
                partialOutput = res.stdout
            )
        }

        mapShellResult(res)?.let { return@withContext it }

        val (entries, parseWarnings) = parseDelimitedSysfsOutput(res.stdout)
        val sensorParams = LinkedHashMap<String, String>()
        val detectedSensors = LinkedHashSet<String>()

        for (entry in entries) {
            if (entry.parsedKeyValues.isNotEmpty()) {
                entry.parsedKeyValues.forEach { (k, v) ->
                    sensorParams["${entry.nodeName}.$k"] = v
                    if (isSensorIdentityKey(k) && v.isNotBlank()) {
                        detectedSensors += v
                    }
                }
            } else if (entry.rawValue.isNotBlank()) {
                sensorParams[entry.nodeName] = entry.rawValue
                if (isSensorIdentityKey(entry.nodeName)) {
                    detectedSensors += entry.rawValue
                }
            }
        }

        ExecutionOutcome.Success(
            data = CameraSysfsReport(
                basePath = normalizedBase,
                entries = entries,
                sensorParameters = sensorParams,
                detectedSensors = detectedSensors.toList()
            ),
            rawOutput = res.stdout,
            durationMs = elapsedMs,
            warnings = parseWarnings
        )
    }

    /**
     * Reads an explicit list of sysfs/proc sensor parameter files in a single root command chain,
     * returning a map of `path -> trimmedValue` and reporting unreadable nodes as warnings.
     */
    suspend fun readCameraSensorParameters(
        nodePaths: List<String>,
        timeoutMs: Long = 3000L
    ): ExecutionOutcome<Map<String, String>> = withContext(Dispatchers.IO) {
        if (nodePaths.isEmpty()) {
            return@withContext ExecutionOutcome.Failure(
                reason = ExecutionErrorReason.INVALID_INPUT,
                message = "Node path list cannot be empty."
            )
        }
        val invalidPaths = nodePaths.filterNot { isAllowedSysfsInspectPath(it) }
        if (invalidPaths.isNotEmpty()) {
            return@withContext ExecutionOutcome.Failure(
                reason = ExecutionErrorReason.INVALID_INPUT,
                message = "Invalid sysfs/proc paths: ${invalidPaths.joinToString(", ")}"
            )
        }
        if (!shellManager.isSuBinaryPresent()) {
            return@withContext ExecutionOutcome.Failure(
                reason = ExecutionErrorReason.SU_BINARY_MISSING,
                message = "Superuser binary 'su' not found on device."
            )
        }

        val commandChain = nodePaths.joinToString("; ") { path ->
            val quoted = RootShellManager.shellQuote(path)
            "printf '${NODE_START_PREFIX}%s${NODE_START_SUFFIX}\\n' $quoted; " +
                "if [ -r $quoted ]; then head -c 4096 $quoted 2>/dev/null; else printf '${NODE_ERR_PREFIX}UNREADABLE>>>'; fi; " +
                "printf '\\n${NODE_END_MARKER}\\n'"
        }

        val startMs = System.currentTimeMillis()
        val res = shellManager.executeRoot(commandChain, timeoutMs = timeoutMs)
        val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)

        mapShellResult(res)?.let { return@withContext it }

        val (entries, warnings) = parseDelimitedSysfsOutput(res.stdout)
        val valuesByPath = LinkedHashMap<String, String>()
        entries.forEach { entry ->
            valuesByPath[entry.path] = entry.rawValue
        }

        ExecutionOutcome.Success(
            data = valuesByPath,
            rawOutput = res.stdout,
            durationMs = elapsedMs,
            warnings = warnings
        )
    }

    /**
     * Parses sentinel-delimited sysfs output (`<<<NODE:path>>> ... <<<END>>>`) into structured
     * [CameraSensorSysfsEntry] records plus any per-node read warnings.
     */
    fun parseDelimitedSysfsOutput(rawOutput: String): Pair<List<CameraSensorSysfsEntry>, List<String>> {
        val entries = mutableListOf<CameraSensorSysfsEntry>()
        val warnings = mutableListOf<String>()

        var currentPath: String? = null
        val currentContent = StringBuilder()

        fun flushNode() {
            val path = currentPath ?: return
            val raw = currentContent.toString().trim()
            currentPath = null
            currentContent.setLength(0)

            if (raw.contains("${NODE_ERR_PREFIX}UNREADABLE>>>") || raw.contains("${NODE_ERR_PREFIX}READ_FAILED>>>")) {
                warnings += "Unable to read node: $path"
                return
            }

            val nodeName = File(path).name.ifBlank { path.substringAfterLast('/') }
            val parsedKv = parseKeyValueLines(raw)
            entries += CameraSensorSysfsEntry(
                path = path,
                nodeName = nodeName,
                rawValue = raw,
                parsedKeyValues = parsedKv
            )
        }

        for (line in rawOutput.lineSequence()) {
            val trimmed = line.trim()
            when {
                trimmed.startsWith(NODE_START_PREFIX) && trimmed.endsWith(NODE_START_SUFFIX) -> {
                    flushNode()
                    currentPath = trimmed.removePrefix(NODE_START_PREFIX).removeSuffix(NODE_START_SUFFIX)
                }
                trimmed == NODE_END_MARKER -> {
                    flushNode()
                }
                currentPath != null -> {
                    if (currentContent.isNotEmpty()) currentContent.append('\n')
                    currentContent.append(line)
                }
            }
        }
        flushNode()

        return entries to warnings
    }

    /**
     * Parses `key=value`, `key: value`, or semicolon-delimited `K=V;K2=V2` lines commonly found
     * inside Android camera sensor sysfs files (e.g. `rear_caminfo`, `sensor_info`).
     */
    fun parseKeyValueLines(rawContent: String): Map<String, String> {
        if (rawContent.isBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()

        val tokens = rawContent.lineSequence()
            .flatMap { line ->
                // Split semicolon-separated sensor metadata like "ISP=QCOM;SENSOR=OV50X;DCG=1"
                if (line.contains(';') && line.contains('=')) {
                    line.splitToSequence(';')
                } else {
                    sequenceOf(line)
                }
            }

        for (token in tokens) {
            val trimmed = token.trim()
            if (trimmed.isEmpty()) continue

            val sepIdx = when {
                trimmed.indexOf('=') in 1 until trimmed.length -> trimmed.indexOf('=')
                trimmed.indexOf(':') in 1 until trimmed.length -> trimmed.indexOf(':')
                else -> -1
            }
            if (sepIdx > 0) {
                val key = trimmed.substring(0, sepIdx).trim()
                val value = trimmed.substring(sepIdx + 1).trim()
                if (key.isNotEmpty() && key.length <= 64 && !key.contains(' ')) {
                    result[key] = value
                }
            }
        }
        return result
    }

    private val SAFE_ABSOLUTE_PATH_REGEX = Regex("""^/[a-zA-Z0-9._/@:+-]+(?:/[a-zA-Z0-9._/@:+-]+)*$""")

    private fun isAllowedSysfsInspectPath(path: String): Boolean {
        if (path.isBlank() || path.contains("..")) return false
        if (!SAFE_ABSOLUTE_PATH_REGEX.matches(path)) return false
        return allowedSysfsPrefixes.any { prefix ->
            val normalizedPrefix = if (prefix.endsWith('/')) prefix else "$prefix/"
            path == normalizedPrefix.trimEnd('/') || path.startsWith(normalizedPrefix)
        }
    }

    private fun isSensorIdentityKey(key: String): Boolean {
        val lower = key.lowercase()
        return lower.contains("sensor") ||
            lower.contains("camtype") ||
            lower.contains("module") ||
            lower.contains("ic_name") ||
            lower.contains("model")
    }

    private fun mapShellResult(res: ShellCommandResult): ExecutionOutcome.Failure? {
        if (res.isSuccess) return null
        return ExecutionOutcome.Failure(
            reason = classifyFailureReason(res),
            message = res.stderr.ifBlank {
                if (res.timedOut) "Shell command timed out." else "Command failed with exit code ${res.exitCode}."
            },
            exitCode = res.exitCode,
            stderr = res.stderr,
            partialOutput = res.stdout
        )
    }

    private fun classifyFailureReason(res: ShellCommandResult): ExecutionErrorReason {
        val errLower = res.stderr.lowercase()
        return when {
            res.timedOut -> ExecutionErrorReason.TIMEOUT
            errLower.contains("não encontrado") || errLower.contains("not found") -> ExecutionErrorReason.SU_BINARY_MISSING
            errLower.contains("permission denied") || errLower.contains("denied") -> ExecutionErrorReason.ROOT_DENIED
            else -> ExecutionErrorReason.COMMAND_FAILED
        }
    }
}
