package com.example.dissleepycat.server.module

import com.example.dissleepycat.server.passive.AccountAvailability
import com.example.dissleepycat.server.passive.ModalityTier
import com.example.dissleepycat.server.passive.Outcome
import com.example.dissleepycat.server.passive.TierAvailability

/**
 * 模块注册表 —— ADR-010 §10.2。
 *
 * ## 三条核心纪律
 *
 * | # | 纪律 | 依据 |
 * |---|---|---|
 * | 1 | **Registry 是运行时权威**：模块"存在"以 registry 为准，不以文件系统/类路径为准 | §10.2.1 |
 * | 2 | **`module_id` 反向 DNS 命名，移除后永不复用** | §10.1.5 —— 避免旧签名 artifact 被新模块冒用 |
 * | 3 | **`account_req` 注册后对该 `module_id + version` 不可变** | §10.1.7 / ADR-009 M4 |
 *
 * ## 为什么"永不复用 module_id"是安全条款
 *
 * 若 `module_id` 可复用，则攻击者可以：注册一个自己的模块 A（合法签名），
 * 下线；再注册一个同 `module_id` 的恶意模块 B。
 * 若系统用缓存的 A 的信任决策去放行 B，则**签名验证被完全绕过**。
 *
 * 因此一旦某个 `module_id` 出现过，它就永久烧毁——
 * 无论那个模块后来是拒绝、下线还是删除。
 */
