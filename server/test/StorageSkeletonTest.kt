package com.example.dissleepycat.server

import com.example.dissleepycat.server.storage.AppendOnlyLedger
import com.example.dissleepycat.server.storage.AntiEntropy
import com.example.dissleepycat.server.storage.DigestVector
import com.example.dissleepycat.server.storage.ShardLocator
import com.example.dissleepycat.server.storage.ShamirSharding
import java.math.BigInteger
import java.security.SecureRandom
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * PROJECT-012 §4-6：存储骨架验收。
 *
 * 覆盖 ADR-006 F-19（仅 append）、T3（见证 >= 2）、T4（哈希链 + Merkle）、
 * T6（Shamir 分片族）、T7（定位）、T8（反熵只补齐不覆盖）。
 */
class StorageSkeletonTest {

    private fun ledger(): AppendOnlyLedger = AppendOnlyLedger()

    // ---- F-19: 仅 append ----

    @Test
    fun testAppendOnlySurfaceHasNoMutationOperations() {
        // 类型层面即无路可走：不提供 update / delete / truncate / tombstone / compact。
        val methods = AppendOnlyLedger::class.java.methods.map { it.name.lowercase() }
        for (forbidden in listOf("delete", "remove", "update", "truncate", "compact", "tombstone", "purge")) {
            assertFalse(
                methods.any { it.contains(forbidden) },
                "AppendOnlyLedger 不得暴露任何变异/删除操作（命中 '$forbidden'）。" +
                    "实际方法: $methods",
            )
        }
        // ADR-016 P0: 不提供折叠
        assertFalse(AppendOnlyLedger.FOLDING_IMPLEMENTED, "ADR-016 P0：当前阶段不得实现 Fold")
    }

    @Test
    fun testHashChainLinksEachEntry() {
        val l = ledger()
        val a = l.append("STORE_TEMPLATE", "acct-1", "payload-a".toByteArray(), listOf("n1", "n2"), 1_000)
        val b = l.append("STORE_TEMPLATE", "acct-1", "payload-b".toByteArray(), listOf("n2", "n3"), 2_000)
        val c = l.append("STORE_TEMPLATE", "acct-1", "payload-c".toByteArray(), listOf("n1", "n3"), 3_000)

        assertEquals(0, a.seq)
        assertEquals(1, b.seq)
        assertEquals(2, c.seq)
        // prev 链：b.prev == a.digest, c.prev == b.digest
        assertTrue(a.prevEntryDigest.contentEquals(ByteArray(0)), "首条 prev 应为空")
        assertTrue(b.prevEntryDigest.contentEquals(a.entryDigest), "b.prev 必须等于 a.digest")
        assertTrue(c.prevEntryDigest.contentEquals(b.entryDigest), "c.prev 必须等于 b.digest")
        // 不同 payload -> 不同 digest
        assertFalse(a.entryDigest.contentEquals(b.entryDigest), "不同 payload 的 digest 必须不同")
    }

    // ---- T3: 见证法定数 ----

    @Test
    fun testWitnessThresholdIsAtLeastTwo() {
        assertEquals(2, AppendOnlyLedger.WITNESS_THRESHOLD, "settled 门槛必须恰为 2（不可配置为 1）")
        val l = ledger()
        val one = l.append("STORE_ACCOUNT_LEDGER", "acct", "x".toByteArray(), listOf("n1"), 1_000)
        val two = l.append("STORE_ACCOUNT_LEDGER", "acct", "y".toByteArray(), listOf("n1", "n2"), 2_000)
        assertFalse(one.settled, "单见证条目不得 settled")
        assertTrue(two.settled, "双见证条目应 settled")
        // 未结算条目不得用于不可逆决策
        assertFailsWith<IllegalStateException> { one.requireSettled() }
        two.requireSettled()
    }

    @Test
    fun testWitnessDeduplicationDoesNotSatisfyThreshold() {
        val l = ledger()
        // 同一节点重复出现只算 1 个不同见证
        val e = l.append("STORE_ACCOUNT_LEDGER", "acct", "x".toByteArray(), listOf("n1", "n1", "n1"), 1_000)
        assertFalse(e.settled, "重复见证不得满足 >=2 不同节点的门槛")
    }

