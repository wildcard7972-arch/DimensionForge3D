package com.adityakokare.dimensionforge.core

import java.io.File

/** Headless bridge on a desktop JVM: every command works except the ones that need a GPU. */
fun main() {
    val token = System.getenv("DF_TOKEN") ?: "dev-token"
    BridgeServer(Session(File("build/devdata"), null), token).start()
    println("Headless bridge on http://127.0.0.1:8765 (token from DF_TOKEN, default dev-token)")
}
