package com.example.hardware

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * Robolectric test suite verifying [RootShellManager] and [CommandExecutor] against
 * mocked `/sys/class/camera/` file paths, permission denials, timeouts, and real shell output.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RootShellManagerTest {

    private lateinit var tempDir: File
    private lateinit var fakeSuBinary: File

    /**
     * Deterministic [Process] fake allowing tests to inspect exact command invocations
     * against `/sys/class/camera/` paths and simulate kernel permissions, stderr, and timeouts.
     */
    private class FakeShellProcess(
        private val stdoutText: String = "",
        private val stderrText: String = "",
        private val exitCodeValue: Int = 0,
        private val simulateTimeout: Boolean = false
    ) : Process() {
        private val stdinSink = ByteArrayOutputStream()
        private val stdoutStream = ByteArrayInputStream(stdoutText.toByteArray(StandardCharsets.UTF_8))
        private val stderrStream = ByteArrayInputStream(stderrText.toByteArray(StandardCharsets.UTF_8))

        @Volatile
        var destroyedForcibly: Boolean = false
            private set

        val capturedStdin: String
            get() = stdinSink.toString(StandardCharsets.UTF_8.name())

        override fun getOutputStream(): OutputStream = stdinSink
        override fun getInputStream(): InputStream = stdoutStream
        override fun getErrorStream(): InputStream = stderrStream

        override fun waitFor(): Int = exitCodeValue

        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = !simulateTimeout

        override fun exitValue(): Int = exitCodeValue

        override fun destroy() {
            destroyedForcibly = true
        }

        override fun destroyForcibly(): Process {
            destroyedForcibly = true
            return this
        }
    }

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("root_shell_manager_test").toFile()
        fakeSuBinary = File(tempDir, "su").apply {
            writeText(
                """
                #!/bin/sh
                if [ "$1" = "-c" ]; then
                  shift
                  exec /bin/sh -c "$1"
                fi
                exec /bin/sh
                """.trimIndent() + "\n"
            )
            setExecutable(true)
        }
    }

    @After
    fun tearDown() {
        CommandExecutor.reset()
        tempDir.deleteRecursively()
    }

    private fun createMockedManager(
        handler: (List<String>) -> Process
    ): RootShellManager = RootShellManager(
        extraSuSearchPaths = listOf(fakeSuBinary.absolutePath),
        includeStandardSuPaths = false,
        enableShellFallbackLookup = false,
        systemPathProvider = { tempDir.absolutePath },
        processStarter = handler,
        usePersistentSession = false
    )

    @Test
    fun `su binary detection and root grant verify granted, denied, and absent su states`() = runTest {
        // Verify Robolectric Android context is active
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertNotNull(context.packageName)

        // 1. Root granted (`id` returns uid=0)
        val grantedManager = createMockedManager { args ->
            assertEquals(fakeSuBinary.absolutePath, args[0])
            assertEquals("-c", args[1])
            assertEquals("id", args[2])
            FakeShellProcess(stdoutText = "uid=0(root) gid=0(root) context=u:r:magisk:s0\n", exitCodeValue = 0)
        }
        assertTrue(grantedManager.isSuBinaryPresent(forceRefresh = true))
        assertTrue(grantedManager.isRootGranted())

        // 2. `su` binary present, but superuser request denied by Magisk/user
        val deniedManager = createMockedManager {
            FakeShellProcess(stderrText = "Permission denied\n", exitCodeValue = 13)
        }
        assertTrue(deniedManager.isSuBinaryPresent(forceRefresh = true))
        assertFalse(deniedManager.isRootGranted())

        // 3. `su` binary missing on device
        val missingManager = RootShellManager(
            extraSuSearchPaths = emptyList(),
            includeStandardSuPaths = false,
            enableShellFallbackLookup = false,
            systemPathProvider = { "" }
        )
        assertFalse(missingManager.isSuBinaryPresent(forceRefresh = true))
        assertFalse(missingManager.isRootGranted())
    }

    @Test
    fun `readSysfsNode parses mocked sys_class_camera sensor files accurately`() = runTest {
        val mockedSysfsFiles = mapOf(
            "/sys/class/camera/rear/rear_caminfo" to "ISP=QCOM;SENSOR=OV50X;DCG=1;LOFIC=1\n",
            "/sys/class/camera/rear/dcg_lofic_mode" to "14bit_dcg_active\n",
            "/sys/class/camera/rear/sensor_temp" to "34200\n"
        )
        val invokedCommands = mutableListOf<String>()

        val manager = createMockedManager { args ->
            val cmd = args.getOrElse(2) { "" }
            invokedCommands += cmd
            val matched = mockedSysfsFiles.entries.firstOrNull { (path, _) ->
                cmd.contains(RootShellManager.shellQuote(path))
            }
            if (matched != null) {
                FakeShellProcess(stdoutText = matched.value, exitCodeValue = 0)
            } else {
                FakeShellProcess(stderrText = "cat: No such file or directory\n", exitCodeValue = 1)
            }
        }

        val camInfo = manager.readSysfsNode("/sys/class/camera/rear/rear_caminfo")
        val dcgMode = manager.readSysfsNode("/sys/class/camera/rear/dcg_lofic_mode")
        val temp = manager.readSysfsNode("/sys/class/camera/rear/sensor_temp")
        val missing = manager.readSysfsNode("/sys/class/camera/rear/nonexistent")

        assertEquals("ISP=QCOM;SENSOR=OV50X;DCG=1;LOFIC=1", camInfo)
        assertEquals("14bit_dcg_active", dcgMode)
        assertEquals("34200", temp)
        assertNull(missing)
        assertEquals(4, invokedCommands.size)
        assertTrue(invokedCommands[0].startsWith("cat '/sys/class/camera/rear/rear_caminfo'"))
    }

    @Test
    fun `executeRoot and readSysfsNode surface permission denied errors on restricted sys_class_camera paths`() = runTest {
        val restrictedPath = "/sys/class/camera/rear/otp_calibration"

        val manager = createMockedManager { args ->
            val cmd = args.getOrElse(2) { "" }
            if (cmd.contains(restrictedPath)) {
                FakeShellProcess(
                    stdoutText = "",
                    stderrText = "cat: $restrictedPath: Permission denied\n",
                    exitCodeValue = 1
                )
            } else {
                FakeShellProcess(stdoutText = "ok\n", exitCodeValue = 0)
            }
        }

        val rawRes = manager.executeRoot("cat ${RootShellManager.shellQuote(restrictedPath)}")
        assertFalse(rawRes.isSuccess)
        assertEquals(1, rawRes.exitCode)
        assertTrue(rawRes.stderr.contains("Permission denied"))
        assertEquals("", rawRes.stdout)
        assertEquals(fakeSuBinary.absolutePath, rawRes.suBinaryPath)

        val sysfsVal = manager.readSysfsNode(restrictedPath)
        assertNull(sysfsVal)
    }

    @Test
    fun `writeSysfsNode writes allowed sys_class_camera nodes and blocks read-only or unsafe paths`() = runTest {
        val writablePath = "/sys/class/camera/rear/dcg_enable"
        val readOnlyPath = "/sys/class/camera/rear/sensor_id"
        var executedCount = 0

        val manager = createMockedManager { args ->
            executedCount++
            val cmd = args.getOrElse(2) { "" }
            when {
                cmd.contains(writablePath) -> FakeShellProcess(stdoutText = "", exitCodeValue = 0)
                cmd.contains(readOnlyPath) -> FakeShellProcess(
                    stderrText = "sh: can't create $readOnlyPath: Permission denied\n",
                    exitCodeValue = 1
                )
                else -> FakeShellProcess(exitCodeValue = 1, stderrText = "unexpected command")
            }
        }

        // Valid writable camera sysfs node succeeds
        val okWrite = manager.writeSysfsNode(writablePath, "1")
        assertTrue(okWrite.isSuccess)
        assertEquals(0, okWrite.exitCode)

        // Read-only camera sysfs node reports permission failure cleanly
        val roWrite = manager.writeSysfsNode(readOnlyPath, "99")
        assertFalse(roWrite.isSuccess)
        assertEquals(1, roWrite.exitCode)
        assertTrue(roWrite.stderr.contains("Permission denied"))

        // Traversal and non-sysfs paths must be rejected before spawning any process
        val countBeforeBlocked = executedCount
        val traversalRes = manager.writeSysfsNode("/sys/class/camera/../../etc/passwd", "1")
        val nonSysfsRes = manager.writeSysfsNode("/data/local/tmp/camera_cfg", "1")
        val injectionRes = manager.writeSysfsNode("/sys/class/camera/rear/dcg_enable;id", "1")

        assertFalse(traversalRes.isSuccess)
        assertFalse(nonSysfsRes.isSuccess)
        assertFalse(injectionRes.isSuccess)
        assertEquals(countBeforeBlocked, executedCount)
    }

    @Test
    fun `CommandExecutor inspectCameraSysfs parses mocked sys_class_camera nodes and records unreadable warnings`() = runTest {
        val simulatedOutput = """
            <<<NODE:/sys/class/camera/rear/rear_caminfo>>>
            ISP=QCOM;SENSOR=OV50X;DCG=1;LOFIC=1
            <<<END>>>
            <<<NODE:/sys/class/camera/rear/cal_levels>>>
            white_level: 16383
            black_level: 1024
            <<<END>>>
            <<<NODE:/sys/class/camera/rear/dcg_enable>>>
            1
            <<<END>>>
            <<<NODE:/sys/class/camera/rear/secure_otp>>>
            <<<ERR:READ_FAILED>>>
            <<<END>>>
        """.trimIndent() + "\n"

        val manager = createMockedManager { args ->
            val cmd = args.getOrElse(2) { "" }
            assertTrue(cmd.contains("'/sys/class/camera'"))
            FakeShellProcess(stdoutText = simulatedOutput, exitCodeValue = 0)
        }
        CommandExecutor.configure(manager)

        val outcome = CommandExecutor.inspectCameraSysfs("/sys/class/camera")
        assertTrue(outcome is ExecutionOutcome.Success)

        val success = outcome as ExecutionOutcome.Success
        val report = success.data
        assertEquals("/sys/class/camera", report.basePath)
        assertEquals(3, report.entries.size)
        assertEquals("OV50X", report.sensorParameters["rear_caminfo.SENSOR"])
        assertEquals("1", report.sensorParameters["rear_caminfo.LOFIC"])
        assertEquals("16383", report.sensorParameters["cal_levels.white_level"])
        assertEquals("1024", report.sensorParameters["cal_levels.black_level"])
        assertEquals("1", report.sensorParameters["dcg_enable"])
        assertTrue(report.detectedSensors.contains("OV50X"))
        assertEquals(1, success.warnings.size)
        assertTrue(success.warnings[0].contains("/sys/class/camera/rear/secure_otp"))
    }

    @Test
    fun `CommandExecutor classifies permission denied and timeouts on sys_class_camera probes`() = runTest {
        // 1. Permission denied from su / SELinux
        val deniedManager = createMockedManager {
            FakeShellProcess(
                stderrText = "find: /sys/class/camera: Permission denied\n",
                exitCodeValue = 1
            )
        }
        CommandExecutor.configure(deniedManager)
        val deniedOutcome = CommandExecutor.inspectCameraSysfs("/sys/class/camera")
        assertTrue(deniedOutcome is ExecutionOutcome.Failure)
        val deniedFail = deniedOutcome as ExecutionOutcome.Failure
        assertEquals(ExecutionErrorReason.ROOT_DENIED, deniedFail.reason)
        assertEquals(1, deniedFail.exitCode)

        // 2. Hanging kernel driver read triggers timeout and forcibly destroys the process
        val hangingProc = FakeShellProcess(simulateTimeout = true)
        val timeoutManager = createMockedManager { hangingProc }
        CommandExecutor.configure(timeoutManager)

        val timeoutOutcome = CommandExecutor.readCameraSensorParameters(
            nodePaths = listOf("/sys/class/camera/rear/rear_caminfo"),
            timeoutMs = 150L
        )
        assertTrue(timeoutOutcome is ExecutionOutcome.Failure)
        val timeoutFail = timeoutOutcome as ExecutionOutcome.Failure
        assertEquals(ExecutionErrorReason.TIMEOUT, timeoutFail.reason)
        assertTrue(hangingProc.destroyedForcibly)
    }

    @Test
    fun `real ProcessBuilder execution reads mocked camera sysfs files and handles batch commands`() = runTest {
        val mockCamRoot = File(tempDir, "mock_sys_class_camera/rear").apply { mkdirs() }
        val infoFile = File(mockCamRoot, "rear_caminfo").apply {
            writeText("ISP=QCOM;SENSOR=OV50X;WHITE_LEVEL=16383\n")
        }
        val dcgFile = File(mockCamRoot, "dcg_enable").apply {
            writeText("1\n")
        }

        // Uses real ProcessBuilder with fakeSuBinary delegating to /bin/sh
        val realProcessManager = RootShellManager(
            extraSuSearchPaths = listOf(fakeSuBinary.absolutePath),
            includeStandardSuPaths = false,
            enableShellFallbackLookup = false,
            systemPathProvider = { tempDir.absolutePath }
        )

        val catRes = realProcessManager.executeRoot("cat ${RootShellManager.shellQuote(infoFile.absolutePath)}")
        assertTrue(catRes.isSuccess)
        assertEquals("ISP=QCOM;SENSOR=OV50X;WHITE_LEVEL=16383", catRes.stdout.trim())

        val missingRes = realProcessManager.executeRoot(
            "cat ${RootShellManager.shellQuote(File(mockCamRoot, "missing_sensor").absolutePath)}"
        )
        assertFalse(missingRes.isSuccess)
        assertTrue(missingRes.stderr.isNotBlank())

        val batchRes = realProcessManager.executeRootBatch(
            listOf(
                "cat ${RootShellManager.shellQuote(infoFile.absolutePath)}",
                "cat ${RootShellManager.shellQuote(dcgFile.absolutePath)}"
            )
        )
        assertTrue(batchRes.isSuccess)
        assertTrue(batchRes.stdout.contains("SENSOR=OV50X"))
        assertTrue(batchRes.stdout.contains("1"))
        realProcessManager.closePersistentSession()
    }

    @Test
    fun `persistent su session reuses a single process across commands to avoid Magisk popups`() = runTest {
        var spawnCount = 0
        val persistentManager = RootShellManager(
            extraSuSearchPaths = listOf(fakeSuBinary.absolutePath),
            includeStandardSuPaths = false,
            enableShellFallbackLookup = false,
            systemPathProvider = { tempDir.absolutePath },
            processStarter = { cmd ->
                spawnCount++
                ProcessBuilder(cmd).start()
            },
            usePersistentSession = true
        )

        try {
            val res1 = persistentManager.executeRoot("echo alpha")
            val res2 = persistentManager.executeRoot("echo beta")
            // Subshell exit must NOT kill the persistent su session
            val res3 = persistentManager.executeRoot("echo err >&2; exit 2")
            val res4 = persistentManager.executeRoot("echo gamma")

            assertTrue(res1.isSuccess)
            assertEquals("alpha", res1.stdout.trim())
            assertTrue(res2.isSuccess)
            assertEquals("beta", res2.stdout.trim())
            assertFalse(res3.isSuccess)
            assertEquals(2, res3.exitCode)
            assertTrue(res3.stderr.contains("err"))
            assertTrue(res4.isSuccess)
            assertEquals("gamma", res4.stdout.trim())

            // Crucial: only ONE `su` process was spawned across all 4 root commands
            assertEquals(1, spawnCount)
        } finally {
            persistentManager.closePersistentSession()
        }
    }

    @Test
    fun `MediaStorageRepository persists and reloads bit depth per channel, LOFIC and DCG metadata`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = com.example.data.MediaStorageRepository(context)
        val dir = repo.getAppCaptureDirectory()

        val dngFile = File(dir, "PHOTON_TEST_14b_DCG_LOFIC.dng").apply {
            writeBytes(ByteArray(2048) { 1 })
        }
        val mp4File = File(dir, "PHOTON_TEST_10b_DCG_LOG.mp4").apply {
            writeBytes(ByteArray(4096) { 2 })
        }
        val jpgFile = File(dir, "PHOTON_TEST_8b_STD.jpg").apply {
            writeBytes(ByteArray(1024) { 3 })
        }

        try {
            repo.recordCaptureMetadata(
                fileName = dngFile.name,
                colorBitDepthPerChannel = 14,
                hasDcg = true,
                hasLofic = true,
                lensName = "23mm Principal (OV50X)",
                resolution = "4096×3072"
            )
            repo.recordCaptureMetadata(
                fileName = mp4File.name,
                colorBitDepthPerChannel = 10,
                hasDcg = true,
                hasLofic = false,
                lensName = "75mm Tele (HP9)",
                resolution = "3840×2160"
            )

            val loaded = repo.loadRecentCaptures()
            val loadedDng = loaded.firstOrNull { it.displayName == dngFile.name }
            val loadedMp4 = loaded.firstOrNull { it.displayName == mp4File.name }
            val loadedJpg = loaded.firstOrNull { it.displayName == jpgFile.name }

            assertNotNull(loadedDng)
            assertEquals(14, loadedDng!!.colorBitDepthPerChannel)
            assertEquals("14-bit/ch", loadedDng.bitDepthPerChannelLabel)
            assertTrue(loadedDng.hasDcg)
            assertTrue(loadedDng.hasLofic)
            assertFalse(loadedDng.isVideo)

            assertNotNull(loadedMp4)
            assertEquals(10, loadedMp4!!.colorBitDepthPerChannel)
            assertEquals("10-bit/ch", loadedMp4.bitDepthPerChannelLabel)
            assertTrue(loadedMp4.hasDcg)
            assertFalse(loadedMp4.hasLofic)
            assertTrue(loadedMp4.isVideo)

            // Fallback inference for files without explicit metadata index entry
            assertNotNull(loadedJpg)
            assertEquals(8, loadedJpg!!.colorBitDepthPerChannel)
            assertFalse(loadedJpg.hasDcg)
            assertFalse(loadedJpg.hasLofic)
        } finally {
            repo.deleteCapture(com.example.model.CapturedMediaItem("1", dngFile.name, android.net.Uri.fromFile(dngFile), "image/x-adobe-dng", 0, 0, "", "", ""))
            repo.deleteCapture(com.example.model.CapturedMediaItem("2", mp4File.name, android.net.Uri.fromFile(mp4File), "video/mp4", 0, 0, "", "", ""))
            repo.deleteCapture(com.example.model.CapturedMediaItem("3", jpgFile.name, android.net.Uri.fromFile(jpgFile), "image/jpeg", 0, 0, "", "", ""))
        }
    }
}
