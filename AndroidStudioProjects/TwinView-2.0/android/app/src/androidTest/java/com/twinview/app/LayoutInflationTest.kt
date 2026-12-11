package com.twinview.app

import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewbinding.ViewBinding
import com.twinview.app.databinding.FragmentAssetDetailBinding
import com.twinview.app.databinding.FragmentAssetEditBinding
import com.twinview.app.databinding.FragmentAssetListBinding
import com.twinview.app.databinding.FragmentAssistantBinding
import com.twinview.app.databinding.FragmentDashboardBinding
import com.twinview.app.databinding.FragmentForgotPasswordBinding
import com.twinview.app.databinding.FragmentInspectionDetailBinding
import com.twinview.app.databinding.FragmentInspectionFormBinding
import com.twinview.app.databinding.FragmentLoginBinding
import com.twinview.app.databinding.FragmentMachineCaptureBinding
import com.twinview.app.databinding.FragmentMaintenanceEditBinding
import com.twinview.app.databinding.FragmentNameplateReviewBinding
import com.twinview.app.databinding.FragmentRecordListBinding
import com.twinview.app.databinding.FragmentRegisterBinding
import com.twinview.app.databinding.FragmentReportsBinding
import com.twinview.app.databinding.FragmentSettingsBinding
import com.twinview.app.databinding.ItemAssetBinding
import com.twinview.app.databinding.ItemCaptureBinding
import com.twinview.app.databinding.ItemChatMessageBinding
import com.twinview.app.databinding.ItemChecklistBinding
import com.twinview.app.databinding.ItemImageThumbBinding
import com.twinview.app.databinding.ItemKvBinding
import com.twinview.app.databinding.ItemNameplateFieldBinding
import com.twinview.app.databinding.ItemRecordBinding
import com.twinview.app.databinding.ItemReportBinding
import com.twinview.app.databinding.ItemStatBarBinding
import com.twinview.app.databinding.ViewStatTileBinding
import com.twinview.app.databinding.ViewStateBinding
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Regression test for the Add Asset crash (ClassCastException in FragmentAssetEditBinding.bind:
 * the included view_state.xml and fragment_asset_edit.xml both declared id "progress").
 *
 * Inflates and binds EVERY layout of the app with the real TwinView theme on a device/emulator.
 * Any id collision across includes, wrong view type for a binding field, missing style attribute
 * or theme problem fails here instead of crashing a screen at runtime.
 * Run: ./gradlew :app:connectedDebugAndroidTest
 */
@RunWith(AndroidJUnit4::class)
class LayoutInflationTest {

    private val bindings: List<Pair<String, (LayoutInflater, ViewGroup) -> ViewBinding>> = listOf(
            "fragment_asset_detail" to { i: LayoutInflater, p: ViewGroup -> FragmentAssetDetailBinding.inflate(i, p, false) },
            "fragment_asset_edit" to { i: LayoutInflater, p: ViewGroup -> FragmentAssetEditBinding.inflate(i, p, false) },
            "fragment_asset_list" to { i: LayoutInflater, p: ViewGroup -> FragmentAssetListBinding.inflate(i, p, false) },
            "fragment_assistant" to { i: LayoutInflater, p: ViewGroup -> FragmentAssistantBinding.inflate(i, p, false) },
            "fragment_dashboard" to { i: LayoutInflater, p: ViewGroup -> FragmentDashboardBinding.inflate(i, p, false) },
            "fragment_forgot_password" to { i: LayoutInflater, p: ViewGroup -> FragmentForgotPasswordBinding.inflate(i, p, false) },
            "fragment_inspection_detail" to { i: LayoutInflater, p: ViewGroup -> FragmentInspectionDetailBinding.inflate(i, p, false) },
            "fragment_inspection_form" to { i: LayoutInflater, p: ViewGroup -> FragmentInspectionFormBinding.inflate(i, p, false) },
            "fragment_login" to { i: LayoutInflater, p: ViewGroup -> FragmentLoginBinding.inflate(i, p, false) },
            "fragment_machine_capture" to { i: LayoutInflater, p: ViewGroup -> FragmentMachineCaptureBinding.inflate(i, p, false) },
            "fragment_nameplate_review" to { i: LayoutInflater, p: ViewGroup -> FragmentNameplateReviewBinding.inflate(i, p, false) },
            "fragment_maintenance_edit" to { i: LayoutInflater, p: ViewGroup -> FragmentMaintenanceEditBinding.inflate(i, p, false) },
            "fragment_record_list" to { i: LayoutInflater, p: ViewGroup -> FragmentRecordListBinding.inflate(i, p, false) },
            "fragment_register" to { i: LayoutInflater, p: ViewGroup -> FragmentRegisterBinding.inflate(i, p, false) },
            "fragment_reports" to { i: LayoutInflater, p: ViewGroup -> FragmentReportsBinding.inflate(i, p, false) },
            "fragment_settings" to { i: LayoutInflater, p: ViewGroup -> FragmentSettingsBinding.inflate(i, p, false) },
            "item_asset" to { i: LayoutInflater, p: ViewGroup -> ItemAssetBinding.inflate(i, p, false) },
            "item_capture" to { i: LayoutInflater, p: ViewGroup -> ItemCaptureBinding.inflate(i, p, false) },
            "item_nameplate_field" to { i: LayoutInflater, p: ViewGroup -> ItemNameplateFieldBinding.inflate(i, p, false) },
            "item_chat_message" to { i: LayoutInflater, p: ViewGroup -> ItemChatMessageBinding.inflate(i, p, false) },
            "item_checklist" to { i: LayoutInflater, p: ViewGroup -> ItemChecklistBinding.inflate(i, p, false) },
            "item_image_thumb" to { i: LayoutInflater, p: ViewGroup -> ItemImageThumbBinding.inflate(i, p, false) },
            "item_kv" to { i: LayoutInflater, p: ViewGroup -> ItemKvBinding.inflate(i, p, false) },
            "item_record" to { i: LayoutInflater, p: ViewGroup -> ItemRecordBinding.inflate(i, p, false) },
            "item_report" to { i: LayoutInflater, p: ViewGroup -> ItemReportBinding.inflate(i, p, false) },
            "item_stat_bar" to { i: LayoutInflater, p: ViewGroup -> ItemStatBarBinding.inflate(i, p, false) },
            "view_stat_tile" to { i: LayoutInflater, p: ViewGroup -> ViewStatTileBinding.inflate(i, p, false) },
            "view_state" to { i: LayoutInflater, p: ViewGroup -> ViewStateBinding.inflate(i, p, false) },
    )

