package cn.vvip.occupancytracker.app

import android.content.Context
import androidx.datastore.preferences.preferencesDataStore
import cn.vvip.occupancytracker.BuildConfig
import cn.vvip.occupancytracker.camera.RtspCameraSource
import cn.vvip.occupancytracker.camera.isapi.IsapiStreamTuner
import cn.vvip.occupancytracker.camera.sadp.createSadpClient
import cn.vvip.occupancytracker.data.local.AppDatabase
import cn.vvip.occupancytracker.data.settings.KeystoreSecretCipher
import cn.vvip.occupancytracker.data.settings.SettingsRepository
import cn.vvip.occupancytracker.domain.TrackingTuning
import cn.vvip.occupancytracker.inference.DetectorFactory
import cn.vvip.occupancytracker.occupancy.OccupancyRepository
import cn.vvip.occupancytracker.occupancy.RoomOccupancyRepository
import cn.vvip.occupancytracker.reporting.ProvisionalHttpUpstreamClient
import cn.vvip.occupancytracker.reporting.UpstreamClient
import cn.vvip.occupancytracker.service.TrackingEngine

private val Context.settingsDataStore by preferencesDataStore(name = "settings")

/** 进程级依赖装配。所有长期对象在此创建一次，保证采集引擎全应用唯一。 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val tuning = TrackingTuning.DEFAULT
    val sadpClient = createSadpClient()

    val settings = SettingsRepository(
        dataStore = appContext.settingsDataStore,
        cipher = KeystoreSecretCipher(),
        factoryServerUrl = BuildConfig.DEFAULT_SERVER_URL,
        allowCleartextUpstream = BuildConfig.ALLOW_CLEARTEXT_UPSTREAM,
    )

    private val database by lazy { AppDatabase.create(appContext) }
    val repository: OccupancyRepository by lazy { RoomOccupancyRepository(database.minuteRecordDao()) }
    val upstreamClient: UpstreamClient by lazy { ProvisionalHttpUpstreamClient() }

    val engine: TrackingEngine by lazy {
        TrackingEngine(
            appContext = appContext,
            settings = settings,
            repository = repository,
            upstreamClient = upstreamClient,
            cameraSource = RtspCameraSource(tuning.streamStallTimeoutMs),
            detectorLoader = { DetectorFactory.create(appContext, tuning) },
            tuning = tuning,
            streamTuner = IsapiStreamTuner(),
        )
    }
}