class ModuleRegistry(
    private val publisherKeys: PublisherKeyStore,
    private val apiWindow: FrameworkApiWindow = FrameworkApiWindow.CURRENT,
) {
    /** 契约 `ModuleState`。 */
    enum class ModuleState {
        REGISTERED,
        ACTIVE,
        INACTIVE,
        REJECTED,
    }

    /** 运行时注册项。 */
    data class Entry(
        val manifest: ModuleManifest,
        val state: ModuleState,
        val registeredAtUnixMs: Long,
        /** 拒绝原因（仅 REJECTED 时非空）。非模态呈现。 */
        val refusal: RefusalReason?,
        /** 拒绝明细（审计用）。 */
        val refusalDetail: String?,
    ) {
        val moduleKey: String get() = manifest.moduleKey()
    }

    private val byModuleKey = LinkedHashMap<String, Entry>()

    /** 永久烧毁的 `module_id`。移除后也不复用。 */
    private val burnedModuleIds = HashSet<String>()

    /** 曾出现过的 `module_id + account_req` 绑定，用于不可变性检查。 */
    private val accountReqBinding = HashMap<String, Int>()

    /** registry 版本：契约 §10.2.6，客户端据此判断本地视图新鲜度。 */
    var registryVersion: Long = 0
        private set

    fun entries(): List<Entry> = byModuleKey.values.toList()

    fun activeModules(): List<Entry> =
        byModuleKey.values.filter { it.state == ModuleState.ACTIVE }

    fun burnedIds(): Set<String> = burnedModuleIds.toSet()

    fun isBurned(moduleId: String): Boolean = moduleId in burnedModuleIds

    /**
     * 注册模块。
     *
     * @throws ModuleRejected 任何 ADR-010 §10.1/§10.2 条款不满足。
     *
     * 顺序刻意为：**烧毁检查 → 字段检查 → 窗口 → 发布者 → 签名 → 不可变性 → 重复**。
     * 先查烧毁是因为它最廉价且是最强的拒绝理由。
     */
    fun register(manifest: ModuleManifest, artifactBytes: ByteArray, nowUnixMs: Long): Entry {
        // 1. module_id 永不复用
        requireReverseDns(manifest.moduleId)
        if (manifest.moduleId in burnedModuleIds) {
            throw ModuleRejected(
                RefusalReason.ID_REUSE_ATTEMPT,
                "module_id '${manifest.moduleId}' 已永久烧毁，永不复用（ADR-010 §10.1.5）",
            )
        }

        // 2. 必需字段
        validateRequiredFields(manifest)

        // 3. canonicalization 必须冻结
        if (manifest.canonicalization != ManifestSigner.CANONICALIZATION) {
            throw ModuleRejected(
                RefusalReason.SIGNATURE_INVALID,
                "canonicalization='${manifest.canonicalization}'，只接受 " +
                    "'${ManifestSigner.CANONICALIZATION}'（ADR-010 §10.1.3）",
            )
        }

        // 4. API 窗口：拒绝，**不兼容化**
        if (!apiWindow.contains(manifest.frameworkApiMajor)) {
            throw ModuleRejected(
                RefusalReason.API_WINDOW_MISS,
                "framework_api.major=${manifest.frameworkApiMajor} 不在窗口 " +
                    "[${apiWindow.min}, ${apiWindow.max}]（ADR-010 §10.1.4：拒绝，不兼容化）",
            )
        }

        // 5. 发布者必须已在信任集合
        val publicKey = publisherKeys.lookup(manifest.publisherKeyId)
            ?: throw ModuleRejected(
                RefusalReason.PUBLISHER_UNKNOWN,
                "publisher_key_id '${manifest.publisherKeyId}' 不在宿主信任集合内",
            )

        // 6. 签名验证（注册时）
        if (!ManifestSigner.verify(manifest.canonicalBytes(), manifest.signature, publicKey)) {
            throw ModuleRejected(
                RefusalReason.SIGNATURE_INVALID,
                "Ed25519 签名验证失败（module ${manifest.moduleKey()}）",
            )
        }

        // 7. artifact 摘要必须与 manifest 声明一致
        val actualDigest = ArtifactDigest.of(artifactBytes)
        if (!actualDigest.contentEquals(manifest.artifactDigest)) {
            throw ModuleRejected(
                RefusalReason.ARTIFACT_DIGEST_MISMATCH,
                "artifact 摘要不匹配：声明=${AccountIdDigestHex.of(manifest.artifactDigest)} " +
                    "实测=${AccountIdDigestHex.of(actualDigest)}",
            )
        }

        // 8. account_req 不可变（ADR-009 M4）
        val key = manifest.moduleKey()
        accountReqBinding[key]?.let { prior ->
            if (prior != manifest.accountReq) {
                throw ModuleRejected(
                    RefusalReason.ACCOUNT_REQ_MUTATED,
                    "account_req 对 $key 不可变：原=$prior 新=${manifest.accountReq}",
                )
            }
        }

        // 9. 重复注册
        if (byModuleKey.containsKey(key)) {
            throw ModuleRejected(
                RefusalReason.DUPLICATE_MODULE_ID,
                "$key 已注册",
            )
        }

        accountReqBinding[key] = manifest.accountReq
        registryVersion++
        val entry = Entry(
            manifest = manifest,
            state = ModuleState.REGISTERED,
            registeredAtUnixMs = nowUnixMs,
            refusal = null,
            refusalDetail = null,
        )
        byModuleKey[key] = entry
        return entry
    }

    /**
     * 加载前校验 —— ADR-010 §10.1.3「注册时 + **每次加载时**」。
     *
     * 这是 TOCTOU 防护：注册后磁盘上的 artifact 可能被替换。
     * 因此每次加载都重算摘要并重验签名。
     */
    fun verifyBeforeLoad(manifest: ModuleManifest, artifactBytes: ByteArray) {
        val actualDigest = ArtifactDigest.of(artifactBytes)
        if (!actualDigest.contentEquals(manifest.artifactDigest)) {
            markRejected(manifest.moduleKey(), RefusalReason.ARTIFACT_DIGEST_MISMATCH,
                "加载时 artifact 摘要不匹配（TOCTOU 防护）")
            throw ModuleRejected(
                RefusalReason.ARTIFACT_DIGEST_MISMATCH,
                "加载时 artifact 摘要不匹配：注册后 artifact 被替换",
            )
        }
        val publicKey = publisherKeys.lookup(manifest.publisherKeyId)
            ?: throw ModuleRejected(
                RefusalReason.PUBLISHER_UNKNOWN,
                "publisher '${manifest.publisherKeyId}' 已不在信任集合内",
            )
        if (!ManifestSigner.verify(manifest.canonicalBytes(), manifest.signature, publicKey)) {
            markRejected(manifest.moduleKey(), RefusalReason.SIGNATURE_INVALID, "加载时签名验证失败")
            throw ModuleRejected(
                RefusalReason.SIGNATURE_INVALID,
                "加载时签名验证失败（TOCTOU 防护）",
            )
        }
    }

    /** 激活：`REGISTERED -> ACTIVE`。前置条件齐备时。 */
    fun activate(moduleKey: String) {
        val e = byModuleKey[moduleKey] ?: throw ModuleRejected(
            RefusalReason.SANDBOX_VIOLATION, "未注册的 module $moduleKey",
        )
        byModuleKey[moduleKey] = e.copy(state = ModuleState.ACTIVE)
        registryVersion++
    }

    /** 前置条件缺失：`-> INACTIVE`（非模态呈现，契约 §10.2.2）。 */
    fun deactivate(moduleKey: String, reason: String) {
        val e = byModuleKey[moduleKey] ?: return
        byModuleKey[moduleKey] = e.copy(
            state = ModuleState.INACTIVE,
            refusal = RefusalReason.INSUFFICIENT_PREREQUISITE,
            refusalDetail = reason,
        )
        registryVersion++
    }

    /**
     * 注销 —— **可审计的移除**（契约 §10.2.5）。
     *
     * 关键：移除模块**不删除**它产生的账本/模板数据（那些属于数据，不属于模块）。
     * 且 `module_id` **永久烧毁**，永不复用。
     */
    fun unregister(moduleKey: String) {
        val e = byModuleKey.remove(moduleKey) ?: return
        burnedModuleIds += e.manifest.moduleId
        registryVersion++
    }

    private fun markRejected(moduleKey: String, reason: RefusalReason, detail: String) {
        val e = byModuleKey[moduleKey] ?: return
        byModuleKey[moduleKey] = e.copy(
            state = ModuleState.REJECTED, refusal = reason, refusalDetail = detail,
        )
        registryVersion++
    }

    private fun requireReverseDns(moduleId: String) {
        if ("." !in moduleId) {
            throw ModuleRejected(
                RefusalReason.REQUIRED_FIELD_MISSING,
                "module_id '$moduleId' 必须为反向 DNS 命名（至少含一个点，ADR-010 §10.1.5）",
            )
        }
    }

    private fun validateRequiredFields(m: ModuleManifest) {
        val missing = buildList {
            if (m.moduleId.isBlank()) add("module_id")
            if (m.version.isBlank()) add("version")
            if (m.entrypoint.isBlank()) add("entrypoint")
            if (m.publisherKeyId.isBlank()) add("publisher_key_id")
            if (m.artifactDigest.isEmpty()) add("artifact_digest")
            if (m.signature.isEmpty()) add("signature")
            if (m.manifestSchemaVersion <= 0) add("manifest_schema_version")
            if (m.accountReq !in 0..3) add("account_req 越界（契约 AccountReq 仅 0..3）")
        }
        if (missing.isNotEmpty()) {
            throw ModuleRejected(
                RefusalReason.REQUIRED_FIELD_MISSING,
                "缺必需字段 $missing（ADR-010 §10.1.2）",
            )
        }
    }

    companion object {
        /**
         * 由 manifest 的 `account_req` 做分级可用性判定。
         *
         * **委托**给 PROJECT-013 的 `TierAvailability`——
         * 两处实现必然漂移，因此这里不复制决策表。
         */
        fun evaluateAvailability(
            accountReq: Int,
            availability: AccountAvailability,
        ): Outcome = TierAvailability.evaluate(
            ModalityTier.byId(accountReq) ?: ModalityTier.L0,
            availability,
        )

        /**
         * 校验模块声明的 `account_req` 与其 `provides` 是否一致。
         *
         * ADR-010 §10.1.7 + PROJECT-000 `02-module-grading.md` GR-02：
         * 声明的级别必须等于建议级别，或给出 override 理由。
         */
        fun validateGrading(manifest: ModuleManifest, suggestedTier: ModalityTier, overrideReason: String?): Boolean {
            if (manifest.accountReq == suggestedTier.id) return true
            return !overrideReason.isNullOrBlank()
        }
    }
}

