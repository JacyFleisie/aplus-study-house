package com.aplusstudyhouse.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Authentication Repository for A+ Study House
 *
 * - When Supabase is configured: uses real Supabase Auth via REST API
 * - When Supabase is NOT configured: falls back to mock data
 */
data class AuthResult(
    val success: Boolean,
    val message: String,
    val user: MockUser? = null,
    val authToken: String? = null
)

/**
 * Password-reset email switch.
 *
 * Email is OFF for now: Jacy asked the app to work from start to finish with no
 * email at all. While this is false:
 *  - no password reset email is requested from Supabase;
 *  - the "Forgot Password?" link, its screen and the "Change Password" / "Email
 *    yourself a reset link" items are hidden;
 *  - no "check your email" screen can be reached.
 *
 * Login and signup still work because "Confirm email" is OFF in Supabase
 * (mailer_autoconfirm = true), so signup sends no confirmation mail.
 *
 * To turn password reset emails back on later:
 *  1. Set PASSWORD_RESET_EMAIL_ENABLED to true below.
 *  2. Make sure the Supabase project can send auth emails (SMTP configured).
 * The Forgot Password link/screen and Change Password screen turn back on
 * automatically because they check this same flag.
 */
const val PASSWORD_RESET_EMAIL_ENABLED = false

object AuthRepository {
    // Current logged-in user
    private var currentUser: MockUser? = null
    private var currentAuthToken: String? = null
    private var currentRefreshToken: String? = null

    private fun isUsingBackend(): Boolean = SupabaseConfig.isConfigured()

    // ============================================
    // SIGN IN
    // ============================================
    suspend fun signIn(
        email: String,
        password: String
    ): AuthResult =
        withContext(Dispatchers.IO) {
            if (isUsingBackend()) {
                signInWithSupabase(email, password)
            } else {
                // No backend configured — only allowed in debug builds.
                if (com.aplusstudyhouse.app.BuildConfig.DEBUG) {
                    signInWithMock(email, password)
                } else {
                    AuthResult(false, "Server not configured. Please contact the office.")
                }
            }
        }

    /**
     * Demo sign-in — always uses mock data, bypasses Supabase.
     * Used by the quick-access demo buttons on the login screen.
     */
    fun demoSignIn(
        email: String,
        password: String
    ): AuthResult {
        // Release builds never allow mock sign-in — defense in depth.
        if (!com.aplusstudyhouse.app.BuildConfig.DEBUG) {
            return AuthResult(false, "Demo access is not available.")
        }
        val user = mockUsers.find { it.email.equals(email, ignoreCase = true) }
        return when {
            user == null -> AuthResult(false, "No account found with this email address")
            user.password != password -> AuthResult(false, "Incorrect password. Please try again.")
            else -> {
                currentUser = user
                AuthResult(true, "Login successful", user)
            }
        }
    }

    private suspend fun signInWithSupabase(
        email: String,
        password: String
    ): AuthResult {
        return try {
            val body =
                JSONObject().apply {
                    put("email", email)
                    put("password", password)
                }

            val response = SupabaseConfig.supabaseAuth("token?grant_type=password", body.toString())

            if (response == null) {
                return AuthResult(false, "Network error. Check your connection.")
            }

            // Check for error
            if (response.has("error")) {
                val errorMsg = response.getString("error")
                return when {
                    errorMsg.contains("Invalid login credentials") ->
                        AuthResult(false, "Invalid email or password. Please try again.")
                    errorMsg.contains("Email not confirmed") ->
                        AuthResult(false, "Please contact the school office for help with your account.")
                    else -> AuthResult(false, "Login failed: $errorMsg")
                }
            }

            val accessToken = response.optString("access_token", "")
            val refreshToken = response.optString("refresh_token", "")
            val userId = response.optJSONObject("user")?.optString("id", "") ?: ""

            if (accessToken.isEmpty() || userId.isEmpty()) {
                return AuthResult(false, "Login failed — no session created.")
            }

            // Fetch profile from database
            currentAuthToken = accessToken
            currentRefreshToken = refreshToken
            val profileResult =
                SupabaseConfig.supabaseGet(
                    table = "profiles",
                    query = "id=eq.$userId&select=*",
                    authToken = accessToken
                )

            if (profileResult == null || profileResult == "[]") {
                // Profiles are created by the handle_new_user trigger as waiting.
                // Never auto-create an active profile from the client.
                return AuthResult(false, "Profile not found. Please contact the office.")
            }

            val profilesArray = org.json.JSONArray(profileResult)
            if (profilesArray.length() == 0) {
                return AuthResult(false, "Profile not found. Please contact the office.")
            }

            val user = parseProfile(profilesArray.getJSONObject(0))

            currentUser = user
            AuthResult(true, "Login successful", user, accessToken)
        } catch (e: Exception) {
            AuthResult(false, "Login failed: ${e.message}")
        }
    }

