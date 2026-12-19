package com.aplusstudyhouse.app.navigation

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.aplusstudyhouse.app.data.AuditLogger
import com.aplusstudyhouse.app.data.AuthRepository
import com.aplusstudyhouse.app.data.PASSWORD_RESET_EMAIL_ENABLED
import com.aplusstudyhouse.app.data.RegistrationDraft
import com.aplusstudyhouse.app.data.RegistrationDraftStore
import com.aplusstudyhouse.app.data.RegistrationPhotoStore
import com.aplusstudyhouse.app.data.SupabaseRepository
import com.aplusstudyhouse.app.data.UserRole
import com.aplusstudyhouse.app.data.toApplicationJson
import com.aplusstudyhouse.app.screens.*
import com.aplusstudyhouse.app.screens.admin.*
import com.aplusstudyhouse.app.screens.auth.*
import com.aplusstudyhouse.app.screens.parent.*
import com.aplusstudyhouse.app.screens.parent.registration.*
import com.aplusstudyhouse.app.ui.theme.Primary
import kotlinx.coroutines.launch

@Composable
fun AppNavigation(
    navController: NavHostController,
    startDestination: String = Screen.Splash.route
) {
    val registrationDraft = remember { RegistrationDraft() }
    var createdApplication by remember { mutableStateOf<com.aplusstudyhouse.app.data.MockApplication?>(null) }
    // Child photo picked during registration. Mirrored into internal storage
    // (RegistrationPhotoStore) so a killed app does not force a re-pick.
    var registrationPhoto by remember { mutableStateOf<ByteArray?>(null) }
    val ctx = LocalContext.current
    val registrationScope = rememberCoroutineScope()

    // Restore a photo that was picked before the app was killed.
    LaunchedEffect(Unit) {
        val uid = AuthRepository.getCurrentUser()?.id.orEmpty()
        if (uid.isNotBlank() && registrationPhoto == null) {
            registrationPhoto = RegistrationPhotoStore.load(ctx, uid)
        }
    }

    // Persist the in-progress registration draft to disk so it survives restarts.
    val saveDraft: () -> Unit = {
        AuthRepository.getCurrentUser()?.id?.let { uid ->
            val copy = RegistrationDraft().apply { copyFrom(registrationDraft) }
            // Fire-and-forget persistence (never blocks the UI).
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                RegistrationDraftStore.save(ctx, uid, copy)
            }
        }
    }
    NavHost(
        navController = navController,
        startDestination = startDestination,
        enterTransition = {
            fadeIn(animationSpec = tween(300)) +
                slideIntoContainer(
                    AnimatedContentTransitionScope.SlideDirection.Left, tween(300)
                )
        },
        exitTransition = { fadeOut(animationSpec = tween(300)) },
        popEnterTransition = { fadeIn(animationSpec = tween(300)) },
        popExitTransition = {
            fadeOut(animationSpec = tween(300)) +
                slideOutOfContainer(
                    AnimatedContentTransitionScope.SlideDirection.Right, tween(300)
                )
        }
    ) {
        // ============================================
        // PUBLIC ROUTES (No auth required)
        // ============================================

        // Splash
        composable(Screen.Splash.route) {
            SplashScreen(
                onSplashComplete = {
                    if (AuthRepository.isLoggedIn()) {
                        val user = AuthRepository.getCurrentUser()
                        when (user?.role) {
                            com.aplusstudyhouse.app.data.UserRole.PARENT -> {
                                val target =
                                    if (user.accountStatus == "waiting") {
                                        if (user.signupPath == null) {
                                            Screen.OnboardingEntry.route
                                        } else {
                                            Screen.Waiting.route
                                        }
                                    } else {
                                        Screen.ParentDashboard.route
                                    }
                                navController.navigate(target) {
                                    popUpTo(Screen.Splash.route) { inclusive = true }
                                }
                            }
                            com.aplusstudyhouse.app.data.UserRole.ADMIN -> {
                                navController.navigate(Screen.AdminDashboard.route) {
                                    popUpTo(Screen.Splash.route) { inclusive = true }
                                }
                            }
                            null -> {
                                navController.navigate(Screen.Login.route) {
                                    popUpTo(Screen.Splash.route) { inclusive = true }
                                }
                            }
                        }
                    } else {
                        navController.navigate(Screen.Login.route) {
                            popUpTo(Screen.Splash.route) { inclusive = true }
                        }
                    }
                }
            )
        }

        // Login
        composable(Screen.Login.route) {
            LoginScreen(
                onLoginClick = { _, _, role ->
                    when (role) {
                        UserRole.PARENT -> {
                            val user = AuthRepository.getCurrentUser()
                            val target =
                                if (user?.accountStatus == "waiting") {
                                    if (user.signupPath == null) Screen.OnboardingEntry.route else Screen.Waiting.route
                                } else {
                                    Screen.ParentDashboard.route
                                }
                            navController.navigate(target) {
                                popUpTo(Screen.Login.route) { inclusive = true }
                            }
                        }
                        UserRole.ADMIN -> {
                            navController.navigate(Screen.AdminDashboard.route) {
                                popUpTo(Screen.Login.route) { inclusive = true }
                            }
                        }
                    }
                },
                onCreateAccountClick = { navController.navigate(Screen.CreateAccount.route) },
                onForgotPasswordClick = {
                    if (PASSWORD_RESET_EMAIL_ENABLED) {
                        navController.navigate(Screen.ForgotPassword.route)
                    }
                }
            )
        }

        // Create Account
        composable(Screen.CreateAccount.route) {
            CreateAccountScreen(
                onBackClick = { navController.popBackStack() },
                onCreateAccountClick = { _, _, _, _ ->
                    // Fill in all registration forms first; the signup paths show
                    // only after the registration submit step.
                    navController.navigate(Screen.OnboardingEntry.route) {
                        popUpTo(Screen.Login.route) { inclusive = true }
                    }
                },
                onLoginClick = { navController.popBackStack() }
            )
        }

        // Onboarding entry: resume registration, or pick a signup path if the
        // registration application was already submitted.
        composable(Screen.OnboardingEntry.route) {
            val user = AuthRepository.getCurrentUser()
            LaunchedEffect(Unit) {
                when {
                    user == null ->
                        navController.navigate(Screen.Login.route) { popUpTo(0) { inclusive = true } }
                    user.role == UserRole.ADMIN ->
                        navController.navigate(Screen.AdminDashboard.route) { popUpTo(0) { inclusive = true } }
                    user.accountStatus == "waiting" && user.signupPath != null ->
                        navController.navigate(Screen.Waiting.route) { popUpTo(0) { inclusive = true } }
                    user.accountStatus == "waiting" -> {
                        val apps = SupabaseRepository.getParentApplications(user.id)
                        val target = if (apps.isNotEmpty()) Screen.SignupPath.route else Screen.RegistrationStart.route
                        navController.navigate(target) {
                            popUpTo(Screen.OnboardingEntry.route) { inclusive = true }
                        }
                    }
                    else ->
                        navController.navigate(Screen.ParentDashboard.route) { popUpTo(0) { inclusive = true } }
                }
            }
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
                CircularProgressIndicator(color = Primary)
            }
        }

        // Signup path choice, shown only after registration submit.
        composable(Screen.SignupPath.route) {
            RequireSignupPath(navController = navController) {
                SignupPathScreen(
                    onPathChosen = {
                        navController.navigate(Screen.Waiting.route) {
                            popUpTo(0) { inclusive = true }
                        }
                    },
                    onLogout = {
                        AuthRepository.signOut(ctx)
                        navController.navigate(Screen.Login.route) { popUpTo(0) { inclusive = true } }
                    }
                )
            }
        }

        // Waiting for payment confirmation
        composable(Screen.Waiting.route) {
            WaitingForApprovalScreen(
                onApproved = {
                    navController.navigate(Screen.ParentDashboard.route) {
                        popUpTo(0) { inclusive = true }
                    }
                },
                onLogout = {
                    AuthRepository.signOut(ctx)
                    navController.navigate(Screen.Login.route) {
                        popUpTo(0) { inclusive = true }
                    }
                }
            )
        }

        // Forgot Password: hidden while email/password reset is off.
        // Turn it back on with PASSWORD_RESET_EMAIL_ENABLED in AuthRepository.kt.
        if (PASSWORD_RESET_EMAIL_ENABLED) {
            composable(Screen.ForgotPassword.route) {
                ForgotPasswordScreen(
                    onBackClick = { navController.popBackStack() },
                    onSubmitClick = { email ->
                        registrationScope.launch { AuthRepository.resetPassword(email) }
                    },
                    onLoginClick = {
                        navController.navigate(Screen.Login.route) {
                            popUpTo(Screen.Login.route) { inclusive = true }
                        }
                    }
                )
            }
        }

        // ============================================
        // PARENT ROUTES (Require parent role)
        // ============================================

        // Parent Dashboard
        composable(Screen.ParentDashboard.route) {
            RequireParent(navController = navController) {
                ParentDashboardScreen(
                    onLogout = {
                        AuthRepository.signOut()
                        navController.navigate(Screen.Login.route) { popUpTo(0) { inclusive = true } }
                    },
                    onNavigateToRegistration = { navController.navigate(Screen.RegistrationStart.route) },
                    onNavigateToStationery = { navController.navigate(Screen.StationeryList.route) },
                    onNavigateToChildProfile = {
                            studentId ->
                        navController.navigate(Screen.ChildProfile.createRoute(studentId))
                    },
                    onNavigateToFinancePayment = { invoiceId, amount, description, studentName ->
                        navController.navigate(
                            Screen.FinancePayment.createRoute(invoiceId, amount, description, studentName)
                        )
                    }
                )
            }
        }

        // Stationery List (parent quick action)
        composable(Screen.StationeryList.route) {
            RequireParent(navController = navController) {
                StationeryListScreen(onBackClick = { navController.popBackStack() })
            }
        }

        // Registration Flow
        composable(Screen.RegistrationStart.route) {
            RequireParent(navController = navController, allowSignupOnboarding = true) {
                val ctx = LocalContext.current
                val scope = rememberCoroutineScope()
                var savedDraft by remember { mutableStateOf<RegistrationDraft?>(null) }
                var loadingDraft by remember { mutableStateOf(true) }

                LaunchedEffect(Unit) {
                    val uid = AuthRepository.getCurrentUser()?.id.orEmpty()
                    savedDraft = RegistrationDraftStore.load(ctx, uid)
                    loadingDraft = false
                }

                RegistrationStartScreen(
                    onBackClick = { navController.popBackStack() },
                    onExitFlow = {
                        navController.navigate(Screen.ParentDashboard.route) {
                            popUpTo(Screen.RegistrationStart.route) { inclusive = true }
                        }
                    },
                    onLogout = {
                        AuthRepository.signOut(ctx)
                        navController.navigate(Screen.Login.route) {
                            popUpTo(0) { inclusive = true }
                        }
                    },
                    onStartRegistration = {
                        // Continue a saved draft (if any), then proceed to step 1.
                        val uid = AuthRepository.getCurrentUser()?.id.orEmpty()
                        val existing = savedDraft
                        if (existing != null) {
                            registrationDraft.apply { copyFrom(existing) }
                            registrationScope.launch {
                                registrationPhoto = RegistrationPhotoStore.load(ctx, uid)
                            }
                        } else {
                            // Starting over: drop any photo left from a previous attempt.
                            registrationDraft.apply { copyFrom(RegistrationDraft()) }
                            registrationPhoto = null
                            registrationScope.launch { RegistrationPhotoStore.clear(ctx, uid) }
                        }
                        navController.navigate(Screen.RegistrationInfoAck.route)
                    },
                    onResumeDraft = {
                        // Parent tapped "Continue" to resume the saved draft.
                        val uid = AuthRepository.getCurrentUser()?.id.orEmpty()
                        val existing = savedDraft
                        if (existing != null) {
                            registrationDraft.apply { copyFrom(existing) }
                            registrationScope.launch {
                                registrationPhoto = RegistrationPhotoStore.load(ctx, uid)
                            }
                            navController.navigate(Screen.RegistrationStudentDetails.route)
                        }
                    },
                    hasSavedDraft = { loadingDraft || savedDraft != null },
                )
            }
        }

        // Pre-registration acknowledgement (meals, hours, stationery, projects)
        composable(Screen.RegistrationInfoAck.route) {
            RequireParent(navController = navController, allowSignupOnboarding = true) {
                RegistrationInfoAckScreen(
                    onBackClick = { navController.popBackStack() },
                    onExitFlow = {
                        navController.navigate(Screen.ParentDashboard.route) {
                            popUpTo(Screen.RegistrationStart.route) { inclusive = true }
                        }
                    },
                    onAcknowledged = {
                        saveDraft()
                        navController.navigate(Screen.RegistrationStudentDetails.route)
                    }
                )
            }
        }

        composable(Screen.RegistrationStudentDetails.route) {
            RequireParent(navController = navController, allowSignupOnboarding = true) {
                StudentDetailsScreen(
                    onBackClick = { navController.popBackStack() },
                    onExitFlow = {
                        navController.navigate(Screen.ParentDashboard.route) {
                            popUpTo(Screen.RegistrationStart.route) { inclusive = true }
                        }
                    },
                    onContinue = { studentName, grade, school, dob, address, gender, classNr, teacherName, lsen ->
                        registrationDraft.apply {
                            this.studentName = studentName
                            this.grade = grade
                            this.school = school
                            this.dob = dob
                            this.address = address
                            this.gender = gender
                            this.classNr = classNr
                            this.teacherName = teacherName
                            this.lsen = lsen
                        }
                        saveDraft()
                        navController.navigate(Screen.RegistrationSportsActivities.route)
                    },
                    draft = registrationDraft,
                    photoBytes = registrationPhoto,
                    onPhotoPicked = { bytes ->
                        registrationPhoto = bytes
                        val uid = AuthRepository.getCurrentUser()?.id.orEmpty()
                        if (uid.isNotBlank()) {
                            registrationScope.launch { RegistrationPhotoStore.save(ctx, uid, bytes) }
                        }
                    }
                )
            }
        }

        composable(Screen.RegistrationSportsActivities.route) {
            RequireParent(navController = navController, allowSignupOnboarding = true) {
                SportsActivitiesScreen(
                    onBackClick = { navController.popBackStack() },
                    onExitFlow = {
                        navController.navigate(Screen.ParentDashboard.route) {
                            popUpTo(Screen.RegistrationStart.route) { inclusive = true }
                        }
                    },
                    onContinue = { sports ->
                        registrationDraft.sports = sports
                        saveDraft()
                        navController.navigate(Screen.RegistrationCollection.route)
                    },
                    draft = registrationDraft
                )
            }
        }

        composable(Screen.RegistrationCollection.route) {
            RequireParent(navController = navController, allowSignupOnboarding = true) {
                CollectionTransportScreen(
                    onBackClick = { navController.popBackStack() },
                    onExitFlow = {
                        navController.navigate(Screen.ParentDashboard.route) {
                            popUpTo(Screen.RegistrationStart.route) { inclusive = true }
                        }
                    },
                    onContinue = {
                            collectionPerson1,
                            contact1,
                            vehicleReg1,
                            collectionPerson2,
                            contact2,
                            vehicleReg2,
                            transportRequired ->
                        registrationDraft.apply {
                            this.collectionPerson1 = collectionPerson1
                            this.contact1 = contact1
                            this.vehicleReg1 = vehicleReg1
                            this.collectionPerson2 = collectionPerson2
                            this.contact2 = contact2
                            this.vehicleReg2 = vehicleReg2
                            this.transportRequired = transportRequired
                        }
                        saveDraft()
                        navController.navigate(Screen.RegistrationMedical.route)
                    },
                    draft = registrationDraft
                )
            }
        }

        composable(Screen.RegistrationMedical.route) {
            RequireParent(navController = navController, allowSignupOnboarding = true) {
                MedicalInfoScreen(
                    onBackClick = { navController.popBackStack() },
                    onExitFlow = {
                        navController.navigate(Screen.ParentDashboard.route) {
                            popUpTo(Screen.RegistrationStart.route) { inclusive = true }
                        }
                    },
                    onContinue = {
                            doctorName,
                            doctorLocation,
                            doctorContact,
                            medicalPlan,
                            medicalAidNumber,
                            allergies,
                            epilepsy,
                            diabetic,
                            asthma,
                            noseBleeder,
                            hasAllergies ->
                        registrationDraft.apply {
                            this.doctorName = doctorName
                            this.doctorLocation = doctorLocation
                            this.doctorContact = doctorContact
                            this.medicalPlan = medicalPlan
                            this.medicalAidNumber = medicalAidNumber
                            this.allergies = allergies
                            this.epilepsy = epilepsy
                            this.diabetic = diabetic
                            this.asthma = asthma
                            this.noseBleeder = noseBleeder
                            this.hasAllergies = hasAllergies
                        }
                        saveDraft()
                        navController.navigate(Screen.RegistrationParentDetails.route)
                    },
                    draft = registrationDraft
                )
            }
        }

        composable(Screen.RegistrationParentDetails.route) {
            RequireParent(navController = navController, allowSignupOnboarding = true) {
                ParentDetailsScreen(
                    onBackClick = { navController.popBackStack() },
                    onExitFlow = {
                        navController.navigate(Screen.ParentDashboard.route) {
                            popUpTo(Screen.RegistrationStart.route) { inclusive = true }
                        }
                    },
                    onContinue = {
                            motherName,
                            motherSurname,
                            motherId,
                            motherEmployer,
                            motherWorkPhone,
                            motherCell,
                            motherEmail,
                            fatherName,
                            fatherSurname,
                            fatherId,
                            fatherEmployer,
                            fatherWorkPhone,
                            fatherCell,
                            fatherEmail ->
                        registrationDraft.apply {
                            this.motherName = motherName
                            this.motherSurname = motherSurname
                            this.motherId = motherId
                            this.motherEmployer = motherEmployer
                            this.motherWorkPhone = motherWorkPhone
                            this.motherCell = motherCell
                            this.motherEmail = motherEmail
                            this.fatherName = fatherName
                            this.fatherSurname = fatherSurname
                            this.fatherId = fatherId
                            this.fatherEmployer = fatherEmployer
                            this.fatherWorkPhone = fatherWorkPhone
                            this.fatherCell = fatherCell
                            this.fatherEmail = fatherEmail
                        }
                        saveDraft()
                        navController.navigate(Screen.RegistrationConsent.route)
                    },
                    draft = registrationDraft
                )
            }
        }

        composable(Screen.RegistrationConsent.route) {
            RequireParent(navController = navController, allowSignupOnboarding = true) {
                ConsentSignatureScreen(
                    onBackClick = { navController.popBackStack() },
                    onExitFlow = {
                        navController.navigate(Screen.ParentDashboard.route) {
                            popUpTo(Screen.RegistrationStart.route) { inclusive = true }
                        }
                    },
                    onContinue = { photoConsent, parentSignature ->
                        registrationDraft.apply {
                            this.photoConsent = photoConsent
                            this.parentSignature = parentSignature
                        }
                        saveDraft()
                        navController.navigate(Screen.RegistrationSubmit.route)
                    },
                    draft = registrationDraft
                )
            }
        }

        composable(Screen.RegistrationSubmit.route) {
            RequireParent(navController = navController, allowSignupOnboarding = true) {
                val scope = rememberCoroutineScope()
                var submitSucceeded by remember { mutableStateOf<Boolean?>(null) }
                RegistrationSubmitScreen(
                    onBackClick = { navController.popBackStack() },
                    onExitFlow = {
                        navController.navigate(Screen.ParentDashboard.route) {
                            popUpTo(Screen.RegistrationStart.route) { inclusive = true }
                        }
                    },
                    onSubmit = { parentId ->
                        scope.launch {
                            val photoBytes = registrationPhoto
                            val photoKey =
                                if (photoBytes == null) {
                                    null
                                } else {
                                    SupabaseRepository.uploadStudentPhoto(
                                        parentId = parentId,
                                        ownerId = "registration_${System.currentTimeMillis()}",
                                        bytes = photoBytes
                                    )
                                }
                            if (photoKey == null) {
                                // A child's photo is mandatory — never submit without it.
                                AuditLogger.log("registration_submit_fail", "child photo missing or upload failed")
                                submitSucceeded = false
                                return@launch
                            }
                            val fees = SupabaseRepository.getFeeConfig()
                            val draftJson = registrationDraft.toApplicationJson(
                                parentId, photoKey.orEmpty(), fees.registrationFee
                            )
                            AuditLogger.log("registration_submit_start", "parentId=$parentId photoKey=$photoKey")
                            val created =
                                SupabaseRepository.createApplication(
                                    draftJson,
                                    parentId
                                )
                            if (created != null) {
                                AuditLogger.log("registration_submit_ok", "appId=${created.id}")
                                registrationPhoto = null
                                val uid = AuthRepository.getCurrentUser()?.id.orEmpty()
                                RegistrationDraftStore.clear(ctx, uid)
                                RegistrationPhotoStore.clear(ctx, uid)
                            } else {
                                AuditLogger.log("registration_submit_fail", "parentId=$parentId")
                            }
                            submitSucceeded = created != null
                            createdApplication = created
                        }
                    },
                    onContinue = {
                        val user = AuthRepository.getCurrentUser()
                        val target =
                            if (user?.accountStatus == "waiting" && user.signupPath == null) {
                                Screen.SignupPath.route
                            } else {
                                Screen.ParentDashboard.route
                            }
                        navController.navigate(target) {
                            popUpTo(Screen.RegistrationStart.route) { inclusive = true }
                        }
                    },
                    registrationDraft = registrationDraft,
                    submitSucceeded = submitSucceeded
                )
            }
        }

        // Child Profile
        composable(
            route = Screen.ChildProfile.ROUTE,
            arguments = listOf(navArgument("studentId") { type = NavType.StringType })
        ) { backStackEntry ->
            RequireParent(navController = navController) {
                val studentId = backStackEntry.arguments?.getString("studentId") ?: ""
                ChildProfileScreen(
                    studentId = studentId,
                    onBackClick = { navController.popBackStack() },
                    onOpenDocuments = {
                        // Documents live in the profile; parents message the office for copies.
                        navController.navigate(Screen.ParentDashboard.route) {
                            popUpTo(Screen.ParentDashboard.route) { inclusive = true }
                        }
                    },
                    onOpenFinance = {
                        navController.navigate(Screen.ParentDashboard.route) {
                            popUpTo(Screen.ParentDashboard.route) { inclusive = true }
                        }
                    }
                )
            }
        }

        // Finance Payment
        composable(
            route = Screen.FinancePayment.ROUTE,
            arguments =
                listOf(
                    navArgument("invoiceId") { type = NavType.StringType },
                    navArgument("amount") { type = NavType.FloatType },
                    navArgument("description") { type = NavType.StringType },
                    navArgument("studentName") {
                        type = NavType.StringType
                        defaultValue = ""
                    }
                )
        ) { backStackEntry ->
            RequireParent(navController = navController) {
                val invoiceId = backStackEntry.arguments?.getString("invoiceId") ?: ""
                val amount = backStackEntry.arguments?.getFloat("amount")?.toDouble() ?: 0.0
                val description =
                    java.net.URLDecoder.decode(
                        backStackEntry.arguments?.getString("description") ?: "",
                        "UTF-8"
                    )
                val studentName =
                    java.net.URLDecoder.decode(
                        backStackEntry.arguments?.getString("studentName") ?: "",
                        "UTF-8"
                    )
                FinancePaymentScreen(
                    invoiceId = invoiceId,
                    amount = amount,
                    description = description,
                    studentName = studentName,
                    onBackClick = { navController.popBackStack() },
                    onPaymentComplete = { navController.popBackStack() },
                    onOpenPaymentStatus = {
                        navController.navigate(Screen.PaymentSuccess.route) {
                            popUpTo(Screen.ParentDashboard.route)
                        }
                    }
                )
            }
        }

        // Payment Success
        composable(Screen.PaymentSuccess.route) {
            PaymentSuccessScreen(
                onBackClick = { navController.popBackStack() }
            )
        }

        // ============================================
        // ADMIN ROUTES (Require admin role)
        // ============================================

        // Admin Dashboard
        composable(Screen.AdminDashboard.route) {
            RequireAdmin(navController = navController) {
                AdminDashboardScreen(
                    onLogout = {
                        AuthRepository.signOut()
                        navController.navigate(Screen.Login.route) { popUpTo(0) { inclusive = true } }
                    },
                    onNavigateToApplication = { applicationId ->
                        navController.navigate(Screen.ApplicationReview.createRoute(applicationId))
                    },
                    onNavigateToStudent = { studentId ->
                        navController.navigate(Screen.AdminStudentProfile.createRoute(studentId))
                    },
                    onNavigateToFinance = {
                        navController.navigate(Screen.AdminFinancePayment.route)
                    }
                )
            }
        }

        // Admin Finance Payment
        composable(Screen.AdminFinancePayment.route) {
            RequireAdmin(navController = navController) {
                AdminFinancePaymentScreen(onBack = { navController.popBackStack() })
            }
        }

        // Admin Student Profile
        composable(
            route = Screen.AdminStudentProfile.ROUTE,
            arguments = listOf(navArgument("studentId") { type = NavType.StringType })
        ) { backStackEntry ->
            RequireAdmin(navController = navController) {
                val studentId = backStackEntry.arguments?.getString("studentId") ?: ""
                AdminStudentProfileScreen(studentId = studentId, onBackClick = { navController.popBackStack() })
            }
        }

        // Admin Parent Profile
        composable(
            route = Screen.AdminParentProfile.ROUTE,
            arguments = listOf(navArgument("parentId") { type = NavType.StringType })
        ) { backStackEntry ->
            RequireAdmin(navController = navController) {
                val parentId = backStackEntry.arguments?.getString("parentId") ?: ""
                AdminParentProfileScreen(parentId = parentId, onBackClick = { navController.popBackStack() })
            }
        }

        // Application Review (admin only)
        composable(
            route = Screen.ApplicationReview.ROUTE,
            arguments = listOf(navArgument("applicationId") { type = NavType.StringType })
        ) { backStackEntry ->
            RequireAdmin(navController = navController) {
                val applicationId = backStackEntry.arguments?.getString("applicationId") ?: ""
                ApplicationReviewScreen(
                    applicationId = applicationId,
                    onBackClick = { navController.popBackStack() },
                    onDecisionMade = { navController.popBackStack() }
                )
            }
        }

        // Crash Logs (admin only)
        composable(Screen.CrashLogs.route) {
            RequireAdmin(navController = navController) {
                CrashLogScreen(onBackClick = { navController.popBackStack() })
            }
        }
    }
}
