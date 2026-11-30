package com.meshlit.qualification

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.meshlit.ui.modern.ShardingSettingsScreen
import com.meshlit.ui.theme.MeshlitTheme
import org.junit.Rule
import org.junit.Test
import java.io.File

class ClusterPanelUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun roleTabsExposeTheMatchingControls() {
        compose.setContent { MeshlitTheme { ShardingSettingsScreen {} } }
        compose.onNodeWithText("Coordinate").assertIsSelected()
        compose.onNodeWithText("Start worker").assertDoesNotExist()
        capture("coordinate")
        compose.onNodeWithText("Host a worker").performClick().assertIsSelected()
        compose.onNodeWithText("Show pairing QR").assertExists()
        compose.onNodeWithText("Scan worker QR").assertDoesNotExist()
        capture("worker")
        compose.onNodeWithText("Coordinate").performClick()
        compose.onNodeWithTag("sharding-settings-list").performScrollToNode(hasText("Scan worker QR"))
        compose.onNodeWithText("Scan worker QR").assertExists()
    }

    private fun capture(role: String) {
        File(compose.activity.cacheDir, "cluster-ui-$role.png").outputStream().use { output ->
            check(compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, output))
        }
    }
}
