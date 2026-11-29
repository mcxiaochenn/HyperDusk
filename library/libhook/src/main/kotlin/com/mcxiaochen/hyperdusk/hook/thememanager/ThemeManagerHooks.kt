package com.mcxiaochen.hyperdusk.hook.thememanager

import android.net.Uri
import android.util.Log
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.config.HyperDuskPrefs
import com.mcxiaochen.hyperdusk.hook.core.ScReflect
import com.mcxiaochen.hyperdusk.hook.core.findClassOrNull
import com.mcxiaochen.hyperdusk.hook.core.hookMethod
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * `com.android.thememanager`（主题商店）允许用户导入自己的主题 Hook。
 *
 * ### 逆向原理（基于 HyperOS 主题商店 11.5.4.0 / 11.5.6.0）
 * 1. **从 SD 卡导入 `.mtz` 校验关卡**：
 *    用户在「我的 -> 主题 -> 从SD卡导入」选择 `.mtz` 文件后，
 *    `LocalThemeFragment#onActivityResult(int requestCode, int resultCode, Intent data)`
 *    当 `requestCode == 100` 时调用了 `BaseLocalPresenter#fn3e(uri, resourceContext, 0, null)`，
 *    故意将第三个 `int` 参数硬编码为 `0`（而非 `100`），再传递给
 *    `com.android.thememanager.controller.local.ImportResourceTask(Uri, NewResourceContext, int, ResourceImportListener)`。
 *    而 `ImportResourceTask#doInBackground` 仅在该 `int` 字段等于 `100` 时才调用
 *    `ThemeImportManager#t(ResourceContext, Resource)` 执行 `.mtz` 解包与本地主题入库。
 *    通过修正 `ImportResourceTask`（及旧版 `LocalResourceListFragment$ImportResourceAsyncTask`）
 *    构造后的请求码字段为 `100`，即可恢复原生的本地 `.mtz` 导入与列表自动刷新流程。
 *
 * 2. **本地自制导入主题应用时的本地校验关卡（严格限定仅本地 SD 卡导入主题，绝不触碰在线商店资源）**：
 *    从 SD 卡导入的自制 `.mtz` 经 `ThemeImportService` 解析 `description.xml` 入库后，
 *    其 `Resource#getOnlineId()` 与 `Resource#getProductId()` 均为空，且无在线商店价格与服务器下发的 `.mra` 授权文件。
 *    当用户在本地主题详情页点击「应用」时，`OnlineResourceDetailPresenter` 会调用
 *    `DrmService` 的本地校验方法 `(Resource) -> DrmManager$DrmResult`；若未通过则尝试用空的 `productId`
 *    向服务器请求 `downloadRights`，服务器返回 402 后界面显示
 *    「服务暂不可用，请稍候再试 error: downloadRight|402」。
 *    通过仅对「无 `onlineId`、无 `productId`、无 `downloadUrl` 且价格为 0，并且存在本地
 *    `localId`/`contentPath`/`metaPath`/`filePath` 的纯本地 SD 卡导入资源」放行本地校验，
 *    既允许开发者/用户应用自己导入的 `.mtz` 主题，又完全保留在线商店已有主题（含付费主题）的原始购买与 DRM 校验逻辑。
 *
 * 注意：本地导入资源在 `ThemeImportService` 入库后只保证有 `localId` 与 `contentPath`，
 * `metaPath` 在 `Resource` 对象上通常为 `null`（`ResourceResolver#getMetaPath()` 才会按 localId
 * 计算路径）。早期实现只检查 `metaPath`/`filePath`，导致本地主题被误判为在线资源而继续请求
 * `downloadRights`，因此这里必须以 `localId` 作为本地身份的主判据。
 */
internal object ThemeManagerHooks {

    private const val TAG = HyperDuskKeys.TAG

    private const val CLASS_IMPORT_RESOURCE_TASK =
        "com.android.thememanager.controller.local.ImportResourceTask"
    private const val CLASS_LEGACY_IMPORT_TASK =
        "com.android.thememanager.activity.LocalResourceListFragment\$ImportResourceAsyncTask"
    private const val CLASS_DRM_SERVICE =
        "com.android.thememanager.controller.online.DrmService"
    private const val CLASS_RESOURCE =
        "com.android.thememanager.basemodule.resource.model.Resource"
    private const val CLASS_DRM_RESULT =
        "miui.drm.DrmManager\$DrmResult"

