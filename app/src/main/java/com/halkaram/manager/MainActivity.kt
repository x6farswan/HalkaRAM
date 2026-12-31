package com.halkaram.manager

import android.app.Activity
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.widget.Button
import android.widget.TextView
import rikka.shizuku.Shizuku
import com.halkaram.manager.shizuku.IRamUserService
import com.halkaram.manager.shizuku.RamUserService
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.Pattern

class MainActivity : Activity() {
    private lateinit var connectionStatus: TextView
    private lateinit var setupHint: TextView
    private lateinit var ramSummary: TextView
    private lateinit var ramDetail: TextView
    private lateinit var processMemory: TextView
    private lateinit var appUsage: TextView
    private lateinit var logOutput: TextView

    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val refreshInProgress = AtomicBoolean(false)
    @Volatile private var userService: IRamUserService? = null
    @Volatile private var serviceBinding = false
    @Volatile private var grantAttemptedForConnection = false
    @Volatile private var hasLoggedDumpsysSuccess = false
    @Volatile private var lastDumpsysFailureLogAt = 0L
    private var logText = ""

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(BuildConfig.APPLICATION_ID, RamUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("ram")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val userServiceConnection: ServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val connectedService = binder?.let { IRamUserService.Stub.asInterface(it) }
            if (connectedService == null) {
                userService = null
                serviceBinding = false
                setConnection(
                    "Shizuku UserService se connection nahi hua.",
                    "Binder missing hai. Shizuku ko restart karke dobara try karein."
                )
                appendLog("UserService bind", "", 1, "", "Received a null binder.")
                return
            }
            userService = connectedService
            serviceBinding = false
            worker.execute {
                try {
                    val uid = connectedService.serviceUid
                    mainHandler.post {
                        if (uid != 2000) {
                            userService = null
                            try {
                                Shizuku.unbindUserService(userServiceArgs, userServiceConnection, true)
                            } catch (error: Exception) {
                                appendLog("Unexpected UID cleanup", "Shizuku.unbindUserService", 1, "", error.stackTraceToString())
                            }
                            setConnection(
                                "Unexpected Shizuku UID: $uid",
                                "HalkaRAM ko shell UID 2000 chahiye. Root service expected nahi hai."
                            )
                            appendLog("UserService UID", "getServiceUid()", 1, "$uid", "Expected shell UID 2000.")
                        } else {
                            setConnection("Connected · shell UID 2000", "Shizuku UserService ready hai.")
                            appendLog("UserService connected", "getServiceUid()", 0, "$uid", "")
                            applyInitialGrants()
                            refreshRam()
                        }
                    }
                } catch (error: Exception) {
                    mainHandler.post {
                        userService = null
                        setConnection("UserService response fail hua.", "Shizuku ko restart karke phir connect karein.")
                        appendLog("UserService UID", "getServiceUid()", 1, "", error.stackTraceToString())
                    }
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            userService = null
            serviceBinding = false
            grantAttemptedForConnection = false
            hasLoggedDumpsysSuccess = false
            setConnection("Shizuku binder disconnect ho gaya.", "Shizuku running check karein; RAM screen limited mode mein chalegi.")
            appendLog("UserService disconnected", "", 1, "", "ServiceConnection.onServiceDisconnected")
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        mainHandler.post { inspectShizuku(autoConnect = true) }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        userService = null
        serviceBinding = false
        grantAttemptedForConnection = false
        hasLoggedDumpsysSuccess = false
        mainHandler.post {
            setConnection(
                "Shizuku binder band ho gaya.",
                "Shizuku app kholkar service restart karein. RAM summary phir bhi available rahegi."
            )
            appendLog("Shizuku binder died", "", 1, "", "Binder death notification received.")
        }
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == REQUEST_SHIZUKU_PERMISSION) {
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    appendLog("Shizuku permission", "Shizuku.requestPermission", 0, "Granted", "")
                    bindUserService()
                } else {
                    setConnection(
                        "Shizuku permission deny hui.",
                        "Shizuku app mein HalkaRAM permission Allow karke dobara connect karein."
                    )
                    appendLog("Shizuku permission", "Shizuku.requestPermission", 1, "Denied", "User denied Shizuku permission.")
                }
            }
        }

