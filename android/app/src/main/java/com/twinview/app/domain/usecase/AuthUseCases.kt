package com.twinview.app.domain.usecase

import com.twinview.app.domain.model.User
import com.twinview.app.domain.repository.AuthRepository
import com.twinview.app.domain.repository.SignUpOutcome
import com.twinview.app.domain.result.AppError
import com.twinview.app.domain.result.AppResult
import com.twinview.app.domain.validation.Field
import com.twinview.app.domain.validation.Issue
import com.twinview.app.domain.validation.Rules
import com.twinview.app.domain.validation.Validator

class SignInUseCase(private val auth: AuthRepository) {
    suspend operator fun invoke(email: String, password: String): AppResult<User> {
        val v = Validator()
        v.required(Field.EMAIL, email)
        v.check(Field.EMAIL, email.isBlank() || Rules.isEmail(email), Issue.INVALID_EMAIL)
        v.required(Field.PASSWORD, password)
        if (v.result.isNotEmpty()) return AppResult.Failure(AppError.Validation(v.result))
        return auth.signIn(email.trim().lowercase(), password)
    }
}

class RegisterUseCase(private val auth: AuthRepository) {
    suspend operator fun invoke(fullName: String, email: String, password: String, confirm: String): AppResult<SignUpOutcome> {
        val v = Validator()
        v.required(Field.FULL_NAME, fullName)
        v.maxLength(Field.FULL_NAME, fullName, 120)
        v.required(Field.EMAIL, email)
        v.check(Field.EMAIL, email.isBlank() || Rules.isEmail(email), Issue.INVALID_EMAIL)
        Rules.passwordIssue(password)?.let { v.check(Field.PASSWORD, false, it) }
        v.check(Field.CONFIRM_PASSWORD, password == confirm, Issue.PASSWORDS_DIFFER)
        if (v.result.isNotEmpty()) return AppResult.Failure(AppError.Validation(v.result))
        return auth.signUp(email.trim().lowercase(), password, fullName.trim())
    }
}

class ResetPasswordUseCase(private val auth: AuthRepository) {
    suspend operator fun invoke(email: String): AppResult<Unit> {
        if (!Rules.isEmail(email)) {
            return AppResult.Failure(AppError.Validation(mapOf(Field.EMAIL to Issue.INVALID_EMAIL)))
        }
        return auth.sendPasswordReset(email.trim().lowercase())
    }
}