    private fun signInWithMock(
        email: String,
        password: String
    ): AuthResult {
        val user = mockUsers.find { it.email.equals(email, ignoreCase = true) }

        return when {
            user == null -> AuthResult(false, "No account found with this email address")
            user.password != password -> AuthResult(false, "Incorrect password. Please try again.")
            else -> {
                currentUser = user
                AuthResult(true, "Login successful", user)
            }
        }
    }

    // ============================================
    // CREATE ACCOUNT
    // ============================================
    suspend fun createAccount(
        fullName: String,
        email: String,
        phone: String,
        password: String,
        childName: String = ""
    ): AuthResult =
        withContext(Dispatchers.IO) {
            if (isUsingBackend()) {
                createAccountWithSupabase(fullName, email, phone, password, childName)
            } else {
                if (com.aplusstudyhouse.app.BuildConfig.DEBUG) {
                    createAccountWithMock(fullName, email, phone, password)
                } else {
                    AuthResult(false, "Server not configured. Please contact the office.")
                }
            }
        }

    private suspend fun createAccountWithSupabase(
        fullName: String,
        email: String,
        phone: String,
        password: String,
        childName: String
    ): AuthResult {
        return try {
            val body =
                JSONObject().apply {
                    put("email", email)
                    put("password", password)
                    put(
                        "data",
                        JSONObject().apply {
                            put("full_name", fullName)
                            put("phone", phone)
                            put("role", "parent")
                            put("child_name", childName)
                        }
                    )
                }

            // Email is off: Supabase "Confirm email" is OFF in the live project,
            // so this signup call creates an active account and sends no email.
            // Do not add a resend/confirmation call while email is off.
            val response = SupabaseConfig.supabaseAuth("signup", body.toString())

            if (response == null) {
                return AuthResult(false, "Network error. Check your connection.")
            }

            if (response.has("error")) {
                val errorMsg = response.getString("error")
                return when {
                    errorMsg.contains("already registered") ->
                        AuthResult(false, "An account with this email already exists")
                    errorMsg.contains("weak") ->
                        AuthResult(false, "Password is too weak. Use at least 8 characters.")
                    errorMsg.contains("email", ignoreCase = true) ->
                        AuthResult(false, "Could not create the account. Please contact the school office for help.")
                    else -> AuthResult(false, "Could not create the account. Please try again.")
                }
            }

            val userId = response.optJSONObject("user")?.optString("id", "") ?: ""

            AuthResult(
                success = true,
                message = "Account created successfully! You can now log in.",
                user =
                    MockUser(
                        id = userId,
                        fullName = fullName,
                        email = email,
                        phone = phone,
                        password = "",
                        role = UserRole.PARENT
                    )
            )
        } catch (e: Exception) {
            AuthResult(false, "Account creation failed: ${e.message}")
        }
    }

    private fun createAccountWithMock(
        fullName: String,
        email: String,
        phone: String,
        password: String
    ): AuthResult {
        val existingUser = mockUsers.find { it.email.equals(email, ignoreCase = true) }
        if (existingUser != null) {
            return AuthResult(false, "An account with this email already exists")
        }

        val newUser =
            MockUser(
                id = "P${String.format("%03d", mockUsers.filter { it.role == UserRole.PARENT }.size + 1)}",
                fullName = fullName,
                email = email,
                phone = phone,
                password = password,
                role = UserRole.PARENT
            )
        mockUsers.add(newUser)

        return AuthResult(true, "Account created successfully! You can now log in.", newUser)
    }

    // ============================================
    // RESET PASSWORD
    // ============================================
    // Hidden while PASSWORD_RESET_EMAIL_ENABLED is false. If called anyway, it
    // returns a plain office message and never asks Supabase to send an email.
    suspend fun resetPassword(email: String): AuthResult =
        withContext(Dispatchers.IO) {
            if (!PASSWORD_RESET_EMAIL_ENABLED) {
                return@withContext AuthResult(
                    false,
                    "Password resets are handled by the school office. Please contact the office."
                )
            }
            if (isUsingBackend()) {
                resetPasswordWithSupabase(email)
            } else {
                if (com.aplusstudyhouse.app.BuildConfig.DEBUG) {
                    resetPasswordWithMock(email)
                } else {
                    AuthResult(false, "Server not configured. Please contact the office.")
                }
            }
        }

    private suspend fun resetPasswordWithSupabase(email: String): AuthResult {
        return try {
            val body =
                JSONObject().apply {
                    put("email", email)
                }
            // GoTrue's password-recovery endpoint is /recover (not forgot_password)
            val response = SupabaseConfig.supabaseAuth("recover", body.toString())

            // A null response means the request failed without a parseable body —
            // treat it as an error instead of a false success.
            if (response == null) {
                AuthResult(false, "Could not reach the server. Please check your connection and try again.")
            } else if (response.has("error")) {
                AuthResult(false, "Failed to send reset link: ${response.getString("error")}")
            } else {
                AuthResult(true, "Password reset link sent to $email")
            }
        } catch (e: Exception) {
            AuthResult(false, "Failed to send reset link: ${e.message}")
        }
    }

