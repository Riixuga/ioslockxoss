package com.miko.ioslock

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Semua perintah root lewat sini. Pengaturan aplikasi diterapkan ke System UI dengan setprop
 * (modul membaca debug.ioslock.* tiap ~400 ms, jadi perubahan langsung terasa tanpa restart).
 */
object RootUtil {
    private val io: ExecutorService = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private class Result(val code: Int, val out: String)

    /** Satu shell su yang dibuka sekali dan dipakai terus, supaya manajer root tidak memunculkan izin/toast tiap perintah. */
    private class Shell(val p: Process) {
        val out: OutputStream = p.outputStream
        val lines = LinkedBlockingQueue<String>()

        init {
            Thread {
                try {
                    p.inputStream.bufferedReader().forEachLine { lines.offer(it) }
                } catch (_: Throwable) { }
            }.start()
            Thread {
                try {
                    p.errorStream.bufferedReader().forEachLine { }
                } catch (_: Throwable) { }
            }.start()
        }

        fun alive(): Boolean = try {
            p.exitValue()
            false
        } catch (_: IllegalThreadStateException) {
            true
        }
    }

    private var shell: Shell? = null

    private fun getShell(): Shell? {
        val s = shell
        if (s != null && s.alive()) return s
        return try {
            val n = Shell(Runtime.getRuntime().exec("su"))
            shell = n
            n
        } catch (t: Throwable) {
            null
        }
    }

    // dijalankan hanya dari thread io (satu per satu)
    private fun exec(cmd: String, timeoutMs: Long): Result {
        val s = getShell() ?: return Result(-1, "")
        return try {
            s.lines.clear()
            val token = "__IOSL_" + System.nanoTime() + "_"
            s.out.write((cmd + "\necho " + token + "\$?\n").toByteArray())
            s.out.flush()
            val deadline = SystemClock.uptimeMillis() + timeoutMs
            val sb = StringBuilder()
            var result = Result(-1, "")
            while (SystemClock.uptimeMillis() < deadline) {
                val line = s.lines.poll(200L, TimeUnit.MILLISECONDS)
                if (line == null) {
                    if (!s.alive()) break
                    continue
                }
                if (line.startsWith(token)) {
                    result = Result(line.substring(token.length).trim().toIntOrNull() ?: -1, sb.toString())
                    break
                }
                sb.append(line).append('\n')
            }
            if (result.code == -1 && !s.alive()) shell = null
            result
        } catch (t: Throwable) {
            shell = null
            Result(-1, "")
        }
    }

    private fun post(cb: ((Boolean) -> Unit)?, ok: Boolean) {
        if (cb != null) main.post { cb(ok) }
    }

    /** Jalankan perintah root; cb dipanggil di main thread (true = berhasil). */
    fun run(cmd: String, cb: ((Boolean) -> Unit)? = null) {
        io.execute {
            val r = exec(cmd, 10_000L)
            post(cb, r.code == 0)
        }
    }

    /** Cek apakah akses root diberikan. Pertama kali, manajer root akan menampilkan dialog izin. */
    fun check(cb: (Boolean) -> Unit) {
        io.execute {
            val r = exec("id", 30_000L)
            post(cb, r.code == 0 && r.out.contains("uid=0"))
        }
    }

    /**
     * Kumpulkan log modul untuk laporan bug (butuh root; app biasa tidak boleh membaca log proses lain).
     * cb(teks log, rootOk) dipanggil di main thread.
     */
    fun collectLog(cb: (String, Boolean) -> Unit) {
        io.execute {
            val script = """
                echo "[props]"
                getprop | grep -i ioslock
                echo ""
                echo "[systemui pid]"
                pidof com.android.systemui
                echo ""
                echo "[module log, tag IOSLock]"
                logcat -d -v threadtime -t 5000 IOSLock:V '*:S' | tail -n 1500
                echo ""
                echo "[crash buffer]"
                logcat -d -b crash -v threadtime | tail -n 120
                echo ""
                echo "[module crash guard]"
                cat /data/data/com.android.systemui/files/ioslock_guard.txt 2>/dev/null
                echo ""
                echo "[module crash log]"
                tail -c 12000 /data/data/com.android.systemui/files/ioslock_crash.txt 2>/dev/null
            """.trimIndent()
            val r = exec(script, 30_000L)
            val ok = r.code != -1 && r.out.contains("[props]")
            main.post { cb(r.out, ok) }
        }
    }

    /** Matikan System UI; sistem langsung membangkitkannya lagi. */
    fun restartSystemUi(cb: ((Boolean) -> Unit)? = null) {
        run("killall com.android.systemui || pkill -f com.android.systemui", cb)
    }

    /** Terapkan pengaturan aplikasi ke property yang dibaca modul. */
    fun applyAll(ctx: Context, cb: ((Boolean) -> Unit)? = null) {
        val app = ctx.applicationContext
        val power = if (AppPrefs.powerBtn(app)) "1" else "0"
        val frac = AppPrefs.pillFrac(app)
        val pill = String.format(Locale.US, "%.4f", frac)
        // titik asal animasi buka dock (dipakai kalau pil dimatikan) ikut bergeser bersama pil
        val origin = String.format(Locale.US, "%.4f", frac + 0.01f)
        val scale = String.format(Locale.US, "%.4f", AppPrefs.pillScale(app))
        val notifCenter = if (AppPrefs.showNotifCenter(app)) "1" else "0"
        val dockIos = if (AppPrefs.dockIos(app)) "1" else "0"
        val stack4State = if (AppPrefs.stackPreset(app) == 2) "1" else "0"
        val bounce = if (AppPrefs.pillBounceOn(app)) "0.13" else "0"
        // bounce notifikasi: karet ujung daftar, pegas, dan jelly bisa dimatikan terpisah
        val overbounce = if (AppPrefs.bounceRubber(app)) "1" else "0"
        val springdamp = if (AppPrefs.bounceSpring(app)) "0.68" else "1"
        val jelly = if (AppPrefs.bounceJelly(app)) "1" else "0"
        val albumWallpaperBg = if (AppPrefs.albumWallpaperBg(app)) "1" else "0"
        run(
            "setprop debug.ioslock.powerbtn $power; " +
                "setprop debug.ioslock.countfrac $pill; " +
                "setprop debug.ioslock.originfrac $origin; " +
                "setprop debug.ioslock.pillscale $scale; " +
                "setprop debug.ioslock.labels $notifCenter; " +
                "setprop debug.ioslock.dockstack2 $dockIos; " +
                "setprop debug.ioslock.stack4state $stack4State; " +
                "setprop debug.ioslock.pillbounce $bounce; " +
                "setprop debug.ioslock.overbounce $overbounce; " +
                "setprop debug.ioslock.springdamp $springdamp; " +
                "setprop debug.ioslock.jelly $jelly; " +
                "setprop debug.ioslock.albumwallpaperbg $albumWallpaperBg",
            cb
        )
    }
}