    private const val REQUEST_CODE_PICK_THEME_FILE = 100

    private val loggedImportFix = AtomicBoolean(false)
    private val loggedLocalApplyPass = AtomicBoolean(false)
    private val loggedUnrecognizedApply = AtomicBoolean(false)

    fun install(module: XposedModule, classLoader: ClassLoader) {
        module.log(Log.INFO, TAG, "installing thememanager local SD-card import hooks")
        installImportTaskHook(module, classLoader, CLASS_IMPORT_RESOURCE_TASK)
        installImportTaskHook(module, classLoader, CLASS_LEGACY_IMPORT_TASK)
        installLocalImportedResourceVerifyHook(module, classLoader)
    }

    private fun installImportTaskHook(
        module: XposedModule,
        classLoader: ClassLoader,
        taskClassName: String,
    ) {
        val taskClass = classLoader.findClassOrNull(taskClassName) ?: return
        val intFields = taskClass.declaredFields.filter { field ->
            !Modifier.isStatic(field.modifiers) && field.type == Int::class.javaPrimitiveType
        }.onEach { field ->
            try {
                field.isAccessible = true
            } catch (_: Throwable) {
            }
        }
        if (intFields.isEmpty()) {
            module.log(Log.WARN, TAG, "thememanager import task has no int requestCode field: $taskClassName")
            return
        }

        var hookedCount = 0
        for (constructor in taskClass.declaredConstructors) {
            val hasUri = constructor.parameterTypes.any { it == Uri::class.java }
            val hasInt = constructor.parameterTypes.any { it == Int::class.javaPrimitiveType }
            if (!hasUri || !hasInt) continue

            try {
                constructor.isAccessible = true
                module.hook(constructor)
                    .setId("thememanager:${taskClass.simpleName}#<init>")
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val result = chain.proceed()
                        try {
                            if (HyperDuskPrefs.isFeatureEnabled(HyperDuskKeys.FEATURE_THEME_IMPORT)) {
                                val instance = chain.getThisObject()
                                if (instance != null) {
                                    for (field in intFields) {
                                        val current = field.getInt(instance)
                                        if (current == 0) {
                                            field.setInt(instance, REQUEST_CODE_PICK_THEME_FILE)
                                            if (loggedImportFix.compareAndSet(false, true)) {
                                                module.log(
                                                    Log.INFO,
                                                    TAG,
                                                    "restored SD-card theme import requestCode (0 -> $REQUEST_CODE_PICK_THEME_FILE) on ${taskClass.name}#${field.name}",
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        } catch (t: Throwable) {
                            module.log(Log.WARN, TAG, "failed to patch import requestCode on ${taskClass.name}", t)
                        }
                        result
                    }
                hookedCount++
            } catch (t: Throwable) {
                module.log(Log.WARN, TAG, "hook constructor failed on ${taskClass.name}", t)
            }
        }
        if (hookedCount > 0) {
            module.log(Log.INFO, TAG, "thememanager import task hook installed on $taskClassName (constructors=$hookedCount)")
        }
    }

    private fun installLocalImportedResourceVerifyHook(
        module: XposedModule,
        classLoader: ClassLoader,
    ) {
        val drmServiceClass = classLoader.findClassOrNull(CLASS_DRM_SERVICE)
        val resourceClass = classLoader.findClassOrNull(CLASS_RESOURCE)
        val drmResultClass = classLoader.findClassOrNull(CLASS_DRM_RESULT)
        if (drmServiceClass == null || resourceClass == null || drmResultClass == null) {
            module.log(
                Log.WARN,
                TAG,
                "thememanager local verify hook skipped: DrmService/Resource/DrmResult class not found",
            )
            return
        }

        val drmSuccess = drmResultClass.enumConstants?.firstOrNull { constant ->
            (constant as? Enum<*>)?.name == "DRM_SUCCESS"
        }
        if (drmSuccess == null) {
            module.log(Log.WARN, TAG, "thememanager local verify hook skipped: DRM_SUCCESS enum not found")
            return
        }

        // 按方法签名 (Resource) -> DrmManager$DrmResult 唯一定位 DrmService#q(Resource)，不依赖混淆方法名
        val checkMethod = drmServiceClass.declaredMethods.firstOrNull { method ->
            !Modifier.isStatic(method.modifiers) &&
                method.parameterCount == 1 &&
                method.parameterTypes[0] == resourceClass &&
                method.returnType == drmResultClass
        }
        if (checkMethod == null) {
            module.log(
                Log.WARN,
                TAG,
                "thememanager local verify hook skipped: (Resource)DrmResult method not found on ${drmServiceClass.name}",
            )
            return
        }

        module.hookMethod("thememanager:DrmService#checkLocalImportedResource", checkMethod) { chain ->
            val originalResult = chain.proceed()
            try {
                if (originalResult != drmSuccess &&
                    HyperDuskPrefs.isFeatureEnabled(HyperDuskKeys.FEATURE_THEME_IMPORT)
                ) {
                    val resource = chain.getArg(0)
                    if (isStrictlyLocalSdCardImportedResource(resource)) {
                        if (loggedLocalApplyPass.compareAndSet(false, true)) {
                            module.log(
                                Log.INFO,
                                TAG,
                                "allowed applying user-imported local SD-card theme resource",
                            )
                        }
                        return@hookMethod drmSuccess
                    }
                    if (loggedUnrecognizedApply.compareAndSet(false, true)) {
                        val onlineIdPresent = hasText(resource, "getOnlineId")
                        val productIdPresent = hasText(resource, "getProductId")
                        val downloadUrlPresent = hasText(resource, "getDownloadUrl")
                        val localIdPresent = hasText(resource, "getLocalId")
                        val contentPathPresent = hasText(resource, "getContentPath")
                        val metaPathPresent = hasText(resource, "getMetaPath")
                        module.log(
                            Log.WARN,
                            TAG,
                            "theme DRM check failed; resource not recognized as SD-card import " +
                                "(onlineId=$onlineIdPresent, productId=$productIdPresent, " +
                                "downloadUrl=$downloadUrlPresent, localId=$localIdPresent, " +
                                "contentPath=$contentPathPresent, metaPath=$metaPathPresent, " +
                                "result=$originalResult)",
                        )
                    }
                }
            } catch (t: Throwable) {
                module.log(Log.WARN, TAG, "thememanager local imported resource check failed", t)
            }
            originalResult
        }
        module.log(
            Log.INFO,
            TAG,
            "thememanager local imported resource verify hook installed on ${drmServiceClass.name}#${checkMethod.name}",
        )
    }

    /**
     * 严格判定该 `Resource` 是否为用户通过 SD 卡本地导入的自制 `.mtz` 资源：
     * - 必须没有在线商店 `onlineId`、`productId`、`downloadUrl`；
     * - 必须没有在线定价（`productPrice <= 0` 且 `originPrice <= 0`）；
     * - 必须存在本地标识：`localId`、`contentPath`、`metaPath` 或旧版 `filePath` 至少一个非空。
     *
     * 本地导入资源入库后 `metaPath` 通常为空，只有 `localId` 与 `contentPath` 可靠；
     * 若只检查 `metaPath`，会把合法本地主题误判为在线资源，继续请求 `downloadRights` 并触发 402。
     *
     * 任何来自主题商店在线目录的资源（含付费/在线试用主题）均带有 `onlineId` / `productId` / 定价信息，
     * 此函数会返回 `false`，绝不绕过在线商店资源的购买与版权校验。
     */
    private fun isStrictlyLocalSdCardImportedResource(resource: Any?): Boolean {
        if (resource == null) return false
        if (hasText(resource, "getOnlineId")) return false
        if (hasText(resource, "getProductId")) return false
        if (hasText(resource, "getDownloadUrl")) return false

        val productPrice = (ScReflect.call(resource, listOf("getProductPrice")) as? Number)?.toInt() ?: 0
        val originPrice = (ScReflect.call(resource, listOf("getOriginPrice")) as? Number)?.toInt() ?: 0
        if (productPrice > 0 || originPrice > 0) return false

        return hasText(resource, "getLocalId") ||
            hasText(resource, "getContentPath") ||
            hasText(resource, "getMetaPath") ||
            hasText(resource, "getFilePath")
    }

    /** 读取无参 getter，返回去空白后的字符串是否非空；方法不存在或抛异常时按空处理。 */
    private fun hasText(target: Any?, methodName: String): Boolean =
        !((ScReflect.call(target, listOf(methodName)) as? String)?.trim().isNullOrEmpty())
}
