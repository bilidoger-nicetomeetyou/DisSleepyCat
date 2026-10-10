package com.example.dissleepycat.server

import com.example.dissleepycat.sayHello
import io.ktor.server.application.Application
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing

/**
 * 入口。
 *
 * PROJECT-002C：`mtls-responder` 子命令起**契约对端应答器**（PROJECT-002C）。
 * 它与 ktor 服务共用一个模块，但**不共用端口**：契约服务只绑虚拟网段，
 * 而 ktor 那条是开发期的普通 HTTP 服务。
 */
fun main(args: Array<String>) {
    if (args.isNotEmpty() && args[0] == "mtls-responder") {
        com.example.dissleepycat.server.mtls.MtlsResponderMain.run(args.drop(1).toTypedArray())
        return
    }
    if (args.isNotEmpty() && args[0] == "peer-resolve") {
        com.example.dissleepycat.server.capability.PeerDirectoryMain.run(args.drop(1).toTypedArray())
        return
    }
    if (args.isNotEmpty() && args[0] == "witness-probe") {
        com.example.dissleepycat.server.ledger.WitnessProbeMain.run(args.drop(1).toTypedArray())
        return
    }
    embeddedServer(Netty, port = 8080, host = "0.0.0.0", module = Application::module)
        .start(wait = true)
}

fun Application.module() {
    routing {
        get("/") {
            call.respondText(sayHello("Ktor"))
        }
    }
}
