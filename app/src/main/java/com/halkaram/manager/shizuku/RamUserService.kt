package com.halkaram.manager.shizuku

import android.os.Bundle
import android.system.Os
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class RamUserService : IRamUserService.Stub() {
    override fun readProcMeminfo(): Bundle {
        return try {
            Bundle().apply {
                putString("command", "read /proc/meminfo")
                putInt("exitCode", 0)
                putString("stdout", File("/proc/meminfo").readText())
                putString("stderr", "")
            }
        } catch (error: IOException) {
            Bundle().apply {
                putString("command", "read /proc/meminfo")
                putInt("exitCode", 1)
                putString("stdout", "")
                putString("stderr", error.stackTraceToString())
            }
        } catch (error: SecurityException) {
            Bundle().apply {
                putString("command", "read /proc/meminfo")
                putInt("exitCode", 1)
                putString("stdout", "")
                putString("stderr", error.stackTraceToString())
            }
        }
    }

    override fun readDumpsysMeminfo(): Bundle = runReadOnlyCommand(
        listOf("/system/bin/dumpsys", "meminfo")
    )

    override fun applyInitialGrants(): Bundle {
        val packageName = "com.halkaram.manager"
        val commands = listOf(
            listOf("/system/bin/pm", "grant", packageName, "android.permission.PACKAGE_USAGE_STATS"),
            listOf("/system/bin/pm", "grant", packageName, "android.permission.WRITE_SECURE_SETTINGS"),
            listOf("/system/bin/pm", "grant", packageName, "android.permission.DUMP"),
            listOf("/system/bin/appops", "set", packageName, "GET_USAGE_STATS", "allow")
        )
        val result = Bundle()
        result.putInt("count", commands.size)
        commands.forEachIndexed { index, command ->
            val item = runReadOnlyCommand(command)
            result.putString("command.$index", item.getString("command"))
            result.putInt("exitCode.$index", item.getInt("exitCode", -1))
            result.putString("stdout.$index", item.getString("stdout", ""))
            result.putString("stderr.$index", item.getString("stderr", ""))
        }
        return result
    }

    override fun getServiceUid(): Int = Os.getuid()

    override fun destroy() {
        System.exit(0)
    }

    private fun runReadOnlyCommand(arguments: List<String>): Bundle {
        val command = arguments.joinToString(" ")
        return try {
            val process = ProcessBuilder(arguments).start()
            val stdout = AtomicReference("")
            val stderr = AtomicReference("")
            val stdoutFailure = AtomicReference("")
            val stderrFailure = AtomicReference("")
            val outThread = Thread({
                readStream(process.inputStream, stdout, stdoutFailure)
            }, "halkaram-command-out")
            val errThread = Thread({
                readStream(process.errorStream, stderr, stderrFailure)
            }, "halkaram-command-err")
            outThread.start()
            errThread.start()

            val completed = process.waitFor(12, TimeUnit.SECONDS)
            if (!completed) {
                process.destroyForcibly()
                process.waitFor(1, TimeUnit.SECONDS)
            }
            outThread.join(1_000)
            errThread.join(1_000)

            Bundle().apply {
                putString("command", command)
                putInt("exitCode", if (completed) process.exitValue() else 124)
                putString("stdout", stdout.get())
                putString(
                    "stderr",
                    buildList {
                        if (!completed) add("Command timed out after 12 seconds.")
                        if (stderr.get().isNotBlank()) add(stderr.get())
                        if (stdoutFailure.get().isNotBlank()) add("stdout read error:\n${stdoutFailure.get()}")
                        if (stderrFailure.get().isNotBlank()) add("stderr read error:\n${stderrFailure.get()}")
                    }.joinToString("\n")
                )
            }
        } catch (error: IOException) {
            commandFailure(command, error)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            commandFailure(command, error)
        } catch (error: SecurityException) {
            commandFailure(command, error)
        }
    }

    private fun commandFailure(command: String, error: Exception): Bundle = Bundle().apply {
        putString("command", command)
        putInt("exitCode", 1)
        putString("stdout", "")
        putString("stderr", error.stackTraceToString())
    }

    private fun readLimited(input: InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8_192)
        var stored = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            val bytesToStore = minOf(count, MAX_OUTPUT_BYTES - stored)
            if (bytesToStore > 0) {
                output.write(buffer, 0, bytesToStore)
                stored += bytesToStore
            }
        }
        val value = output.toString(StandardCharsets.UTF_8.name())
        return if (stored >= MAX_OUTPUT_BYTES) {
            "$value\n[output truncated at $MAX_OUTPUT_BYTES bytes]"
        } else {
            value
        }
    }

    private fun readStream(
        input: InputStream,
        output: AtomicReference<String>,
        failure: AtomicReference<String>
    ) {
        try {
            output.set(readLimited(input))
        } catch (error: IOException) {
            failure.set(error.stackTraceToString())
        }
    }

    private companion object {
        const val MAX_OUTPUT_BYTES = 512 * 1024
    }
}
