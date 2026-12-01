package com.wdtt.client.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.wdtt.client.ConnectionProfile
import com.wdtt.client.ProfileGroup

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoveToGroupDialog(
    profile: ConnectionProfile,
    groups: List<ProfileGroup>,
    excludedGroupIds: Set<String> = emptySet(),
    onDismissRequest: () -> Unit,
    onGroupSelected: (String) -> Unit
) {
    SLFullScreenSheet(title = "Переместить в папку", onDismiss = onDismissRequest) {
                if (profile.groupId.isNotEmpty()) {
                        SLCard(modifier = Modifier.clickable { onGroupSelected("") }) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 12.dp, horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Filled.FolderOff, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.width(16.dp))
                                Text("Убрать из папки", style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                }
                
                if (groups.isEmpty() && profile.groupId.isEmpty()) {
                    SLCard {
                        Text(
                            text = "Сначала создайте папку в меню 'Управление папками'",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                }
                groups.filterNot { excludedGroupIds.contains(it.id) }.forEach { group ->
                    val isSelected = group.id == profile.groupId
                    SLCard(modifier = Modifier.clickable { onGroupSelected(group.id) }) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp, horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Filled.Folder, 
                                    contentDescription = null, 
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.width(16.dp))
                                Text(
                                    group.name, 
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            if (isSelected) {
                                Icon(
                                    Icons.Filled.Check,
                                    contentDescription = "Selected",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
    }
}
