package io.github.anugrah55.agent

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle

enum class Page(val title: String) {
    Home(""), Setup("Set up Eevee"), Providers("AI providers"), Wishes("Standing wishes"), Tasks("Saved tasks"), History("History"), Settings("Settings")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { EeveeTheme { Root() } }
    }
}

@Composable
private fun Root() {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    val service by AgentService.live.collectAsStateWithLifecycle()
    LifecycleResumeEffect(service) {
        refresh++
        service?.session?.inOwnApp?.value = true
        onPauseOrDispose { service?.session?.inOwnApp?.value = false }
    }
    val setup = remember(refresh, service) { SetupState.read(context, hasKey = Catalog.merge(context.store.secret("providers")).any { it.usable }) }
    var page by rememberSaveable { mutableStateOf(if (setup.ready) Page.Home else Page.Setup) }
    val back = { page = if (page == Page.Providers && !setup.ready) Page.Setup else Page.Home }
    BackHandler(page != Page.Home, back)

    key(page) {
        Column(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (page != Page.Home) PageTitle(page.title, back)
            when (page) {
                Page.Home -> HomePage(setup) { page = it }
                Page.Setup -> {
                    Body("Eevee does tasks on your phone when you ask. The first two steps are needed. The rest can wait.")
                    WhatLeaves()
                    SetupSteps(setup, onKeys = { page = Page.Providers }, onChanged = { refresh++ })
                    if (setup.ready) Action("Start using Eevee", { page = Page.Home }, Modifier.fillMaxWidth())
                }
                Page.Providers -> ProvidersPage(onChanged = { refresh++ })
                Page.Wishes -> WishesPage()
                Page.Tasks -> TasksPage()
                Page.History -> HistoryPage()
                Page.Settings -> SettingsPage { page = it }
            }
        }
    }
}
