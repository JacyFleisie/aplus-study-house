package com.aplusstudyhouse.app.screens.admin

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aplusstudyhouse.app.data.MockUser
import com.aplusstudyhouse.app.data.SupabaseRepository
import com.aplusstudyhouse.app.ui.theme.*
import kotlinx.coroutines.launch

/**
 * Owner-only list of parents who signed up and are waiting for payment
 * confirmation. Each row shows the details and the reason the parent picked,
 * with Approve and Remove actions (server-enforced admin RPCs).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WaitingParentsScreen(onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var parents by remember { mutableStateOf<List<MockUser>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var busyId by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmRemove by remember { mutableStateOf<MockUser?>(null) }

    suspend fun refresh() {
        loading = true
        error = null
        parents = SupabaseRepository.getWaitingParents()
        loading = false
    }

    LaunchedEffect(Unit) { refresh() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Waiting parents") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { scope.launch { refresh() } }) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Surface,
                    titleContentColor = OnBackground
                )
            )
        }
    ) { padding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .background(Background)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp)
        ) {
            if (loading) {
                Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Primary)
                }
            } else if (error != null) {
                Text(error ?: "Could not load waiting parents", color = Error)
            } else if (parents.isEmpty()) {
                Text(
                    "No parents are waiting for confirmation.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = OnSurfaceVariant
                )
            } else {
                parents.forEach { parent ->
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = Surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                    ) {
                        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                            Text(
                                text = parent.fullName.ifBlank { "Unnamed parent" },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = OnBackground
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text("Email: ${parent.email}", style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
                            Text("Phone: ${parent.phone.ifBlank { "Not provided" }}", style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
                            Text(
                                "Child: ${parent.waitingChildName.ifBlank { "Not provided" }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = OnSurfaceVariant
                            )
                            Text(
                                "Date: ${parent.createdAt.take(10).ifBlank { "Unknown" }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = OnSurfaceVariant
                            )
                            Text(
                                "Reason: ${
                                    when (parent.waitingReason) {
                                        "cash" -> "Cash"
                                        "already_paid" -> "Already paid"
                                        else -> "Card payment pending"
                                    }
                                }",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = OnBackground
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = {
                                        if (busyId != null) return@Button
                                        busyId = parent.id
                                        scope.launch {
                                            val ok = SupabaseRepository.approveWaitingParent(parent.id)
                                            if (!ok) error = "Could not approve ${parent.email}."
                                            busyId = null
                                            refresh()
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                    enabled = busyId == null,
                                    colors = ButtonDefaults.buttonColors(containerColor = Success, contentColor = OnPrimary)
                                ) {
                                    Icon(Icons.Filled.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Approve", fontWeight = FontWeight.SemiBold)
                                }
                                OutlinedButton(
                                    onClick = { confirmRemove = parent },
                                    modifier = Modifier.weight(1f),
                                    enabled = busyId == null,
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Error)
                                ) {
                                    Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Remove", fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val toRemove = confirmRemove
    if (toRemove != null) {
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            title = { Text("Remove waiting account?") },
            text = { Text("This deletes the waiting account for ${toRemove.email}. This cannot be undone.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRemove = null
                        busyId = toRemove.id
                        scope.launch {
                            val ok = SupabaseRepository.removeWaitingParent(toRemove.id)
                            if (!ok) error = "Could not remove ${toRemove.email}."
                            busyId = null
                            refresh()
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = Error)
                ) {
                    Text("Remove")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = null }) { Text("Cancel") }
            }
        )
    }
}
