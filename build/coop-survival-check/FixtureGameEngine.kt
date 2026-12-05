package net.rwhps.server.plugin.internal.headless.inject.core

import net.rwhps.server.game.room.ServerRoom

internal object GameEngine {
    var statisticsModuleOrNull: FixtureModule? = null
}

internal class FixtureModule(val room: ServerRoom)
