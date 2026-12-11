package com.twinview.app.ui.auth

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.twinview.app.R
import com.twinview.app.databinding.FragmentForgotPasswordBinding
import com.twinview.app.databinding.FragmentLoginBinding
import com.twinview.app.databinding.FragmentRegisterBinding
import com.twinview.app.domain.validation.Field
import com.twinview.app.ui.common.appViewModels
import com.twinview.app.ui.common.applySystemBarPadding
import com.twinview.app.ui.common.bindFieldErrors
import com.twinview.app.ui.common.collectWhileStarted
import com.twinview.app.ui.common.snack
import com.twinview.app.ui.common.toMessage
import com.twinview.app.ui.main.MainActivity

private fun Fragment.handleAuthEvent(event: AuthEvent) {
    when (event) {
        AuthEvent.SignedIn -> {
            startActivity(Intent(requireContext(), MainActivity::class.java))
            requireActivity().finish()
        }
        is AuthEvent.ConfirmationSent -> MaterialAlertDialogBuilder(requireContext())
            .setMessage(getString(R.string.confirm_email_sent, event.email))
            .setPositiveButton(R.string.back_to_sign_in) { _, _ -> findNavController().popBackStack(R.id.loginFragment, false) }
            .setCancelable(false)
            .show()
        is AuthEvent.ResetSent -> MaterialAlertDialogBuilder(requireContext())
            .setMessage(getString(R.string.reset_link_sent, event.email))
            .setPositiveButton(R.string.back_to_sign_in) { _, _ -> findNavController().popBackStack() }
            .show()
        is AuthEvent.Failed -> snack(event.error.toMessage(requireContext()), long = true)
    }
}

class LoginFragment : Fragment() {
    private var _b: FragmentLoginBinding? = null
    private val b get() = _b!!
    private val vm by appViewModels { c, _ -> LoginViewModel(c.signIn) }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentLoginBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        b.root.applySystemBarPadding()
        val submit = { vm.submit(b.etEmail.text.toString(), b.etPassword.text.toString()) }
        b.btnSignIn.setOnClickListener { submit() }
        b.etPassword.setOnEditorActionListener { _, id, _ -> (id == EditorInfo.IME_ACTION_DONE).also { if (it) submit() } }
        b.btnForgot.setOnClickListener { findNavController().navigate(R.id.toForgot) }
        b.btnGoRegister.setOnClickListener { findNavController().navigate(R.id.toRegister) }

        collectWhileStarted(vm.state) { s ->
            b.progress.visibility = if (s.loading) View.VISIBLE else View.GONE
            b.btnSignIn.isEnabled = !s.loading
            bindFieldErrors(requireContext(), s.fieldErrors, mapOf(Field.EMAIL to b.tilEmail, Field.PASSWORD to b.tilPassword))
        }
        collectWhileStarted(vm.events) { handleAuthEvent(it) }
    }

    override fun onDestroyView() { super.onDestroyView(); _b = null }
}

class RegisterFragment : Fragment() {
    private var _b: FragmentRegisterBinding? = null
    private val b get() = _b!!
    private val vm by appViewModels { c, _ -> RegisterViewModel(c.register) }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentRegisterBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        b.root.applySystemBarPadding()
        b.btnCreate.setOnClickListener {
            vm.submit(b.etFullName.text.toString(), b.etEmail.text.toString(), b.etPassword.text.toString(), b.etConfirm.text.toString())
        }
        b.btnGoSignIn.setOnClickListener { findNavController().popBackStack() }
        collectWhileStarted(vm.state) { s ->
            b.progress.visibility = if (s.loading) View.VISIBLE else View.GONE
            b.btnCreate.isEnabled = !s.loading
            bindFieldErrors(
                requireContext(), s.fieldErrors,
                mapOf(Field.FULL_NAME to b.tilFullName, Field.EMAIL to b.tilEmail, Field.PASSWORD to b.tilPassword,
                    Field.CONFIRM_PASSWORD to b.tilConfirm),
            )
        }
        collectWhileStarted(vm.events) { handleAuthEvent(it) }
    }

    override fun onDestroyView() { super.onDestroyView(); _b = null }
}

class ForgotPasswordFragment : Fragment() {
    private var _b: FragmentForgotPasswordBinding? = null
    private val b get() = _b!!
    private val vm by appViewModels { c, _ -> ForgotPasswordViewModel(c.resetPassword) }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentForgotPasswordBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        b.root.applySystemBarPadding()
        b.btnSend.setOnClickListener { vm.submit(b.etEmail.text.toString()) }
        b.btnBack.setOnClickListener { findNavController().popBackStack() }
        collectWhileStarted(vm.state) { s ->
            b.progress.visibility = if (s.loading) View.VISIBLE else View.GONE
            b.btnSend.isEnabled = !s.loading
            bindFieldErrors(requireContext(), s.fieldErrors, mapOf(Field.EMAIL to b.tilEmail))
        }
        collectWhileStarted(vm.events) { handleAuthEvent(it) }
    }

    override fun onDestroyView() { super.onDestroyView(); _b = null }
}
