package app.drainwise.data

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.provider.Settings as AndroidSettings
import app.drainwise.domain.AppFacts
import app.drainwise.domain.PowerAction
import app.drainwise.domain.RiskClassifier
import app.drainwise.domain.RiskTier
import app.drainwise.domain.ShellCommands
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

data class ExecResult(val code: Int, val out: String, val err: String) {
    val ok get() = code == 0
}

class ShizukuController(private val context: Context) {
    enum class State(val label: String) {
        NOT_INSTALLED("Shizuku not installed"),
        NOT_RUNNING("Shizuku installed, not running"),
        NO_PERMISSION("Shizuku running, permission needed"),
        UNSUPPORTED("Shizuku too old (needs v11+)"),
        READY("Shizuku ready"),
    }

    private val _state = MutableStateFlow(State.NOT_RUNNING)
    val state: StateFlow<State> = _state.asStateFlow()
    val ready get() = _state.value == State.READY

    init {
        Shizuku.addBinderReceivedListenerSticky { refresh() }
        Shizuku.addBinderDeadListener { refresh() }
        Shizuku.addRequestPermissionResultListener { _, _ -> refresh() }
        refresh()
    }

    fun refresh() {
        _state.value = runCatching {
            val alive = Shizuku.pingBinder()
            when {
                !alive && !installed() -> State.NOT_INSTALLED
                !alive -> State.NOT_RUNNING
                Shizuku.isPreV11() -> State.UNSUPPORTED
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> State.NO_PERMISSION
                else -> State.READY
            }
        }.getOrDefault(if (installed()) State.NOT_RUNNING else State.NOT_INSTALLED)
    }

    fun requestPermission() {
        runCatching { if (Shizuku.pingBinder() && !Shizuku.isPreV11()) Shizuku.requestPermission(REQUEST_CODE) }
    }

    fun openShizukuApp(): Intent? = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PKG)

    private fun installed() = runCatching { context.packageManager.getPackageInfo(SHIZUKU_PKG, 0) }.isSuccess

    /** Runs as the shell user (uid 2000) or root, through Shizuku. Callers must only pass fixed or validated strings. */
    suspend fun exec(cmd: String): ExecResult = withContext(Dispatchers.IO) {
        if (!ready) return@withContext ExecResult(-1, "", _state.value.label)
        runCatching {
            // newProcess is private in Shizuku API 13; it is still the simplest way to run a one-off shell command.
            val m = Shizuku::class.java.getDeclaredMethod(
                "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java,
            ).apply { isAccessible = true }
            val p = m.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
            coroutineScope {
                val out = async { p.inputStream.bufferedReader().readText() }
                val err = async { p.errorStream.bufferedReader().readText() }
                ExecResult(p.waitFor(), out.await(), err.await())
            }
        }.getOrElse { ExecResult(-1, "", it.message ?: it.javaClass.simpleName) }
    }

    companion object {
        const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
        private const val REQUEST_CODE = 4242
    }
}

data class AppMeta(val pkg: String, val label: String, val risk: RiskTier, val isSystem: Boolean)

class AppCatalog(private val context: Context) {
    private val pm = context.packageManager
    private val cache = HashMap<String, AppMeta>()

    fun meta(pkg: String): AppMeta = synchronized(cache) {
        cache.getOrPut(pkg) {
            val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
            val system = info != null && (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val facts = AppFacts(
                pkg = pkg,
                isSystem = system,
                isDefaultLauncher = pkg == defaultLauncher,
                isDefaultIme = pkg == defaultIme,
                isSelf = pkg == context.packageName,
            )
            AppMeta(pkg, info?.let { pm.getApplicationLabel(it).toString() } ?: pkg, RiskClassifier.classify(facts), system)
        }
    }

    fun icon(pkg: String): Drawable? = runCatching { pm.getApplicationIcon(pkg) }.getOrNull()

    fun packageForUid(uid: Int): String? = pm.getPackagesForUid(uid)?.minOrNull()

    private val defaultLauncher: String? by lazy {
        pm.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName
    }
    private val defaultIme: String? by lazy {
        AndroidSettings.Secure.getString(context.contentResolver, AndroidSettings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')
    }
}

sealed interface ControlResult {
    data object Done : ControlResult
    data class NeedsAdb(val command: String) : ControlResult
    data class Blocked(val reason: String) : ControlResult
    data class Failed(val message: String) : ControlResult
}

/** Freeze / restrict / force-stop with risk guardrails. Without Shizuku it hands back the exact adb command. */
class PowerControl(private val shizuku: ShizukuController, private val dao: LedgerDao, private val catalog: AppCatalog) {
    val activeControls = dao.activeControls()

    suspend fun apply(action: PowerAction, pkg: String): ControlResult {
        if (!ShellCommands.isValidPackage(pkg)) return ControlResult.Blocked("Not a valid package name")
        val risk = catalog.meta(pkg).risk
        if (risk.blocked) return ControlResult.Blocked("${risk.label}: changing this app can break calls, settings or recovery.")
        val cmd = ShellCommands.apply(action, pkg)
        if (!shizuku.ready) return ControlResult.NeedsAdb("adb shell $cmd")
        val r = shizuku.exec(cmd)
        if (!r.ok) return ControlResult.Failed(r.err.ifBlank { r.out }.ifBlank { "exit ${r.code}" })
        if (action != PowerAction.FORCE_STOP) {
            dao.insertControl(ControlEntity(atMillis = System.currentTimeMillis(), pkg = pkg, kind = action.name, active = true))
        }
        return ControlResult.Done
    }

    suspend fun undo(action: PowerAction, pkg: String): ControlResult {
        val cmd = ShellCommands.undo(action, pkg) ?: return ControlResult.Done
        if (!shizuku.ready) return ControlResult.NeedsAdb("adb shell $cmd")
        val r = shizuku.exec(cmd)
        if (!r.ok) return ControlResult.Failed(r.err.ifBlank { r.out }.ifBlank { "exit ${r.code}" })
        dao.deactivateControl(pkg, action.name)
        return ControlResult.Done
    }
}
