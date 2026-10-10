package com.example.dissleepycat.server.ledger

import com.example.dissleepycat.server.storage.AppendOnlyLedger
import kotlin.system.exitProcess

/**
 * `witness-probe` —— CARD-DIST-001 跨节点见证仲裁的**可执行验证口**。
 *
 * ## 它验的是什么
 *
 * 冻结契约 `WITNESS_THRESHOLD = 2`：条目需 **>= 2 个不同**见证节点凭证才 settled。
 * 下面是 3 节点拓扑下的四种情形：
 *
 * | 见证数 | 期望 settled | 依据 |
 * |---|---|---|
 * | 0 | false | 无凭证 |
 * | 1 | false | 低于法定数 |
 * | 2 | true | 达到法定数 |
 * | 3 | true | 达到法定数（3 节点全见证） |
 *
 * 外加两条**区分性用例**：
 * - `[A, A, B]` —— 去重后 2 个不同节点，**恰好达标**（settled）。
 * - `[A, A]`    —— 只有 1 个不同节点，**不得** settled。
 *
 * 后者是**唯一能区分两种实现**的用例：若 `settled` 写成
 * `witnessNodeIds.size >= 2`（按列表长度而非去重计数），
 * 四条正向用例全都照样通过，只有这条会挂。
 * 换句话说，正向用例验的是「阈值是多少」，
 * 否定用例验的是「阈值按什么计数」—— 后者更容易写错且更难被发现。
 *
 * ## 它不验什么
 *
 * 它**不**发起网络请求，也不检查见证节点是否真的在线。
 * 「凭证到达了本节点」是账本层的事实；「谁能作证」是上一层的问题。
 * 本探针断言的是**账本对已到达凭证的判定**，这是 `AppendOnlyLedger` 的职责。
 *
 * ## 见证 node_id 从哪来
 *
 * 从**真实拓扑**读（编排层产出的 topology.env），不是硬编码常量。
 * 这样「3 节点」才是拓扑事实，而不是探针里的一个数字。
 */
object WitnessProbeMain {

    fun run(args: Array<String>) {
        var roster: String? = null
        var expect = true
        var i = 0
        while (i < args.size) {
            when (args[i]) {
                "--roster" -> { roster = args.getOrNull(i + 1); i += 2 }
                "--expect-fail" -> { expect = false; i += 1 }
                else -> die("未知参数: ${args[i]}")
            }
        }
        val file = roster ?: die("缺少 --roster <file>")

        val nodes = parseRoster(readFileOrDie(file))
        // 至少 2 个：法定数就是 2，少于 2 的话「达成法定数」这个情形
        // 根本构造不出来，探针无从判断。
        //
        // 为什么不是**恰好** 3：CARD-DIST-001 的容量测试会把关停节点后的
        // **存活名册**（2 个）喂进来。初版硬编码 `!= 3` 就拒绝，
        // 导致容量场景根本跑不了 —— 那不是 fail-closed，那是把「规模」
        // 误当成「前置条件」。
        if (nodes.size < 2) {
            die("至少需要 2 个节点才能构造「达成法定数」的判定，名册里只有 ${nodes.size} 个")
        }

        val ledger = AppendOnlyLedger()
        val now = System.currentTimeMillis()

        // 四种情形。用**独立的 ledger key**，使 settled 状态互不干扰。
        val cases = mutableListOf(
            Case("witness/0", emptyList(), false, "0 个见证"),
            Case("witness/1", nodes.take(1), false, "1 个见证"),
            Case("witness/2", nodes.take(2), true, "2 个见证"),
        )
        // 「3 个见证」只在名册真有 3 个节点时才构造。
        // 若只有 2 个还硬造 `[A,B]` 并标成「3 个见证」，输出就会**说谎** ——
        // 标签与实际见证数不符，而看报告的人正是靠标签判断的。
        if (nodes.size >= 3) {
            cases += Case("witness/3", nodes.take(3), true, "3 个见证（全节点）")
        }
        // 重复见证**不占**第二个名额：[A,A,B] 去重后仍是 2 个，恰好达标。
        // 与 dup-same 配对，夹住「按不同节点计数」这个语义。
        cases += Case("witness/dup", listOf(nodes[0], nodes[0], nodes[1]), true,
            "[A,A,B] 去重后 2 个 —— 恰好达标")

        println("# witness-probe  nodes=${nodes.size}  threshold=${AppendOnlyLedger.WITNESS_THRESHOLD}")
        var mismatches = 0
        for (c in cases) {
            val entry = ledger.append(
                storeClass = "STORE_TEST",
                ledgerKey = "acct-${c.key}",
                payload = "payload-${c.key}".toByteArray(Charsets.UTF_8),
                witnessNodeIds = c.witnesses,
                writtenAtUnixMs = now,
            )
            val actual = entry.settled
            val mark = if (actual == c.expectSettled) "ok  " else "FAIL"
            if (actual != c.expectSettled) mismatches++
            println("  [$mark] ${c.key}\t见证=${c.witnesses.size}(不同=${c.witnesses.distinct().size})" +
                "\tsettled=$actual\t期望=${c.expectSettled}\t${c.note}")
        }

        // 反熵视图：只有 settled 条目应出现在默认读取里（settledOnly = true）。
        val settledKeys = listOf("acct-witness/2", "acct-witness/3", "acct-witness/dup")
            .filter { k -> ledger.read(k).isNotEmpty() }
        println("# settled 可读: ${settledKeys.joinToString(",").ifEmpty { "(无)" }}")

        // **最关键的一条否定用例**：[A,A] —— 重复的同一节点只有 1 个「不同」节点。
        // 若实现写成 `witnessNodeIds.size >= 2`（按长度而非去重计数），
        // 这里会被误判为 settled，正向用例全都照样通过 ——
        // 也就是说，只有这条能区分两种实现。
        val dupSame = ledger.append(
            storeClass = "STORE_TEST", ledgerKey = "acct-witness/dup-same",
            payload = "payload-dup-same".toByteArray(Charsets.UTF_8),
            witnessNodeIds = listOf(nodes[0], nodes[0]),
            writtenAtUnixMs = now,
        )
        val dupOk = !dupSame.settled
        println("  [${if (dupOk) "ok  " else "FAIL"}] witness/dup-same\t" +
            "见证=[同一节点 x2](不同=1)\tsettled=${dupSame.settled}\t期望=false")
        if (!dupOk) mismatches++

        println("# mismatches=$mismatches")
        val allOk = mismatches == 0
        if (allOk != expect) {
            System.err.println("witness-probe: 判定与期望不符（mismatches=$mismatches）")
            exitProcess(1)
        }
        if (!allOk) exitProcess(1)
    }

    private data class Case(
        val key: String,
        val witnesses: List<String>,
        val expectSettled: Boolean,
        val note: String,
    )

    /** 名册每行一个 `node_id`，`#` 起始为注释。 */
    private fun parseRoster(text: String): List<String> =
        text.lineSequence()
            .map { it.substringBefore('#').trim() }
            .filter { it.isNotEmpty() }
            .map { it.split(Regex("\\s+"))[0] }
            .toList()

    private fun readFileOrDie(path: String): String =
        runCatching { java.io.File(path).readText() }
            .getOrElse { die("读不到名册文件 $path: ${it.message}") }

    private fun die(msg: String): Nothing {
        System.err.println("witness-probe: $msg")
        exitProcess(2)
    }
}

fun main(args: Array<String>) = WitnessProbeMain.run(args)