    private fun resetPasswordWithMock(email: String): AuthResult {
        val user = mockUsers.find { it.email.equals(email, ignoreCase = true) }
        return when {
            user == null -> AuthResult(false, "No account found with this email address")
            else -> AuthResult(true, "Password reset link sent to $email")
        }
    }

    // ============================================
    // SESSION MANAGEMENT
    // ============================================
    // SESSION RESTORE (Remember Me)
    // ============================================

    /**
     * Attempts to restore a previously saved session (Remember Me).
     * Returns true if a valid session was restored.
     */
    suspend fun restoreSession(context: Context): Boolean =
        withContext(Dispatchers.IO) {
            if (!SessionStore.isRememberMeEnabled(context)) return@withContext false

            val cachedUser = SessionStore.getCachedUser(context) ?: return@withContext false

            if (isUsingBackend()) {
                // Try to refresh the token silently
                val refreshToken = SessionStore.getRefreshToken(context)
                if (refreshToken.isNullOrEmpty()) return@withContext false

                return@withContext try {
                    val refreshed = refreshAccessToken(refreshToken)
                    if (refreshed) {
                        // Always reload the profile so account_status (waiting/active)
                        // is fresh instead of the cached default.
                        currentUser = cachedUser
                        val fresh = refreshCurrentProfile()
                        if (fresh != null) {
                            currentUser = fresh
                            true
                        } else {
                            currentUser = null
                            SessionStore.clear(context)
                            false
                        }
                    } else {
                        // Refresh failed — clear stale session
                        SessionStore.clear(context)
                        false
                    }
                } catch (e: Exception) {
                    SessionStore.clear(context)
                    false
                }
            } else {
                // Mock mode — restore cached user directly
                currentUser = cachedUser
                true
            }
        }

    /** Refreshes the access token using the stored refresh token. */
    private suspend fun refreshAccessToken(refreshToken: String): Boolean {
        return try {
            val body =
                JSONObject().apply {
                    put("refresh_token", refreshToken)
                }
            val response =
                SupabaseConfig.supabaseAuth("token?grant_type=refresh_token", body.toString())
                    ?: return false

            if (response.has("error")) return false

            val newAccessToken = response.optString("access_token", "")
            val newRefreshToken = response.optString("refresh_token", "")

            if (newAccessToken.isEmpty()) return false

            currentAuthToken = newAccessToken
            if (newRefreshToken.isNotEmpty()) {
                currentRefreshToken = newRefreshToken
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    fun signOut(context: Context? = null) {
        currentUser = null
        currentAuthToken = null
        currentRefreshToken = null
        // Clear remember-me session if context provided
        context?.let { SessionStore.clear(it) }
    }

    /** Replace the in-memory current user (after an in-app profile edit). */
    fun updateCurrentUser(updated: MockUser) {
        currentUser = updated
    }

    private fun parseProfile(profile: JSONObject): MockUser {
        val role = profile.optString("role", "parent")
        return MockUser(
            id = profile.optString("id"),
            fullName = profile.optString("full_name"),
            email = profile.optString("email"),
            phone = profile.optString("phone", ""),
            password = "",
            role = if (role == "admin") UserRole.ADMIN else UserRole.PARENT,
            createdAt = profile.optString("created_at", ""),
            surname = profile.optString("surname", ""),
            idNumber = profile.optString("id_number", ""),
            employer = profile.optString("employer", ""),
            workPhone = profile.optString("work_phone", ""),
            accountStatus = profile.optString("account_status", "active"),
            waitingReason = if (profile.isNull("waiting_reason")) null else profile.optString("waiting_reason", "").ifBlank { null },
            waitingChildName = if (profile.isNull("waiting_child_name")) "" else profile.optString("waiting_child_name", ""),
            signupPath = if (profile.isNull("signup_path")) null else profile.optString("signup_path", "").ifBlank { null }
        )
    }

    /** Re-reads the signed-in user's profile (used by the waiting screen poll). */
    suspend fun refreshCurrentProfile(): MockUser? =
        withContext(Dispatchers.IO) {
            val existing = currentUser ?: return@withContext null
            val token = currentAuthToken ?: return@withContext null
            try {
                val profileResult =
                    SupabaseConfig.supabaseGet(
                        table = "profiles",
                        query = "id=eq.${existing.id}&select=*",
                        authToken = token
                    ) ?: return@withContext null
                val profilesArray = JSONArray(profileResult)
                if (profilesArray.length() == 0) return@withContext null
                val user = parseProfile(profilesArray.getJSONObject(0))
                currentUser = user
                user
            } catch (e: Exception) {
                null
            }
        }

    fun getCurrentUser(): MockUser? = currentUser

    fun getCurrentAuthToken(): String? = currentAuthToken

    fun isLoggedIn(): Boolean = currentUser != null

    /** Saves the current session for Remember Me (call after successful login). */
    fun saveSession(
        context: Context,
        email: String
    ) {
        val user = currentUser ?: return
        val token = currentRefreshToken ?: currentAuthToken ?: return
        SessionStore.save(context, email, token, user)
    }
}
