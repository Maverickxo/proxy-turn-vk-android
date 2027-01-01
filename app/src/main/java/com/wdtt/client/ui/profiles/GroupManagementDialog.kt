package com.wdtt.client.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.RssFeed
import com.wdtt.client.ProfileGroup
import com.wdtt.client.ProfilesStore
import kotlinx.coroutines.launch
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupManagementDialog(
    groups: List<ProfileGroup>,
    subscriptionGroupIds: Set<String> = emptySet(),
    profilesStore: ProfilesStore,
    onDismissRequest: () -> Unit,
    onExportGroup: (ProfileGroup) -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    var showAddDialog by remember { mutableStateOf(false) }
    var editGroup by remember { mutableStateOf<ProfileGroup?>(null) }
    var deleteGroup by remember { mutableStateOf<ProfileGroup?>(null) }

    SLFullScreenSheet(title = "Управление папками", onDismiss = onDismissRequest) {
            SLPrimaryButton("Новая папка", onClick = { showAddDialog = true }, icon = Icons.Filled.Add)
            SLSectionTitle("Папки подключений", modifier = Modifier.padding(start = 0.dp))
                if (groups.isEmpty()) {
                    SLCard {
                      Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Filled.Folder, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f))
                            Text("У вас пока нет папок", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                        }
                      }
                    }
                } else {
                    groups.forEach { group ->
                        val isSubscription = subscriptionGroupIds.contains(group.id)
                        SLCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        if (isSubscription) Icons.Filled.RssFeed else Icons.Filled.Folder,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Text(group.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                }
                                Row {
                                    IconButton(onClick = { onExportGroup(group) }, modifier = Modifier.size(36.dp)) {
                                        Icon(Icons.Default.Share, contentDescription = "Экспорт", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                                    }
                                    if (!isSubscription) {
                                        IconButton(onClick = { editGroup = group }, modifier = Modifier.size(36.dp)) {
                                            Icon(Icons.Filled.Edit, contentDescription = "Переименовать", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                                        }
                                    }
                                    IconButton(onClick = { deleteGroup = group }, modifier = Modifier.size(36.dp)) {
                                        Icon(Icons.Filled.Delete, contentDescription = "Удалить", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
    }

    if (showAddDialog || editGroup != null) {
        var nameInput by remember { mutableStateOf(editGroup?.name ?: "") }
        SLFullScreenSheet(
            title = if (editGroup == null) "Создать папку" else "Переименовать папку",
            onDismiss = {
                showAddDialog = false
                editGroup = null
            },
        ) {
            SLCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp)) {
                SLLabeledField("Название папки", nameInput, { nameInput = it }, placeholder = "Например, Работа")
            }
            SLPrimaryButton("Сохранить", onClick = {
                    val finalName = nameInput.trim()
                    val isEditing = editGroup != null
                    val isAdding = showAddDialog
                    if (finalName.isNotBlank() && (isAdding || isEditing)) {
                        val groupToSave = editGroup
                        showAddDialog = false
                        editGroup = null
                        scope.launch {
                            if (groupToSave == null) {
                                profilesStore.saveGroup(ProfileGroup(id = UUID.randomUUID().toString(), name = finalName))
                            } else {
                                profilesStore.saveGroup(groupToSave.copy(name = finalName))
                            }
                        }
                    }
                }, enabled = nameInput.trim().isNotEmpty())
        }
    }

    if (deleteGroup != null) {
        val target = deleteGroup!!
        val isSubDelete = subscriptionGroupIds.contains(target.id)
        SLConfirmationDialog(
            title = if (isSubDelete) "Удалить подписку?" else "Удалить папку?",
            message = if (isSubDelete) "Подписка «${target.name}» и все её профили будут удалены."
                else "Папка «${target.name}» и все профили в ней будут удалены без возможности восстановления.",
            confirmTitle = "Удалить",
            destructive = true,
            onDismiss = { deleteGroup = null },
            onConfirm = {
                        scope.launch {
                            if (!profilesStore.deleteGroup(target.id)) {
                                android.widget.Toast.makeText(context, SUBSCRIPTION_VPN_BUSY, android.widget.Toast.LENGTH_LONG).show()
                            }
                            deleteGroup = null
                        }
            },
        )
    }
}
