package com.twinview.app.ui.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.twinview.app.BuildConfig
import com.twinview.app.R
import com.twinview.app.core.config.AppConfig
import com.twinview.app.databinding.FragmentSettingsBinding
import com.twinview.app.domain.model.AiProviderId
import com.twinview.app.domain.model.AiProvidersConfig
import com.twinview.app.domain.model.Profile
import com.twinview.app.domain.repository.AiRepository
import com.twinview.app.domain.repository.AuthRepository
import com.twinview.app.domain.repository.ProfileRepository
import com.twinview.app.domain.result.AppError
import com.twinview.app.domain.result.AppResult
import com.twinview.app.domain.result.getOrNull
import com.twinview.app.domain.validation.Field
import com.twinview.app.domain.validation.Issue
import com.twinview.app.ui.common.LoadState
import com.twinview.app.ui.common.appViewModels
import com.twinview.app.ui.common.bindChoices
import com.twinview.app.ui.common.bindFieldErrors
import com.twinview.app.ui.common.collectWhileStarted
import com.twinview.app.ui.common.confirm
import com.twinview.app.ui.common.container
import com.twinview.app.ui.common.render
import com.twinview.app.ui.common.showError
import com.twinview.app.ui.common.snack
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

sealed interface SettingsEvent {
    data object Saved : SettingsEvent
    data class Error(val error: AppError) : SettingsEvent
}

class SettingsViewModel(
    private val profiles: ProfileRepository,
    private val auth: AuthRepository,
    private val ai: AiRepository,
) : ViewModel() {
    private val _profile = MutableStateFlow<LoadState<Profile>>(LoadState.Loading)
    val profile: StateFlow<LoadState<Profile>> = _profile.asStateFlow()
    private val _ai = MutableStateFlow<AiProvidersConfig?>(null)
    val aiConfig: StateFlow<AiProvidersConfig?> = _ai.asStateFlow()
    private val _nameError = MutableStateFlow<Issue?>(null)
    val nameError: StateFlow<Issue?> = _nameError.asStateFlow()
    private val _events = Channel<SettingsEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()
    val email: String get() = auth.currentUser.value?.email.orEmpty()
    var preferred: AiProviderId? = null

    init { load() }

    fun load() {
        _profile.value = LoadState.Loading
        viewModelScope.launch {
            _profile.value = when (val r = profiles.getProfile()) {
                is AppResult.Success -> { preferred = r.data.preferredAiProvider; LoadState.Loaded(r.data) }
                is AppResult.Failure -> LoadState.Failed(r.error)
            }
            _ai.value = ai.providers().getOrNull()
        }
    }

    fun save(name: String, org: String, title: String) {
        if (name.isBlank()) { _nameError.value = Issue.REQUIRED; return }
        _nameError.value = null
        viewModelScope.launch {
            when (val r = profiles.updateProfile(name, org, title, preferred)) {
                is AppResult.Success -> { _profile.value = LoadState.Loaded(r.data); _events.send(SettingsEvent.Saved) }
                is AppResult.Failure -> _events.send(SettingsEvent.Error(r.error))
            }
        }
    }

    /** MainActivity observes the signed-out state and routes to the sign-in screen. */
    fun signOut() = viewModelScope.launch { auth.signOut() }
}

class SettingsFragment : Fragment() {
    private var _b: FragmentSettingsBinding? = null
    private val b get() = _b!!
    private val vm by appViewModels { c, _ -> SettingsViewModel(c.profileRepository, c.authRepository, c.aiRepository) }
    private val config: AppConfig by lazy { container.config }
    private var populated = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentSettingsBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        populated = false
        val ctx = requireContext()
        b.tvSignedInAs.text = getString(R.string.signed_in_as, vm.email)
        b.tvVersion.text = getString(R.string.about_version, BuildConfig.VERSION_NAME)
        b.tvBackend.text = if (config.isConfigured) getString(R.string.backend_url, config.supabaseUrl) else getString(R.string.backend_not_configured)
        b.btnSaveProfile.setOnClickListener {
            vm.save(b.etFullName.text.toString(), b.etOrganization.text.toString(), b.etJobTitle.text.toString())
        }
        b.btnSignOut.setOnClickListener { confirm(R.string.sign_out, getString(R.string.sign_out_confirm), R.string.sign_out) { vm.signOut() } }

        collectWhileStarted(vm.profile) { s ->
            b.state.render(s, isEmpty = false, emptyText = "") { vm.load() }
            b.profileForm.visibility = if (s is LoadState.Loaded) View.VISIBLE else View.GONE
            if (s is LoadState.Loaded && !populated) {
                populated = true
                b.etFullName.setText(s.data.fullName)
                b.etOrganization.setText(s.data.organization)
                b.etJobTitle.setText(s.data.jobTitle)
                val options = listOf<AiProviderId?>(null) + AiProviderId.entries
                val labels = listOf(getString(R.string.assistant_provider_auto)) + AiProviderId.entries.map { it.displayName }
                b.acProvider.bindChoices(labels, options.indexOf(vm.preferred)) { vm.preferred = options[it] }
            }
        }
        collectWhileStarted(vm.aiConfig) { cfg ->
            b.tvAi.text = if (cfg == null || cfg.providers.isEmpty()) getString(R.string.ai_providers_none)
            else getString(R.string.ai_providers_available, cfg.providers.joinToString { it.id.displayName })
        }
        collectWhileStarted(vm.nameError) { issue ->
            val errors: Map<Field, Issue> = if (issue == null) emptyMap() else mapOf(Field.FULL_NAME to issue)
            bindFieldErrors(ctx, errors, mapOf(Field.FULL_NAME to b.tilFullName))
        }
        collectWhileStarted(vm.events) { e ->
            when (e) {
                SettingsEvent.Saved -> snack(getString(R.string.profile_saved))
                is SettingsEvent.Error -> showError(e.error)
            }
        }
    }

    override fun onDestroyView() { super.onDestroyView(); _b = null }
}
