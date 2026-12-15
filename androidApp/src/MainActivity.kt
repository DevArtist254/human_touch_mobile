package devartist.art.human_touch

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import com.purveyor.ops.network.OfflineSyncQueue
import com.purveyor.ops.security.AuthEventBus
import com.purveyor.ops.security.DeviceIdentityProvider
import com.purveyor.ops.security.EncryptedTokenStore
import com.purveyor.ops.security.InMemoryKeyValueStore
import com.purveyor.ops.time.TimeAuthorityClock
import com.purveyor.ops.ui.PurveyorAppRoot
import com.purveyor.ops.ui.PurveyorWorkspaceViewModel
import com.purveyor.ops.ui.WorkspaceInitState

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        super.onCreate(savedInstanceState)

        val workspaceViewModel = ViewModelProvider(
            this,
            ViewModelProvider.AndroidViewModelFactory.getInstance(application),
        )[PurveyorWorkspaceViewModel::class.java]

        setContent {
            val initState by workspaceViewModel.initState.collectAsState()
            when (val state = initState) {
                is WorkspaceInitState.Loading -> MaterialTheme {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                CircularProgressIndicator()
                                Text(
                                    text = "Initializing Purveyor Workspace…",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }
                }

                is WorkspaceInitState.Failed -> MaterialTheme {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "Startup Error: ${state.message}",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                    }
                }

                is WorkspaceInitState.Ready -> {
                    val deps = state.dependencies
                    PurveyorAppRoot(
                        deviceIdentityProvider = deps.deviceIdentityProvider,
                        tokenStore = deps.tokenStore,
                        timeClock = deps.timeClock,
                        syncQueue = deps.syncQueue,
                        eventBus = deps.eventBus,
                        jobCardViewModel = deps.jobCardViewModel,
                        volumeCaptureViewModel = deps.volumeCaptureViewModel,
                        adminPromptsViewModel = deps.adminPromptsViewModel,
                        calendarViewModel = deps.calendarViewModel,
                        chatViewModel = deps.chatViewModel,
                        inventoryViewModel = deps.inventoryViewModel,
                    )
                }
            }
        }
    }
}

@Preview
@Composable
fun AppAndroidPreview() {
    val timeClock = TimeAuthorityClock()
    PurveyorAppRoot(
        deviceIdentityProvider = DeviceIdentityProvider(InMemoryKeyValueStore()),
        tokenStore = EncryptedTokenStore(InMemoryKeyValueStore()),
        timeClock = timeClock,
        syncQueue = OfflineSyncQueue(timeClock),
        eventBus = AuthEventBus(),
    )
}