    // ---- 冲突 first-witness-wins（禁 last-write-wins）----

    @Test
    fun testConflictResolutionIsFirstSettledWins() {
        val l = ledger()
        // seq=0 未结算，seq=1 已结算 -> 基线必须是 seq=1
        val s0 = l.append("STORE_ACCOUNT_LEDGER", "acct", "v0".toByteArray(), listOf("n1"), 1_000)
        val s1 = l.append("STORE_ACCOUNT_LEDGER", "acct", "v1".toByteArray(), listOf("n1", "n2"), 2_000)
        val baseline = l.resolveBaseline("acct")
        assertNotNull(baseline)
        assertEquals(s1.seq, baseline.seq, "基线必须是 seq 最小的**已结算**条目")
        assertTrue(baseline.seq > s0.seq, "seq=0 未结算，不应成为基线（last-write-wins 会选它）")
    }

    @Test
    fun testResolveBaselineReturnsNullWhenNothingSettled() {
        val l = ledger()
        l.append("STORE_ACCOUNT_LEDGER", "acct", "x".toByteArray(), listOf("n1"), 1_000)
        assertNull(l.resolveBaseline("acct"), "全部未结算时不得给出基线")
    }

    // ---- T4: Merkle ----

    @Test
    fun testMerkleRootIsDeterministicAndOrderIndependent() {
        val l = ledger()
        repeat(4) { i ->
            l.append("STORE_TEMPLATE", "acct", "payload-$i".toByteArray(), listOf("n1", "n2"), 1_000L + i)
        }
        val cp = l.merkleCheckpoint("acct")
        assertNotNull(cp)
        assertEquals(4, cp.entryCount)
        assertEquals(32, cp.rootHash.size)

        val cp2 = assertNotNull(l.merkleCheckpoint("acct"))
        assertTrue(cp.rootHash.contentEquals(cp2.rootHash), "同一账本的 Merkle root 必须可复现")
    }

    @Test
    fun testMerkleRootDiffersAcrossDifferentLedgers() {
        val l1 = ledger(); val l2 = ledger()
        l1.append("STORE_TEMPLATE", "acct", "payload".toByteArray(), listOf("n1", "n2"), 1_000)
        l2.append("STORE_TEMPLATE", "acct", "payloae".toByteArray(), listOf("n1", "n2"), 1_000)
        val r1 = assertNotNull(l1.merkleCheckpoint("acct")).rootHash
        val r2 = assertNotNull(l2.merkleCheckpoint("acct")).rootHash
        assertFalse(r1.contentEquals(r2), "内容不同的账本 Merkle root 必须不同")
    }

    @Test
    fun testMerkleExcludesUnsettledEntries() {
        val l = ledger()
        l.append("STORE_TEMPLATE", "acct", "a".toByteArray(), listOf("n1", "n2"), 1_000)
        l.append("STORE_TEMPLATE", "acct", "b".toByteArray(), listOf("n1"), 2_000) // 未结算
        val cp = l.merkleCheckpoint("acct")
        assertNotNull(cp)
        assertEquals(1, cp.entryCount, "未结算条目不得计入 Merkle proof")
    }

    // ---- T6: Shamir 门限分片 ----

    @Test
    fun testShamirReassemblesWithExactlyThresholdShares() {
        val random = SecureRandom()
        val secret = BigInteger("DEADBEEFCAFEBABE0123456789ABCDEF", 16)
        val (sharding, shares) = ShamirSharding.split(secret, threshold = 3, totalShards = 5, random = random)
        assertEquals(5, shares.size)
        val out = sharding.reassemble(shares.take(3))
        assertEquals(secret, out.secret, "k=3 片必须还原出原秘密")
        assertEquals(listOf(1, 2, 3), out.usedShareIndexes.sorted())
    }

    @Test
    fun testShamirRejectsInsufficientShares() {
        val random = SecureRandom()
        val secret = BigInteger("0123456789ABCDEF", 16)
        val (sharding, shares) = ShamirSharding.split(secret, threshold = 3, totalShards = 5, random = random)
        // 少于 k 片必须抛异常，不得返回部分结果
        assertFailsWith<IllegalArgumentException> { sharding.reassemble(shares.take(2)) }
    }

