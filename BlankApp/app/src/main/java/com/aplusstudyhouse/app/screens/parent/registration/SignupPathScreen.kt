package com.aplusstudyhouse.app.screens.parent.registration

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.aplusstudyhouse.app.data.AuthRepository
import com.aplusstudyhouse.app.data.PayFastRepository
import com.aplusstudyhouse.app.data.SupabaseRepository
import com.aplusstudyhouse.app.ui.theme.*
import kotlinx.coroutines.launch

/**
 * Shows the three signup paths only after the registration forms are submitted.
 * The parent sees the R500 amount here only. "Already paid" never starts PayFast.
 *
 * To remove one path later, hide its button block below
 * (showCardSignup / showCashSignup / showAlreadyPaidSignup). Existing accounts
 * and the other paths stay unchanged.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignupPathScreen(
    onPathChosen: (path: String) -> Unit,
    onLogout: () -> Unit
) {
    var isLoading by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    val showCardSignup = true
    val showCashSignup = true
    val showAlreadyPaidSignup = true

    fun choose(path: String) {
        if (isLoading) return
        isLoading = true
        error = null
        scope.launch {
            val saved = SupabaseRepository.chooseSignupPath(path)
            if (!saved) {
                error = "Could not save your choice. Please try again."
                isLoading = false
                return@launch
            }
            val user = AuthRepository.refreshCurrentProfile() ?: AuthRepository.getCurrentUser()
            if (path == "card") {
                val uid = user?.id.orEmpty()
                val payFastData =
                    PayFastRepository.buildPaymentData(
                        invoiceId = "registration_$uid",
                        amount = 500.0,
                        itemName = "Registration Fee",
                        parentEmail = user?.email.orEmpty(),
                        parentId = uid
                    )
                if (payFastData != null) {
                    val (_, url) = payFastData
                    try {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    } catch (_: Exception) {
                        Toast.makeText(ctx, "Could not open PayFast. Your account is waiting.", Toast.LENGTH_LONG).show()
                    }
                } else {
                    Toast.makeText(
                        ctx,
                        "Could not start PayFast. Your account is waiting for the school to confirm your payment.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            isLoading = false
            onPathChosen(path)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Registration Fee") },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Surface,
                    titleContentColor = OnBackground
                )
            )
        }
    ) { paddingValues ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .background(Background)
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = Surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "Registration submitted",
                        style = MaterialTheme.typography.titleLarge,
                        color = OnBackground,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Choose how you will pay the R500 registration fee",
                        style = MaterialTheme.typography.titleSmall,
                        color = OnBackground,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(16.dp))

                    if (error != null) {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = ErrorContainer)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Filled.Error, contentDescription = "Error", tint = Error, modifier = Modifier.size(20.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(text = error ?: "", style = MaterialTheme.typography.bodySmall, color = Error)
                            }
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                    }

                    if (showCardSignup) {
                        Button(
                            onClick = { choose("card") },
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Primary, contentColor = OnPrimary),
                            enabled = !isLoading
                        ) {
                            if (isLoading) {
                                CircularProgressIndicator(modifier = Modifier.size(22.dp), color = OnPrimary, strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Filled.CreditCard, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Pay by card", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                    }

                    if (showCashSignup) {
                        Button(
                            onClick = { choose("cash") },
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Secondary, contentColor = OnSecondary),
                            enabled = !isLoading
                        ) {
                            Icon(Icons.Filled.Payments, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Pay cash", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                    }

                    if (showAlreadyPaidSignup) {
                        Button(
                            onClick = { choose("already_paid") },
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Success, contentColor = OnPrimary),
                            enabled = !isLoading
                        ) {
                            Icon(Icons.Filled.CheckCircle, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Already paid", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                    }

                    Text(
                        text = "Cash and already-paid accounts become active when the school confirms your payment. Card payments activate automatically when PayFast confirms.",
                        style = MaterialTheme.typography.bodySmall,
                        color = OnSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(24.dp))

            TextButton(onClick = onLogout, enabled = !isLoading) {
                Text("Log out", color = OnSurfaceVariant)
            }
        }
    }
}
