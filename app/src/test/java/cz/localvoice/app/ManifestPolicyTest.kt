package cz.localvoice.app

import android.Manifest
import android.content.ComponentName
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

// A new permission, backup or plain HTTP traffic must be a deliberate change to this test.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ManifestPolicyTest {
    private val context = RuntimeEnvironment.getApplication()

    @Test fun requestsOnlyTheMicrophoneNetworkAndForegroundMediaPlayback() {
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        // AndroidX adds a signature permission in the app's own namespace for unexported receivers.
        val requested = info.requestedPermissions.orEmpty().filterNot { it.startsWith("${context.packageName}.") }.toSet()
        assertEquals(setOf(
            Manifest.permission.INTERNET,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.FOREGROUND_SERVICE,
            Manifest.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK,
        ), requested)
    }

    @Test fun keepsDataOutOfBackupsAndPlainHttp() {
        val flags = context.applicationInfo.flags
        assertEquals(0, flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
        assertEquals(0, flags and ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC)
    }

    @Test fun onlyTheSystemCanBindTheFloatingMicrophone() {
        val service = context.packageManager.getServiceInfo(
            ComponentName(context, VoiceAccessibilityService::class.java), 0,
        )
        assertEquals(Manifest.permission.BIND_ACCESSIBILITY_SERVICE, service.permission)
        assertFalse(service.exported && service.permission == null)
    }
}
