package com.twinview.app.ui.main

import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.navigation.NavController
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.ui.AppBarConfiguration
import androidx.navigation.ui.NavigationUI
import androidx.navigation.ui.navigateUp
import androidx.navigation.ui.setupActionBarWithNavController
import androidx.navigation.ui.setupWithNavController
import com.twinview.app.R
import com.twinview.app.TwinViewApp
import com.twinview.app.databinding.ActivityMainBinding
import com.twinview.app.ui.auth.AuthActivity
import com.twinview.app.ui.common.collectWhileStarted

/**
 * Launcher and signed-in shell: toolbar, offline banner, bottom navigation and the nav_main graph.
 * Sends the user to [AuthActivity] whenever there is no valid session (including when a token
 * refresh is rejected while the app is open).
 */
class MainActivity : AppCompatActivity() {
    private lateinit var b: ActivityMainBinding
    private lateinit var nav: NavController
    private lateinit var appBar: AppBarConfiguration
    private val container by lazy { (application as TwinViewApp).container }

    private val topLevel = setOf(
        R.id.dashboardFragment, R.id.assetListFragment, R.id.inspectionListFragment,
        R.id.assistantFragment, R.id.reportsFragment,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (container.authRepository.currentUser.value == null) {
            goToAuth()
            return
        }
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        ViewCompat.setOnApplyWindowInsetsListener(b.mainRoot) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            b.toolbar.updatePadding(top = bars.top)
            b.mainRoot.updatePadding(left = bars.left, right = bars.right)
            insets
        }
        setSupportActionBar(b.toolbar)

        nav = (supportFragmentManager.findFragmentById(R.id.mainNavHost) as NavHostFragment).navController
        appBar = AppBarConfiguration(topLevel)
        setupActionBarWithNavController(nav, appBar)
        b.bottomNav.setupWithNavController(nav)
        nav.addOnDestinationChangedListener { _, dest, _ ->
            b.bottomNav.visibility = if (dest.id in topLevel) View.VISIBLE else View.GONE
        }

        collectWhileStarted(container.networkMonitor.online) { online ->
            b.tvOfflineBanner.visibility = if (online) View.GONE else View.VISIBLE
        }
        collectWhileStarted(container.authRepository.currentUser) { user -> if (user == null) goToAuth() }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main_toolbar, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        // The toolbar Up arrow (android.R.id.home) is handled by onSupportNavigateUp(); it is not a
        // nav destination, so passing it to NavigationUI throws IllegalArgumentException.
        if (item.itemId == android.R.id.home) return super.onOptionsItemSelected(item)
        return NavigationUI.onNavDestinationSelected(item, nav) || super.onOptionsItemSelected(item)
    }

    override fun onSupportNavigateUp(): Boolean = nav.navigateUp(appBar) || super.onSupportNavigateUp()

    private fun goToAuth() {
        startActivity(Intent(this, AuthActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}
