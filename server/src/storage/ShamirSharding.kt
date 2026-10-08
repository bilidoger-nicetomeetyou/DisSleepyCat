package com.example.dissleepycat.server.storage

import java.math.BigInteger

/**
 * Shamir 门限分片 —— ADR-011 前的过渡实现，T6 顺序：
 * `明文 → 分片 → 每片密封 → 分发`。
 *
 * ## ⚠ 生产就绪性声明（必读）
 *
 * 本实现是**骨架**，用于验证门限语义（k-of-n、定位、拒绝少于 k 片）。
 * 它**不是**生产可用的 Shamir：
 *
 * - 域是 [FIELD_PRIME]（256 bit 大素数），而契约 `SHARD_ALG_SHAMIR_BN256`
 *   要求 BN256 标量域；
 * - 使用 [BigInteger]，**不是常数时间**实现；
 * - 派生份额的随机源为 `java.security.SecureRandom`（合格），
 *   但多项式求值未做常数时间处理。
 *
 * 因此：**在切换到常数时间的 BN256 实现之前，本类不得用于保护任何真实秘密。**
 * 见 `framework/docs/adr/ADR-016-ledger-checkpoint-folding.md` 的同类纪律
 * （"不可撤销的操作必须等实测压力出现再实现"）。
 *
 * 契约字段 `SHARD_ALG_SHAMIR_BN256` 与本实现的差异记为风险 R-29（见 PROJECT-001D 报告）。
 */
class ShamirSharding private constructor(
    private val fieldPrime: BigInteger,
    private val threshold: Int,
    private val totalShards: Int,
) {

    data class Share(val index: Int, val xCoordinate: Int, val yShare: BigInteger)

    data class Reassembled(val secret: BigInteger, val usedShareIndexes: List<Int>)

    init {
        require(totalShards >= 2) { "totalShards must be >= 2, got $totalShards" }
        require(threshold in 2..totalShards) {
            "threshold must satisfy 2 <= k <= n, got k=$threshold n=$totalShards"
        }
    }

    companion object {
        /**
         * 256 bit 大素数。仅用于骨架验证。
         * 生产实现必须切换到 BN256 标量域。
         */
        val FIELD_PRIME: BigInteger = BigInteger(
            "FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEFFFFFC2F",
            16,
        )

        fun create(threshold: Int, totalShards: Int): ShamirSharding =
            ShamirSharding(FIELD_PRIME, threshold, totalShards)

        /** 从秘密整数切出 k-of-n 分片。 */
        fun split(secret: BigInteger, threshold: Int, totalShards: Int, random: java.security.SecureRandom): Pair<ShamirSharding, List<Share>> {
            val sharding = create(threshold, totalShards)
            // f(0) = secret；f(1..n) 随机
            val coefficients = mutableListOf(secret.mod(sharding.fieldPrime))
            for (i in 1 until threshold) {
                coefficients += BigInteger(sharding.fieldPrime.bitLength(), random).mod(sharding.fieldPrime)
            }
            val shares = (1..totalShards).map { x ->
                Share(
                    index = x,
                    xCoordinate = x,
                    yShare = sharding.evaluatePolynomial(coefficients, BigInteger.valueOf(x.toLong())),
                )
            }
            return sharding to shares
        }
    }

    /**
     * 多项式求值（Horner 法）。`coefficients[i]` 是 `x^i` 的系数。
     *
     * 注意：这是骨架实现，**非常数时间**，见类注释。
     */
    fun evaluatePolynomial(coefficients: List<BigInteger>, x: BigInteger): BigInteger {
        var acc = BigInteger.ZERO
        for (c in coefficients.asReversed()) {
            acc = acc.multiply(x).add(c).mod(fieldPrime)
        }
        return acc
    }

    /**
     * 由 k 片还原秘密（拉格朗日插值求 f(0)）。
     *
     * f(0) = Σ_i y_i · Π_{j≠i} (−x_j) / (x_i − x_j)   (mod p)
     *
     * 分片不足 k 片**必须抛异常**，不得返回部分结果。
     */
    fun reassemble(shares: Collection<Share>): Reassembled {
        val distinct = shares.map { it.index }.distinct()
        require(distinct.size == shares.size) {
            "duplicate share index: ${shares.map { it.index }}"
        }
        require(distinct.size >= threshold) {
            "insufficient shares: got ${distinct.size}, need >= k=$threshold"
        }
        val used = shares.sortedBy { it.index }.take(threshold)
        val xs = used.map { BigInteger.valueOf(it.xCoordinate.toLong()) }
        val ys = used.map { it.yShare }

        var secret = BigInteger.ZERO
        for (i in used.indices) {
            var numerator = BigInteger.ONE.mod(fieldPrime)
            var denominator = BigInteger.ONE.mod(fieldPrime)
            for (j in used.indices) {
                if (i == j) continue
                numerator = numerator.multiply(xs[j].negate()).mod(fieldPrime)   // (−x_j)
                denominator = denominator.multiply(xs[i].subtract(xs[j])).mod(fieldPrime)
            }
            val term = ys[i].multiply(numerator)
                .multiply(denominator.modInverse(fieldPrime))
                .mod(fieldPrime)
            secret = secret.add(term).mod(fieldPrime)
        }
        return Reassembled(secret, used.map { it.index })
    }

    fun threshold(): Int = threshold
    fun totalShards(): Int = totalShards
}