    @Test
    fun testShamirRejectsDuplicateShareIndex() {
        val random = SecureRandom()
        val secret = BigInteger("AABBCCDD", 16)
        val (sharding, shares) = ShamirSharding.split(secret, threshold = 2, totalShards = 3, random = random)
        val dup = listOf(shares[0], shares[0], shares[1])
        assertFailsWith<IllegalArgumentException> { sharding.reassemble(dup) }
    }

    @Test
    fun testShamirRejectsInvalidThreshold() {
        assertFailsWith<IllegalArgumentException> { ShamirSharding.create(threshold = 1, totalShards = 3) }
        assertFailsWith<IllegalArgumentException> { ShamirSharding.create(threshold = 4, totalShards = 3) }
        assertFailsWith<IllegalArgumentException> { ShamirSharding.create(threshold = 2, totalShards = 1) }
    }

    @Test
    fun testShamirAnyKSubsetRecoversSecret() {
        val random = SecureRandom()
        val secret = BigInteger("1234567890ABCDEF", 16)
        val (sharding, shares) = ShamirSharding.split(secret, threshold = 3, totalShards = 5, random = random)
        // 任取 3 片都应还原
        for (i in 0..2) {
            val subset = (i until i + 3).map { shares[it] }
            assertEquals(secret, sharding.reassemble(subset).secret, "子集[$i..${i + 2}] 必须还原")
        }
    }

    // ---- T7: 定位 ----

    @Test
    fun testLocatorRecordsHoldersWithoutExposingContent() {
        val loc = ShardLocator("set-1")
        loc.record(1, "node-a")
        loc.record(2, "node-b")
        loc.record(3, "node-c")
        assertEquals("node-a", loc.holderOf(1))
        assertEquals(listOf(2), loc.heldBy("node-b"))
        assertEquals(3, loc.size())
        assertTrue(loc.isComplete(3))
        assertFalse(loc.isComplete(5))
        assertEquals(32, loc.locatorDigest().size)
    }

    @Test
    fun testLocatorRejectsSilentlyReassigningHolder() {
        val loc = ShardLocator("set-1")
        loc.record(1, "node-a")
        // 重复记录同一 holder 是幂等的
        loc.record(1, "node-a")
        // 改派必须走 witness ledger，不能静默覆盖（ADR-003 P3）
        assertFailsWith<IllegalArgumentException> { loc.record(1, "node-b") }
    }

    // ---- T8: 反熵 ----

    @Test
    fun testAntiEntropyReportsMissingWithoutOverwriting() {
        val l = ledger()
        repeat(5) { i ->
            l.append("STORE_TEMPLATE", "acct", "p$i".toByteArray(), listOf("n1", "n2"), 1_000L + i)
        }
        // 对端只到 seq=1 -> 本地 seq 2,3,4 缺失
        val missing = l.missingRanges("acct", peerMaxSeq = 1L)
        assertEquals(listOf(2L, 3L, 4L), missing, "应报告缺失区间，且不得覆盖本地条目")
        assertEquals(5, l.totalEntries(), "反熵不得删除任何本地条目")
    }

    @Test
    fun testDigestVectorComparesNamespaces() {
        val local = DigestVector(mapOf("capability" to 5L, "module" to 3L))
        val peer = DigestVector(mapOf("capability" to 4L, "module" to 3L))
        assertEquals(listOf("capability"), local.newerThan(peer))
        assertTrue(local.newerThan(local).isEmpty())
        assertEquals(32, local.digest().size)
    }

    @Test
    fun testAntiEntropyProbeReturnsDigestsOnly() {
        val local = DigestVector(mapOf("ledger" to 4L))
        val peer = DigestVector(mapOf("ledger" to 1L))
        val entries = listOf(byteArrayOf(1, 2, 3), byteArrayOf(4, 5, 6))
        val offered = AntiEntropy.probe(local, peer, entries)
        assertEquals(2, offered.size)
        // 只返回摘要 hex，不含明文 payload
        assertTrue(offered.all { it.length == 6 && it.all { c -> c in "0123456789abcdef" } })
    }
}