/*
 * Added by the ArkUI Project on 2026-12-26 (Apache-2.0, see NOTICE):
 * in-app browser for the third-party licence texts under assets/licenses/.
 */
package com.markleaf.notes.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.markleaf.notes.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class LicenseAsset(val path: String, val text: String)

private suspend fun loadLicenseAssets(context: android.content.Context): List<LicenseAsset> =
    withContext(Dispatchers.IO) {
        val assets = context.assets
        val dirs = listOf("heavy", "runtime", "dependencies", "")
        val out = ArrayList<LicenseAsset>()
        for (dir in dirs) {
            val base = if (dir.isEmpty()) "licenses" else "licenses/$dir"
            val names = runCatching { assets.list(base) ?: emptyArray() }.getOrDefault(emptyArray())
                .filter { it.endsWith(".txt") || it.endsWith(".md") }
                .sorted()
            for (name in names) {
                val rel = if (dir.isEmpty()) name else "$dir/$name"
                val text = runCatching {
                    assets.open("$base/$name").bufferedReader(Charsets.UTF_8).use { it.readText() }
                }.getOrNull() ?: continue
                out.add(LicenseAsset(rel, text))
            }
        }
        out.sortedWith(compareBy({ if (it.path.contains('/')) 0 else 1 }, { it.path }))
    }

/** Full-screen dialog listing the licence/attribution files shipped in the APK. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ThirdPartyLicensesDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var assets by remember { mutableStateOf<List<LicenseAsset>?>(null) }
    var selected by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { assets = loadLicenseAssets(context) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = {
                            Text(
                                selected?.substringAfterLast('/')
                                    ?: stringResource(R.string.third_party_licenses_title)
                            )
                        },
                        navigationIcon = {
                            IconButton(onClick = { if (selected != null) selected = null else onDismiss() }) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(R.string.back)
                                )
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background,
                            titleContentColor = MaterialTheme.colorScheme.onBackground
                        )
                    )
                }
            ) { padding ->
                val current = selected
                if (current == null) {
                    val list = assets
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        item {
                            Text(
                                text = stringResource(R.string.third_party_licenses_intro),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        item {
                            // SenseVoiceSmall's licence asks for this credit to be shown in the
                            // app's About/Licenses screen; keep it visible above the file list.
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest
                                )
                            ) {
                                Text(
                                    text = stringResource(R.string.third_party_sensevoice_credit),
                                    modifier = Modifier.padding(12.dp),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                        if (list == null) {
                            item {
                                Text(
                                    text = stringResource(R.string.third_party_licenses_missing),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            items(list, key = { it.path }) { file ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { selected = file.path }
                                        .padding(vertical = 10.dp)
                                ) {
                                    Text(
                                        text = file.path,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onBackground
                                    )
                                }
                            }
                        }
                        item { androidx.compose.foundation.layout.Spacer(Modifier.padding(top = 24.dp)) }
                    }
                } else {
                    val text = assets?.firstOrNull { it.path == current }?.text
                    SelectionContainer {
                        Text(
                            text = text ?: stringResource(R.string.third_party_licenses_missing),
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(padding)
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }
    }
}
