package com.twinview.app

import android.content.Intent
import android.view.ViewGroup
import androidx.lifecycle.Lifecycle
import androidx.navigation.fragment.NavHostFragment
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.appbar.MaterialToolbar
import com.twinview.app.databinding.ActivityMainBinding
import com.twinview.app.ui.auth.AuthActivity
import com.twinview.app.ui.main.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies the two activity layouts (activity_auth, activity_main) the way they are really used:
 * by launching the activities, so their FragmentContainerView/NavHostFragment are created by the
 * activity's FragmentManager. Read-only: nothing is signed in, signed out or written.
 */
@RunWith(AndroidJUnit4::class)
class ActivityLaunchTest {

    @Test
    fun authActivityLaunchesWithItsNavHostOnTheLoginScreen() {
        ActivityScenario.launch(AuthActivity::class.java).use { scenario ->
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            scenario.onActivity { activity ->
                val host = activity.supportFragmentManager.findFragmentById(R.id.authNavHost)
                assertNotNull("authNavHost must be a NavHostFragment", host as? NavHostFragment)
                assertEquals(R.id.loginFragment, (host as NavHostFragment).navController.currentDestination?.id)
            }
        }
    }

    /**
     * MainActivity is only shown with a valid session (otherwise it redirects to AuthActivity by
     * design). The test does not sign in; it is skipped - reported as such, not passed - on a device
     * without a session.
     */
    @Test
    fun mainActivityLaunchesWithToolbarBottomNavAndDashboard() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as TwinViewApp
        assumeTrue("No signed-in session on this device; MainActivity redirects to sign-in by design",
            app.container.authRepository.currentUser.value != null)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            scenario.onActivity { activity ->
                val host = activity.supportFragmentManager.findFragmentById(R.id.mainNavHost)
                assertNotNull("mainNavHost must be a NavHostFragment", host as? NavHostFragment)
                val nav = (host as NavHostFragment).navController
                assertEquals(R.id.dashboardFragment, nav.currentDestination?.id)
                assertNotNull(activity.findViewById<MaterialToolbar>(R.id.toolbar))
                assertNotNull(activity.findViewById<BottomNavigationView>(R.id.bottomNav))
                // The Milestone 1 entry point is reachable from the main navigation graph.
                nav.navigate(R.id.machineCaptureFragment)
                assertEquals(R.id.machineCaptureFragment, nav.currentDestination?.id)
            }
        }
    }

    /**
     * Session-independent check that MainActivity itself launches and applies its routing rule:
     * with no session it must hand over to AuthActivity. (Gradle's connectedAndroidTest installs a
     * fresh app and uninstalls it afterwards, so on CI there is never a session.)
     */
    @Test
    fun mainActivityWithoutSessionLaunchesAndRedirectsToSignIn() {
        val instr = InstrumentationRegistry.getInstrumentation()
        val app = instr.targetContext.applicationContext as TwinViewApp
        assumeTrue("A session exists; covered by mainActivityLaunchesWithToolbarBottomNavAndDashboard",
            app.container.authRepository.currentUser.value == null)
        val monitor = instr.addMonitor(AuthActivity::class.java.name, null, false)
        try {
            instr.targetContext.startActivity(
                Intent(instr.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            val auth = instr.waitForMonitorWithTimeout(monitor, 10_000)
            assertNotNull("MainActivity must redirect to AuthActivity when signed out", auth)
            auth.finish()
        } finally {
            instr.removeMonitor(monitor)
        }
    }

    /**
     * activity_main inflated the way the platform requires: by a real FragmentActivity's
     * fragment-aware LayoutInflater, so its FragmentContainerView creates the NavHostFragment.
     * Runs with or without a session (AuthActivity is used only as the host).
     */
    @Test
    fun activityMainLayoutInflatesInARealFragmentActivity() {
        ActivityScenario.launch(AuthActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val root = activity.findViewById<ViewGroup>(android.R.id.content)
                // Attached to the window: the FragmentManager needs the container in the view tree.
                val b = ActivityMainBinding.inflate(activity.layoutInflater, root, true)
                activity.supportFragmentManager.executePendingTransactions()
                val host = activity.supportFragmentManager.findFragmentById(R.id.mainNavHost)
                assertTrue("mainNavHost must create a NavHostFragment", host is NavHostFragment)
                assertNotNull(b.toolbar)
                assertNotNull(b.bottomNav)
                assertNotNull(b.tvOfflineBanner)
                assertEquals(5, b.bottomNav.menu.size())
                activity.supportFragmentManager.beginTransaction().remove(host!!).commitNow()
                root.removeView(b.root)
            }
        }
    }
}
