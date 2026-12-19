package com.aplusstudyhouse.app.screens.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.aplusstudyhouse.app.data.AuthRepository
import com.aplusstudyhouse.app.ui.theme.*
import kotlinx.coroutines.delay

/**
 * Shown to a waiting parent. It contains one message and nothing else from
 * the app. Polls the profile so the parent enters automatically once the
 * school owner approves or PayFast confirms the payment.
 */
@Composable
fun WaitingForApprovalScreen(
    onApproved: () -> Unit,
    onLogout: () -> Unit
) {
    LaunchedEffect(Unit) {
        while (true) {
            val user = AuthRepository.refreshCurrentProfile()
            if (user != null && user.accountStatus != "waiting") {
                onApproved()
                break
            }
            delay(4000)
        }
    }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Background),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier.fillMaxWidth().padding(32.dp),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = Surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier.size(80.dp).background(WarningContainer, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Filled.HourglassTop,
                        contentDescription = null,
                        tint = Warning,
                        modifier = Modifier.size(40.dp)
                    )
                }
                Spacer(modifier = Modifier.height(24.dp))
                Text(
                    text = "Your account is waiting for the school to confirm your payment.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = OnBackground,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(24.dp))
                TextButton(onClick = onLogout) {
                    Text("Log out", color = OnSurfaceVariant)
                }
            }
        }
    }
}
