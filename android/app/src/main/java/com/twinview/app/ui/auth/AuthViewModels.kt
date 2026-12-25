package com.twinview.app.ui.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.twinview.app.domain.repository.SignUpOutcome
import com.twinview.app.domain.result.AppError
import com.twinview.app.domain.result.AppResult
import com.twinview.app.domain.usecase.RegisterUseCase
import com.twinview.app.domain.usecase.ResetPasswordUseCase
import com.twinview.app.domain.usecase.SignInUseCase
import com.twinview.app.domain.validation.FieldErrors
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

data class AuthFormState(val loading: Boolean = false, val fieldErrors: FieldErrors = emptyMap())

sealed interface AuthEvent {
    data object SignedIn : AuthEvent
    data class ConfirmationSent(val email: String) : AuthEvent
    data class ResetSent(val email: String) : AuthEvent
    data class Failed(val error: AppError) : AuthEvent
}

/** Shared mechanics: one request at a time, field errors in state, everything else as events. */
abstract class AuthFormViewModel : ViewModel() {
    protected val _state = MutableStateFlow(AuthFormState())
    val state: StateFlow<AuthFormState> = _state.asStateFlow()
    private val _events = Channel<AuthEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    protected fun <T> submit(block: suspend () -> AppResult<T>, onSuccess: (T) -> AuthEvent) {
        if (_state.value.loading) return
        _state.value = AuthFormState(loading = true)
        viewModelScope.launch {
            when (val r = block()) {
                is AppResult.Success -> {
                    _state.value = AuthFormState()
                    _events.send(onSuccess(r.data))
                }
                is AppResult.Failure -> {
                    val fields = (r.error as? AppError.Validation)?.fields.orEmpty()
                    _state.value = AuthFormState(fieldErrors = fields)
                    if (fields.isEmpty()) _events.send(AuthEvent.Failed(r.error))
                }
            }
        }
    }
}

class LoginViewModel(private val signIn: SignInUseCase) : AuthFormViewModel() {
    fun submit(email: String, password: String) = submit({ signIn(email, password) }) { AuthEvent.SignedIn }
}

class RegisterViewModel(private val register: RegisterUseCase) : AuthFormViewModel() {
    fun submit(name: String, email: String, password: String, confirm: String) =
        submit({ register(name, email, password, confirm) }) { outcome ->
            when (outcome) {
                is SignUpOutcome.SignedIn -> AuthEvent.SignedIn
                is SignUpOutcome.ConfirmationRequired -> AuthEvent.ConfirmationSent(outcome.email)
            }
        }
}

class ForgotPasswordViewModel(private val reset: ResetPasswordUseCase) : AuthFormViewModel() {
    fun submit(email: String) = submit({ reset(email) }) { AuthEvent.ResetSent(email.trim()) }
}