/**
 * 模块加载器 —— ADR-010 §10.3。
 *
 * ## 本类**没有**的能力（这是设计，不是遗漏）
 *
 * | 不做 | 理由 |
 * |---|---|
 * | 类路径自动发现 | ADR-010 §10.2.1「Registry 是运行时权威，不以类路径为准」 |
 * | 从路径加载代码 | ADR-010 §10.1.6「entrypoint 是描述符，不是模块自定义的加载指令」 |
 * | 运行时反射扩权 | ADR-010 §10.3.4「模块不得直接写账户账本」 |
 * | 进程/类加载器逃逸检测 | 本层是**元数据**校验；沙箱隔离属宿主运行时 |
 *
 * 换言之：本类只处理**清单元数据**，
 * 不加载任何代码，因此**不可能**发生 classpath discovery。
 */
object ModuleLoader {

    /**
     * 加载前的全部检查（§10.1.3 + §10.1.4 + §10.3）。
     *
     * 返回描述该模块可加载的原因；失败即抛。
     */
    fun preLoad(
        registry: ModuleRegistry,
        manifest: ModuleManifest,
        artifactBytes: ByteArray,
    ): LoadPlan {
        registry.verifyBeforeLoad(manifest, artifactBytes)
        return LoadPlan(
            moduleKey = manifest.moduleKey(),
            // entrypoint 只作为**描述符**记录，不解释为加载指令
            entrypointDescriptor = manifest.entrypoint,
            frameworkApi = "${manifest.frameworkApiMajor}.${manifest.frameworkApiMinor}",
        )
    }

    /** 加载计划。刻意**不含**任何可执行对象或类引用。 */
    data class LoadPlan(
        val moduleKey: String,
        val entrypointDescriptor: String,
        val frameworkApi: String,
    )

    /**
     * 检查 entrypoint 是否试图指定任意加载路径。
     *
     * ADR-010 §10.1.6：entrypoint 是宿主可解析的**描述符**，
     * 不是模块自定义的加载指令。
     */
    fun validateEntrypoint(entrypoint: String) {
        val forbidden = listOf("classpath:", "file:", "/", "http:", "jar:", "..")
        for (bad in forbidden) {
            require(!entrypoint.startsWith(bad)) {
                "entrypoint '$entrypoint' 试图指定加载路径 '$bad'" +
                    "（ADR-010 §10.1.6：只接受宿主可解析的描述符）"
            }
        }
    }
}