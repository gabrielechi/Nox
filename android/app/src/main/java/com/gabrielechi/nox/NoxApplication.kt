package com.gabrielechi.nox

import android.app.Application
import com.gabrielechi.nox.core.i18n.Texts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class NoxApplication : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        Texts.apply(graph.settings.current.language)
        graph.notifier.createChannels()
        // No session is open at start-up: what an interrupted transfer left behind can go.
        graph.attachments.cleanWorkDirectory()
        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
            graph.settings.values.map { it.language }.distinctUntilChanged().drop(1).collect { graph.notifier.createChannels() }
        }
    }
}
