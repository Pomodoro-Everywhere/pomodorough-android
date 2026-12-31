package me.egigoka.pomodorough

import android.app.Application
import computer.iroh.IrohAndroid
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import me.egigoka.pomodorough.core.SharedCore
import me.egigoka.pomodorough.crash.CrashReportingConsent
import me.egigoka.pomodorough.crash.CrashReportingRuntime
import me.egigoka.pomodorough.data.BackgroundSyncScheduler
import me.egigoka.pomodorough.data.TaskCompletionStore
import me.egigoka.pomodorough.data.TimerRepository
import me.egigoka.pomodorough.data.api.PomodoroughApi
import me.egigoka.pomodorough.data.auth.AuthRepository
import me.egigoka.pomodorough.data.auth.TokenVault
import me.egigoka.pomodorough.data.iroh.IrohReplicationRepository
import me.egigoka.pomodorough.data.iroh.IrohReplicationService
import me.egigoka.pomodorough.data.iroh.IrohRoomStore
import me.egigoka.pomodorough.data.iroh.IrohSecretVault
import me.egigoka.pomodorough.data.iroh.ReplicationMode
import me.egigoka.pomodorough.data.local.LocalWorkspaceCoordinator
import me.egigoka.pomodorough.data.local.PomodoroughDatabase
import me.egigoka.pomodorough.widget.WidgetRefresh
import okhttp3.OkHttpClient

class PomodoroughApplication : Application() {
    lateinit var timerRepository: TimerRepository
        private set
    internal lateinit var widgetRefresh: WidgetRefresh
        private set
    private val widgetRefreshScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        startCrashReporting()
        IrohAndroid.installAndroidContext(applicationContext)
        timerRepository = ApplicationDependencyGraph(this).createTimerRepository()
        widgetRefresh = WidgetRefresh(this)
        widgetRefresh.start(widgetRefreshScope, timerRepository.state)
        widgetRefresh.redrawOnMeasurementChange(widgetRefreshScope)
        BackgroundSyncScheduler.schedulePeriodic(this)
    }

    private fun startCrashReporting() {
        // R48-A05: runtime entry owns launch eligibility (DSN + opt-in + test/CI).
        CrashReportingRuntime.start(
            this,
            BuildConfig.SENTRY_DSN,
            "${BuildConfig.VERSION_NAME}+${BuildConfig.VERSION_CODE}",
            CrashReportingConsent.isEnabled(this),
        )
    }
}

private class ApplicationDependencyGraph(
    private val application: PomodoroughApplication,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }
    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .build()
    }
    private val api = PomodoroughApi.lazy(BuildConfig.API_BASE_URL, { client }, json)
    private val database = PomodoroughDatabase.create(application)
    private val irohVault = IrohSecretVault(application)
    private val workspaceCoordinator = LocalWorkspaceCoordinator()
    private val sharedCore by lazy { SharedCore.fromAssets(application.assets) }
    private val sharedCoreDispatch: (String, String) -> JsonElement = { operation, input ->
        sharedCore.dispatch(operation, input)
    }
    private var repository: TimerRepository? = null

    fun createTimerRepository(): TimerRepository {
        val roomStore = createRoomStore()
        val replication = createIrohReplication(roomStore)
        return TimerRepository(
            context = application,
            dao = database.timerDao(),
            api = api,
            auth = createAuthRepository(),
            json = json,
            sharedCoreDispatch = sharedCoreDispatch,
            replication = replication,
            workspaceCoordinator = workspaceCoordinator,
        ).also { repository = it }
    }

    private fun createRoomStore() = IrohRoomStore(
        database.timerDao(),
        irohVault,
        sharedCoreDispatch,
        workspaceCoordinator,
        roomCompletions = TaskCompletionStore.of(application)::saved,
    )

    private fun createAuthRepository() = AuthRepository(
        api = api,
        tokenVault = TokenVault(application, json),
        googleServerClientId = BuildConfig.GOOGLE_SERVER_CLIENT_ID,
    )

    private fun createIrohReplication(roomStore: IrohRoomStore): IrohReplicationRepository {
        val dao = database.timerDao()
        val service = IrohReplicationService(
            store = roomStore,
            vault = irohVault,
            coreCall = { operation, input -> sharedCoreDispatch(operation, input).toString() },
            reloadWorkspace = { repository?.reloadWorkspace(ReplicationMode.IROH) },
            onProjection = { repository?.scheduleWorkspaceReload() },
        )
        return IrohReplicationRepository(
            workspace = dao,
            rooms = dao,
            store = roomStore,
            service = service,
        )
    }
}