/**
 * 分片定位（T7）。
 *
 * 只暴露"谁持有哪一片"，**不暴露分片内容**。定位记录本身可审计。
 */
class ShardLocator(val shardSetId: String) {

    private val holders = LinkedHashMap<Int, String>()

    fun record(index: Int, holderNodeId: String) {
        require(index in 1..1_000_000) { "shard index out of range: $index" }
        val prev = holders[index]
        require(prev == null || prev == holderNodeId) {
            "shard $index already held by $prev; re-assignment must go through the witness ledger"
        }
        holders[index] = holderNodeId
    }

    fun holderOf(index: Int): String? = holders[index]

    fun assigned(): Map<Int, String> = LinkedHashMap(holders)

    fun heldBy(nodeId: String): List<Int> = holders.filterValues { it == nodeId }.keys.sorted()

    fun locatorDigest(): ByteArray {
        val canonical = holders.entries.sortedBy { it.key }
            .joinToString("") { "${it.key}=${it.value};" }
        return canonical.toByteArray(Charsets.UTF_8).sha256Bytes()
    }

    fun size(): Int = holders.size

    /** T7：定位只暴露持有关系。分片内容由 ShardRecord 承载，且必须已密封。 */
    fun isComplete(totalShards: Int): Boolean = holders.size == totalShards
}

/**
 * 反熵对账（T8 / P6）：摘要向量 + 缺失区间。
 *
 * 只交换摘要，不交换明文；修复方向是"补齐缺失"，不是"覆盖分歧"。
 */
data class DigestVector(val namespaces: Map<String, Long>) {

    fun digest(): ByteArray {
        val canonical = namespaces.entries.sortedBy { it.key }
            .joinToString("") { "${it.key}:${it.value};" }
        return canonical.toByteArray(Charsets.UTF_8).sha256Bytes()
    }

    fun newerThan(other: DigestVector): List<String> =
        namespaces.filter { (k, v) -> (other.namespaces[k] ?: 0L) < v }.keys.sorted()
}

object AntiEntropy {

    /**
     * 计算对账结果：谁缺什么。
     *
     * @return 缺失条目摘要列表（不含明文）。
     */
    fun probe(
        local: DigestVector,
        peer: DigestVector,
        localEntryDigests: List<ByteArray>,
    ): List<String> {
        val namespacesAhead = local.newerThan(peer)
        if (namespacesAhead.isEmpty()) return emptyList()
        return localEntryDigests.map { it.toHex() }.sorted()
    }
}