    /**
     * Layouts deliberately NOT inflated standalone. Each hosts a NavHostFragment in a
     * FragmentContainerView (`authNavHost`, `mainNavHost`); FragmentContainerView must be inflated
     * by a FragmentActivity's FragmentManager, so inflating it with a plain themed context always
     * throws InflateException. That is expected platform behaviour, not a bug in the layouts.
     * Both are verified by launching the real activities in [ActivityLaunchTest].
     */
    private val activityHostedLayouts = setOf("activity_auth", "activity_main")

    @Test
    fun everyLayoutIsCoveredByThisTestOrAnActivityLaunch() {
        val appLayouts = R.layout::class.java.fields.map { it.name }.filter(::isAppLayout).toSet()
        val tested = bindings.map { it.first }.toSet()
        assertTrue("Excluded layouts must exist: $activityHostedLayouts", appLayouts.containsAll(activityHostedLayouts))
        val uncovered = appLayouts - tested - activityHostedLayouts
        assertTrue("Layouts without a test: $uncovered", uncovered.isEmpty())
    }

    /** App layouts are the ones with a generated ViewBinding class in this package. */
    private fun isAppLayout(name: String): Boolean {
        val cls = name.split('_').joinToString("") { it.replaceFirstChar(Char::uppercase) } + "Binding"
        return runCatching { Class.forName("com.twinview.app.databinding.$cls") }.isSuccess
    }

    @Test
    fun everyLayoutInflatesAndBindsWithTheAppTheme() {
        val context = ContextThemeWrapper(
            InstrumentationRegistry.getInstrumentation().targetContext,
            R.style.Theme_TwinView,
        )
        val inflater = LayoutInflater.from(context)
        val failures = mutableListOf<String>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val parent = FrameLayout(context)
            for ((name, inflate) in bindings) {
                runCatching { inflate(inflater, parent) }.onFailure { failures += "$name: $it" }
            }
        }
        assertTrue("Layouts failed to inflate/bind:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun formScreensBindTheirOwnProgressBarNotTheSharedStatePanel() {
        val context = ContextThemeWrapper(
            InstrumentationRegistry.getInstrumentation().targetContext,
            R.style.Theme_TwinView,
        )
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val inflater = LayoutInflater.from(context)
            val parent = FrameLayout(context)
            val asset = FragmentAssetEditBinding.inflate(inflater, parent, false)
            assertTrue(asset.progress !== asset.state.stateProgress)
            val maintenance = FragmentMaintenanceEditBinding.inflate(inflater, parent, false)
            assertTrue(maintenance.progress !== maintenance.state.stateProgress)
            val inspection = FragmentInspectionFormBinding.inflate(inflater, parent, false)
            assertTrue(inspection.progress !== inspection.state.stateProgress)
        }
    }
}