    private val refreshRunnable = object : Runnable {
        override fun run() {
            refreshRam()
            mainHandler.postDelayed(this, REFRESH_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        connectionStatus = findViewById(R.id.connection_status)
        setupHint = findViewById(R.id.setup_hint)
        ramSummary = findViewById(R.id.ram_summary)
        ramDetail = findViewById(R.id.ram_detail)
        processMemory = findViewById(R.id.process_memory)
        appUsage = findViewById(R.id.app_usage)
        logOutput = findViewById(R.id.log_output)

        findViewById<Button>(R.id.connect_button).setOnClickListener { inspectShizuku(autoConnect = false) }
        findViewById<Button>(R.id.refresh_button).setOnClickListener { refreshRam() }

        logText = getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            .getString(PREFERENCE_LOGS, "")
            .orEmpty()
        renderLogs()

        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)
        inspectShizuku(autoConnect = true)
        refreshRam()
    }

    override fun onResume() {
        super.onResume()
        mainHandler.removeCallbacks(refreshRunnable)
        mainHandler.post(refreshRunnable)
        inspectShizuku(autoConnect = true)
    }

    override fun onPause() {
        mainHandler.removeCallbacks(refreshRunnable)
        super.onPause()
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        if (serviceBinding || userService != null) {
            try {
                Shizuku.unbindUserService(userServiceArgs, userServiceConnection, true)
            } catch (error: Exception) {
                appendLog("UserService unbind", "Shizuku.unbindUserService", 1, "", error.stackTraceToString())
            }
        }
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun inspectShizuku(autoConnect: Boolean) {
        if (!isShizukuInstalled()) {
            userService = null
            setConnection(
                "Shizuku installed nahi hai.",
                "Official Shizuku install karke open karein; phir Wireless debugging se service start karein."
            )
            return
        }

        val binderAlive = try {
            Shizuku.pingBinder()
        } catch (error: Exception) {
            appendLog("Shizuku binder check", "Shizuku.pingBinder", 1, "", error.stackTraceToString())
            false
        }
        if (!binderAlive) {
            userService = null
            serviceBinding = false
            setConnection(
                "Shizuku service running nahi hai.",
                "Shizuku app kholkar Wireless debugging se start karein. Reboot ke baad non-root Shizuku ko manually restart karna hota hai."
            )
            return
        }

        try {
            if (Shizuku.isPreV11()) {
                setConnection("Shizuku version supported nahi hai.", "Official Shizuku ko latest version par update karein.")
                return
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                setConnection(
                    "Shizuku permission chahiye.",
                    "Connect dabayein; permission milne ke baad shell UID check aur requested grants run honge."
                )
                if (autoConnect) return
                Shizuku.requestPermission(REQUEST_SHIZUKU_PERMISSION)
                return
            }
            val uid = Shizuku.getUid()
            if (uid != SHELL_UID) {
                setConnection(
                    "Shizuku shell UID nahi hai: $uid",
                    "HalkaRAM ko UID 2000 (shell) chahiye. Is build mein koi app-control command nahi chalegi."
                )
                return
            }
            if (userService != null) {
                setConnection("Connected · shell UID 2000", "Shizuku UserService ready hai.")
                return
            }
            if (!serviceBinding) bindUserService()
        } catch (error: Exception) {
            setConnection("Shizuku connection error.", "Logs mein real error aur stack trace dekhein.")
            appendLog("Shizuku connection", "check permission / bind UserService", 1, "", error.stackTraceToString())
        }
    }

    private fun bindUserService() {
        if (serviceBinding || userService != null) return
        try {
            serviceBinding = true
            Shizuku.bindUserService(userServiceArgs, userServiceConnection)
            setConnection("Shizuku UserService start ho raha hai…", "UserService shell UID mein start hona chahiye.")
        } catch (error: Exception) {
            serviceBinding = false
            setConnection("UserService start nahi hua.", "Shizuku running aur permission allowed check karein.")
            appendLog("UserService bind", "Shizuku.bindUserService", 1, "", error.stackTraceToString())
        }
    }

    private fun applyInitialGrants() {
        if (grantAttemptedForConnection) return
        grantAttemptedForConnection = true
        val service = userService ?: return
        worker.execute {
            try {
                val results = service.applyInitialGrants()
                val count = results.getInt("count", 0)
                var failed = false
                for (index in 0 until count) {
                    val exitCode = results.getInt("exitCode.$index", -1)
                    val stdout = results.getString("stdout.$index").orEmpty()
                    val stderr = results.getString("stderr.$index").orEmpty()
                    appendLog(
                        "Initial grant",
                        results.getString("command.$index").orEmpty(),
                        exitCode,
                        stdout,
                        stderr
                    )
                    if (exitCode != 0) failed = true
                }
                if (failed) {
                    mainHandler.post {
                        setupHint.text =
                            "Kuch grants fail hue. MIUI Developer options mein “USB debugging (Security settings)” on karke Shizuku restart karein. Exact error Logs mein hai."
                    }
                }
            } catch (error: Exception) {
                appendLog("Initial grants", "pm grant / appops set", 1, "", error.stackTraceToString())
                mainHandler.post {
                    setupHint.text =
                        "Grant command fail hua. MIUI mein “USB debugging (Security settings)” on karein. Exact error Logs mein hai."
                }
            }
        }
    }

    private fun refreshRam() {
        if (!refreshInProgress.compareAndSet(false, true)) return
        worker.execute {
            try {
                val memInfo = readProcMeminfo()
                mainHandler.post {
                    ramSummary.text = memInfo.summary
                    ramDetail.text = memInfo.details
                }
                updateUsageStats()

                val service = userService
                if (service != null) {
                    try {
                        val result = service.readDumpsysMeminfo()
                        val exitCode = result.getInt("exitCode", -1)
                        val stdout = result.getString("stdout").orEmpty()
                        val stderr = result.getString("stderr").orEmpty()
                        val now = System.currentTimeMillis()
                        val shouldLog = if (exitCode == 0) {
                            !hasLoggedDumpsysSuccess
                        } else {
                            now - lastDumpsysFailureLogAt >= DUMPSYS_FAILURE_LOG_INTERVAL_MS
                        }
                        if (shouldLog) {
                            appendLog(
                                "RAM process scan",
                                result.getString("command").orEmpty(),
                                exitCode,
                                stdout,
                                stderr
                            )
                            if (exitCode == 0) {
                                hasLoggedDumpsysSuccess = true
                            } else {
                                lastDumpsysFailureLogAt = now
                            }
                        }
                        val processList = if (exitCode == 0) formatProcessMemory(stdout) else "dumpsys fail hua; exact error Logs mein hai."
                        mainHandler.post { processMemory.text = processList }
                    } catch (error: Exception) {
                        appendLog("RAM process scan", "dumpsys meminfo", 1, "", error.stackTraceToString())
                        mainHandler.post {
                            processMemory.text = "Shizuku binder disconnect/error. Logs mein exact detail hai."
                        }
                    }
                } else {
                    mainHandler.post {
                        processMemory.text = "Shizuku connect hone par process RAM details aayengi."
                    }
                }
            } catch (error: Exception) {
                mainHandler.post {
                    ramSummary.text = "RAM read nahi hui"
                    ramDetail.text = error.message ?: error.javaClass.simpleName
                }
                appendLog("RAM summary", "read /proc/meminfo", 1, "", error.stackTraceToString())
            } finally {
                refreshInProgress.set(false)
            }
        }
    }

    private fun readProcMeminfo(): RamSummary {
        val data = File("/proc/meminfo").readLines()
            .mapNotNull { line ->
                val parts = line.split(':', limit = 2)
                val value = parts.getOrNull(1)?.trim()?.substringBefore(' ')?.toLongOrNull()
                if (parts.size == 2 && value != null) parts[0] to value else null
            }.toMap()
        val total = data["MemTotal"] ?: error("MemTotal not found in /proc/meminfo")
        val available = data["MemAvailable"] ?: error("MemAvailable not found in /proc/meminfo")
        val used = (total - available).coerceAtLeast(0)
        val free = data["MemFree"] ?: 0
        val cached = data["Cached"] ?: 0
        val swapTotal = data["SwapTotal"] ?: 0
        val swapFree = data["SwapFree"] ?: 0
        return RamSummary(
            summary = "${formatMiB(used)} / ${formatMiB(total)} MiB used",
            details = "Available: ${formatMiB(available)} MiB   ·   Free: ${formatMiB(free)} MiB\n" +
                "Cached: ${formatMiB(cached)} MiB   ·   Swap: ${formatMiB(swapTotal - swapFree)} / ${formatMiB(swapTotal)} MiB"
        )
    }

    private fun updateUsageStats() {
        try {
            val appOps = getSystemService(AppOpsManager::class.java)
            val mode = appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                packageName
            )
            if (mode != AppOpsManager.MODE_ALLOWED) {
                mainHandler.post { appUsage.text = "Usage stats abhi unavailable hain. Shizuku grants complete hone ke baad Refresh karein." }
                return
            }

            val manager = getSystemService(UsageStatsManager::class.java)
            val now = System.currentTimeMillis()
            val calendar = java.util.Calendar.getInstance().apply {
                timeInMillis = now
                set(java.util.Calendar.HOUR_OF_DAY, 0)
                set(java.util.Calendar.MINUTE, 0)
                set(java.util.Calendar.SECOND, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }
            val stats = manager.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, calendar.timeInMillis, now)
                .orEmpty()
                .filter { it.totalTimeInForeground > 0L && it.packageName != packageName }
                .groupBy { it.packageName }
                .mapValues { (_, entries) -> entries.sumOf { entry -> entry.totalTimeInForeground } }
                .toList()
                .sortedByDescending { it.second }
                .take(MAX_USAGE_ROWS)

            val formatted = if (stats.isEmpty()) {
                "Aaj ka app usage data abhi available nahi hai."
            } else {
                stats.joinToString("\n") { (packageName, foregroundMillis) ->
                    val label = try {
                        packageManager.getApplicationLabel(
                            packageManager.getApplicationInfo(packageName, 0)
                        ).toString()
                    } catch (_: PackageManager.NameNotFoundException) {
                        packageName
                    }
                    "$label · ${formatDuration(foregroundMillis)}"
                }
            }
            mainHandler.post { appUsage.text = formatted }
        } catch (error: Exception) {
            mainHandler.post { appUsage.text = "Usage stats error; exact detail Logs mein hai." }
            appendLog("Per-app usage", "UsageStatsManager.queryUsageStats", 1, "", error.stackTraceToString())
        }
    }

    private fun formatProcessMemory(output: String): String {
        val pattern = Pattern.compile(
            "^\\s*([\\d,]+)\\s*(?:kB|K)\\s*:\\s*(.+?)\\s+\\(pid\\s+(\\d+)\\)\\s*$",
            Pattern.MULTILINE or Pattern.CASE_INSENSITIVE
        )
        val matcher = pattern.matcher(output)
        val rows = mutableListOf<ProcessMemory>()
        while (matcher.find()) {
            val pss = matcher.group(1)?.replace(",", "")?.toLongOrNull() ?: continue
            rows.add(ProcessMemory(pss, matcher.group(2).orEmpty(), matcher.group(3).orEmpty()))
        }
        if (rows.isEmpty()) {
            val excerpt = output.trim().take(MAX_PROCESS_OUTPUT_CHARS)
            return if (excerpt.isEmpty()) {
                "dumpsys command successful tha, par process rows nahi mili. Logs check karein."
            } else {
                "Format pehchana nahi; raw output:\n$excerpt"
            }
        }
        return rows.sortedByDescending { it.pssKb }
            .take(MAX_PROCESS_ROWS)
            .joinToString("\n") { "${formatMiB(it.pssKb)} MiB · ${it.name} (PID ${it.pid})" }
    }

    private fun isShizukuInstalled(): Boolean {
        return try {
            packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    private fun setConnection(status: String, hint: String) {
        if (!::connectionStatus.isInitialized) return
        connectionStatus.text = status
        setupHint.text = hint
    }

    private fun appendLog(title: String, command: String, exitCode: Int, stdout: String, stderr: String) {
        val timestamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val entry = buildString {
            append("[$timestamp] $title")
            if (command.isNotBlank()) append("\n$ $command")
            append("\nExit code: $exitCode")
            if (stdout.isNotBlank()) {
                append("\nstdout:\n${stdout.take(MAX_LOG_OUTPUT_CHARS)}")
                if (stdout.length > MAX_LOG_OUTPUT_CHARS) append("\n[stdout truncated in Logs]")
            }
            if (stderr.isNotBlank()) {
                append("\nstderr:\n${stderr.take(MAX_LOG_OUTPUT_CHARS)}")
                if (stderr.length > MAX_LOG_OUTPUT_CHARS) append("\n[stderr truncated in Logs]")
            }
        }
        synchronized(this) {
            logText = (logText + "\n\n" + entry).takeLast(MAX_PERSISTED_LOG_CHARS)
            getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(PREFERENCE_LOGS, logText)
                .apply()
        }
        mainHandler.post { renderLogs() }
    }

    private fun renderLogs() {
        if (::logOutput.isInitialized) {
            logOutput.text = logText.ifBlank { "Abhi koi command run nahi hui." }
        }
    }

    private fun formatMiB(kibibytes: Long): Long = kibibytes / 1024

    private fun formatDuration(milliseconds: Long): String {
        val totalMinutes = milliseconds / 60_000
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        return if (hours > 0) "${hours}h ${minutes}m" else "${minutes}m"
    }

    private data class RamSummary(val summary: String, val details: String)
    private data class ProcessMemory(val pssKb: Long, val name: String, val pid: String)

    private companion object {
        const val REQUEST_SHIZUKU_PERMISSION = 2401
        const val SHELL_UID = 2000
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        const val REFRESH_INTERVAL_MS = 15_000L
        const val DUMPSYS_FAILURE_LOG_INTERVAL_MS = 60_000L
        const val PREFERENCES_NAME = "halkaram_state"
        const val PREFERENCE_LOGS = "command_logs"
        const val MAX_PERSISTED_LOG_CHARS = 24_000
        const val MAX_LOG_OUTPUT_CHARS = 4_000
        const val MAX_PROCESS_OUTPUT_CHARS = 2_500
        const val MAX_PROCESS_ROWS = 8
        const val MAX_USAGE_ROWS = 8
    }
}
