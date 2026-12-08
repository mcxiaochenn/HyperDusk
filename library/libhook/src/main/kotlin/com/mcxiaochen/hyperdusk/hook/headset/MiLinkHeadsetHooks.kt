/*
 * This file is part of HyperDusk.
 *
 * HyperDusk is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License.
 *
 * Copyright (C) 2026 HyperDusk Contributors
 */
package com.mcxiaochen.hyperdusk.hook.headset

import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.config.HyperDuskPrefs
import com.mcxiaochen.hyperdusk.hook.core.ScReflect
import com.mcxiaochen.hyperdusk.hook.core.findClassOrNull
import com.mcxiaochen.hyperdusk.hook.core.findFieldOrNull
import com.mcxiaochen.hyperdusk.hook.core.findMethodOrNull
import com.mcxiaochen.hyperdusk.hook.core.hookMethod
import com.mcxiaochen.hyperdusk.hook.headset.oppo.HeyMelodyPacketCodec
import com.mcxiaochen.hyperdusk.hook.headset.oppo.OppoDeviceCatalog
import io.github.libxposed.api.XposedModule

/**
 * `com.milink.service`（融合设备中心 / 控制中心耳机音频卡片）作用域 Hook：
 *
 * - 将 OPPO 欢律系耳机接入 `ThirdPartyHeadsetStrategy`，使 `AncBatteryController.findActiveStrategy`
 *   跳过小米私有 MMA BLE 通道，避免连接冲突；
 * - 为 `ThirdPartyHeadsetStrategy` 补齐原本缺失的实时降噪/关闭/通透状态读取与切换能力（`getAncState` / `setAncStateBlock`），
 *   全部指令通过 `MiuiBluetoothContentProvider` 转发至 `com.xiaomi.bluetooth` 单会话执行，零重复 RFCOMM Socket；
 * - 提供 `9900<productId>` 虚拟设备 ID、三电量（左/右/盒 + 充电标志）、查找耳机响铃与点击跳转原生耳机详情页能力。
 */
internal object MiLinkHeadsetHooks {

    private const val CLASS_THIRD_PARTY_STRATEGY =
        "com.miui.headset.runtime.model.ThirdPartyHeadsetStrategy"
    private const val CLASS_ANC_BATTERY_CONTROLLER =
        "com.miui.headset.runtime.AncBatteryController"
    private const val CLASS_PROFILE_CONTEXT =
        "com.miui.headset.runtime.ProfileContext"
    private const val CLASS_PROFILE_CONTEXT_KT =
        "com.miui.headset.runtime.ProfileContextKt"
    private const val CLASS_ANC_STATE = "com.miui.headset.api.AncState"
    private const val CLASS_ANC_MODE = "com.miui.headset.api.AncMode"
    private const val CLASS_HEADSET_RESULT = "com.miui.headset.api.HeadsetResult"
    private const val CLASS_FIND_RING_STATE = "com.miui.headset.api.FindRingState"

    private const val ACTION_MIUI_HEADSET_SETTINGS = "miui.bluetooth.action.HEADSET_SETTINGS"

    private val DATA_PROVIDER_URI: Uri =
        Uri.parse("content://${HyperDuskKeys.XIAOMI_HEADSET_DATA_AUTHORITY}")

    fun install(module: XposedModule, classLoader: ClassLoader) {
        val constants = loadMiLinkConstants(classLoader)
        hookProfileContext(module, classLoader)
        hookThirdPartyStrategy(module, classLoader, constants)
        hookAncBatteryController(module, classLoader, constants)
    }

    private fun hookProfileContext(module: XposedModule, classLoader: ClassLoader) {
        val profileCtxKtClass = classLoader.findClassOrNull(CLASS_PROFILE_CONTEXT_KT)
        profileCtxKtClass?.findMethodOrNull(
            "isSupportEarphone",
            arrayOf(BluetoothDevice::class.java, Boolean::class.javaPrimitiveType!!)
        )?.let { method ->
            module.hookMethod("milink:ProfileContextKt#isSupportEarphone", method) { chain ->
                val orig = chain.proceed() as? Boolean ?: false
                if (orig) return@hookMethod true
                val device = chain.args.getOrNull(0) as? BluetoothDevice
                if (isOppoFeatureEnabled() && OppoDeviceCatalog.resolveDevice(device) != null) {
                    return@hookMethod true
                }
                false
            }
        }

        val profileCtxClass = classLoader.findClassOrNull(CLASS_PROFILE_CONTEXT)
        if (profileCtxClass != null) {
            profileCtxClass.findMethodOrNull(
                "getDeviceId",
                arrayOf(BluetoothDevice::class.java)
            )?.let { method ->
                module.hookMethod("milink:ProfileContext#getDeviceId", method) { chain ->
                    val orig = chain.proceed() as? String
                    if (!orig.isNullOrEmpty()) return@hookMethod orig
                    val device = chain.args.getOrNull(0) as? BluetoothDevice
                    val model = if (isOppoFeatureEnabled()) OppoDeviceCatalog.resolveDevice(device) else null
                    model?.virtualDeviceId ?: orig
                }
            }

            profileCtxClass.findMethodOrNull(
                "getDeviceType",
                arrayOf(BluetoothDevice::class.java)
            )?.let { method ->
                module.hookMethod("milink:ProfileContext#getDeviceType", method) { chain ->
                    val orig = chain.proceed() as? Int ?: 0
                    if (orig > 0) return@hookMethod orig
                    val device = chain.args.getOrNull(0) as? BluetoothDevice
                    if (isOppoFeatureEnabled() && OppoDeviceCatalog.resolveDevice(device) != null) {
                        // Lpg/a#b(): 标准小米 TWS 耳机分支返回 1
                        return@hookMethod 1
                    }
                    orig
                }
            }
        }
    }

    private fun isOppoFeatureEnabled(): Boolean =
        HyperDuskPrefs.isFeatureEnabled(HyperDuskKeys.FEATURE_OPPO_HEADSET, false)

    private data class MiLinkApiConstants(
        val ancNotSupport: Int,
        val ancClose: Int,
        val ancOn: Int,
        val transparentOn: Int,
        val modeClose: Int,
        val modeNoiseCancelling: Int,
        val modeTransparent: Int,
        val resultSuccess: Int,
        val resultFailed: Int,
        val resultOpNotSupport: Int,
        val ringNotSupport: Int,
        val bothRing: Int,
        val bothStopRing: Int
    )

    private fun Class<*>?.staticInt(fieldName: String, fallback: Int): Int {
        val field = this?.findFieldOrNull(fieldName) ?: return fallback
        return runCatching { field.getInt(null) }.getOrDefault(fallback)
    }

    private fun loadMiLinkConstants(classLoader: ClassLoader): MiLinkApiConstants {
        val ancStateCls = classLoader.findClassOrNull(CLASS_ANC_STATE)
        val ancModeCls = classLoader.findClassOrNull(CLASS_ANC_MODE)
        val resultCls = classLoader.findClassOrNull(CLASS_HEADSET_RESULT)
        val ringCls = classLoader.findClassOrNull(CLASS_FIND_RING_STATE)

        return MiLinkApiConstants(
            ancNotSupport = ancStateCls.staticInt("AncNotSupport", -1),
            ancClose = ancStateCls.staticInt("AncClose", 0),
            ancOn = ancStateCls.staticInt("AncOn", 1),
            transparentOn = ancStateCls.staticInt("TransparentOn", 2),
            modeClose = ancModeCls.staticInt("Close", 0),
            modeNoiseCancelling = ancModeCls.staticInt("NoiseCancelling", 1),
            modeTransparent = ancModeCls.staticInt("Transparent", 2),
            resultSuccess = resultCls.staticInt("Success", 100),
            resultFailed = resultCls.staticInt("Failed", 201),
            resultOpNotSupport = resultCls.staticInt("OpNotSupport", 205),
            ringNotSupport = ringCls.staticInt("FindRingNotSupport", -1),
            bothRing = ringCls.staticInt("BothRing", 3),
            bothStopRing = ringCls.staticInt("BothStopRing", 0)
        )
    }

    private fun hookThirdPartyStrategy(
        module: XposedModule,
        classLoader: ClassLoader,
        c: MiLinkApiConstants
    ) {
        val strategyClass = classLoader.findClassOrNull(CLASS_THIRD_PARTY_STRATEGY) ?: return

        strategyClass.findMethodOrNull(
            "isThirdPartDevice",
            arrayOf(BluetoothDevice::class.java)
        )?.let { method ->
            module.hookMethod("milink:ThirdPartyHeadsetStrategy#isThirdPartDevice", method) { chain ->
                val device = chain.args.getOrNull(0) as? BluetoothDevice
                if (isOppoFeatureEnabled() && OppoDeviceCatalog.resolveDevice(device) != null) {
                    return@hookMethod true
                }
                chain.proceed()
            }
        }

        strategyClass.findMethodOrNull(
            "getDeviceId",
            arrayOf(BluetoothDevice::class.java)
        )?.let { method ->
            module.hookMethod("milink:ThirdPartyHeadsetStrategy#getDeviceId", method) { chain ->
                val device = chain.args.getOrNull(0) as? BluetoothDevice
                val localModel = if (isOppoFeatureEnabled()) OppoDeviceCatalog.resolveDevice(device) else null
                if (localModel != null && device != null) {
                    val ctx = ScReflect.fieldValue(chain.thisObject, "context") as? Context
                    val remoteId = queryOppoState(ctx, device)?.getString("virtualDeviceId")
                    return@hookMethod remoteId?.takeIf { it.isNotBlank() } ?: localModel.virtualDeviceId
                }
                chain.proceed()
            }
        }

        listOf("getBatteryLevelCache", "getBatteryCache").forEach { methodName ->
            strategyClass.findMethodOrNull(
                methodName,
                arrayOf(BluetoothDevice::class.java)
            )?.let { method ->
                module.hookMethod("milink:ThirdPartyHeadsetStrategy#$methodName", method) { chain ->
                    val device = chain.args.getOrNull(0) as? BluetoothDevice
                    if (isOppoFeatureEnabled() && device != null && OppoDeviceCatalog.resolveDevice(device) != null) {
                        val ctx = ScReflect.fieldValue(chain.thisObject, "context") as? Context
                        val stateBundle = queryOppoState(ctx, device)
                        if (stateBundle != null && stateBundle.getBoolean("supported", false)) {
                            val list = buildMiLink6IntBatteryList(stateBundle)
                            // 同步写入 ThirdPartyHeadsetStrategy.model 缓存
                            runCatching {
                                ScReflect.call(chain.thisObject, listOf("ensureModel"), device)
                                val modelObj = ScReflect.fieldValue(chain.thisObject, "model")
                                ScReflect.call(modelObj, listOf("setBattery"), list)
                            }
                            return@hookMethod list
                        }
                    }
                    chain.proceed()
                }
            }
        }

        // 为三方策略补齐降噪状态查询（原生默认写死返回 -1）
        strategyClass.findMethodOrNull(
            "getAncState",
            arrayOf(BluetoothDevice::class.java)
        )?.let { method ->
            module.hookMethod("milink:ThirdPartyHeadsetStrategy#getAncState", method) { chain ->
                val device = chain.args.getOrNull(0) as? BluetoothDevice
                val model = if (isOppoFeatureEnabled()) OppoDeviceCatalog.resolveDevice(device) else null
                if (model != null && device != null) {
                    if (!model.supportsAnc) return@hookMethod c.ancNotSupport
                    val ctx = ScReflect.fieldValue(chain.thisObject, "context") as? Context
                    val stateBundle = queryOppoState(ctx, device)
                    if (stateBundle != null && !stateBundle.getBoolean("ancSupported", true)) {
                        return@hookMethod c.ancNotSupport
                    }
                    val miuiAnc = stateBundle?.getInt("miuiAncMode", HeyMelodyPacketCodec.MIUI_ANC_OFF)
                        ?: HeyMelodyPacketCodec.MIUI_ANC_OFF
                    return@hookMethod when (miuiAnc) {
                        HeyMelodyPacketCodec.MIUI_ANC_ON -> c.ancOn
                        HeyMelodyPacketCodec.MIUI_ANC_TRANSPARENT -> c.transparentOn
                        else -> c.ancClose
                    }
                }
                chain.proceed()
            }
        }

        // 为三方策略补齐控制中心一键切降噪 / 关闭 / 通透能力
        strategyClass.findMethodOrNull(
            "setAncStateBlock",
            arrayOf(BluetoothDevice::class.java, Int::class.javaPrimitiveType!!)
        )?.let { method ->
            module.hookMethod("milink:ThirdPartyHeadsetStrategy#setAncStateBlock", method) { chain ->
                val device = chain.args.getOrNull(0) as? BluetoothDevice
                val opAncMode = chain.args.getOrNull(1) as? Int ?: c.modeClose
                val model = if (isOppoFeatureEnabled()) OppoDeviceCatalog.resolveDevice(device) else null
                if (model != null && device != null) {
                    if (!model.supportsAnc) return@hookMethod c.resultOpNotSupport
                    val ctx = ScReflect.fieldValue(chain.thisObject, "context") as? Context
                        ?: return@hookMethod c.resultFailed
                    val targetMiuiMode = when (opAncMode) {
                        c.modeNoiseCancelling -> HeyMelodyPacketCodec.MIUI_ANC_ON
                        c.modeTransparent -> HeyMelodyPacketCodec.MIUI_ANC_TRANSPARENT
                        c.modeClose -> HeyMelodyPacketCodec.MIUI_ANC_OFF
                        1 -> HeyMelodyPacketCodec.MIUI_ANC_ON
                        2 -> HeyMelodyPacketCodec.MIUI_ANC_TRANSPARENT
                        else -> HeyMelodyPacketCodec.MIUI_ANC_OFF
                    }
                    val reply = callOppoProvider(ctx, device, Bundle().apply {
                        putString("action", "set_anc_mode")
                        putInt("mode", targetMiuiMode)
                        putParcelable("device", device)
                    })
                    return@hookMethod if (reply?.getBoolean("ok", false) == true) {
                        c.resultSuccess
                    } else {
                        c.resultFailed
                    }
                }
                chain.proceed()
            }
        }

        strategyClass.findMethodOrNull(
            "getFindRingState",
            arrayOf(BluetoothDevice::class.java)
        )?.let { method ->
            module.hookMethod("milink:ThirdPartyHeadsetStrategy#getFindRingState", method) { chain ->
                val device = chain.args.getOrNull(0) as? BluetoothDevice
                val model = if (isOppoFeatureEnabled()) OppoDeviceCatalog.resolveDevice(device) else null
                if (model != null && device != null) {
                    if (!model.supportsFindDevice) return@hookMethod c.ringNotSupport
                    val ctx = ScReflect.fieldValue(chain.thisObject, "context") as? Context
                    val ringing = queryOppoState(ctx, device)?.getBoolean("findRinging", false) == true
                    return@hookMethod if (ringing) c.bothRing else c.bothStopRing
                }
                chain.proceed()
            }
        }

        strategyClass.findMethodOrNull(
            "setFindRingStateBlock",
            arrayOf(BluetoothDevice::class.java, Int::class.javaPrimitiveType!!)
        )?.let { method ->
            module.hookMethod("milink:ThirdPartyHeadsetStrategy#setFindRingStateBlock", method) { chain ->
                val device = chain.args.getOrNull(0) as? BluetoothDevice
                val ringAction = chain.args.getOrNull(1) as? Int ?: 0
                val model = if (isOppoFeatureEnabled()) OppoDeviceCatalog.resolveDevice(device) else null
                if (model != null && device != null) {
                    if (!model.supportsFindDevice) return@hookMethod c.resultOpNotSupport
                    val ctx = ScReflect.fieldValue(chain.thisObject, "context") as? Context
                        ?: return@hookMethod c.resultFailed
                    val play = ringAction > 0 && ringAction != c.bothStopRing
                    val reply = callOppoProvider(ctx, device, Bundle().apply {
                        putString("action", "set_find_ring")
                        putBoolean("play", play)
                        putParcelable("device", device)
                    })
                    return@hookMethod if (reply?.getBoolean("ok", false) == true) {
                        c.resultSuccess
                    } else {
                        c.resultFailed
                    }
                }
                chain.proceed()
            }
        }
    }

    private fun hookAncBatteryController(
        module: XposedModule,
        classLoader: ClassLoader,
        c: MiLinkApiConstants
    ) {
        val controllerClass = classLoader.findClassOrNull(CLASS_ANC_BATTERY_CONTROLLER) ?: return

        controllerClass.findMethodOrNull(
            "getDeviceId",
            arrayOf(BluetoothDevice::class.java)
        )?.let { method ->
            module.hookMethod("milink:AncBatteryController#getDeviceId", method) { chain ->
                val orig = chain.proceed() as? String
                if (!orig.isNullOrEmpty()) return@hookMethod orig
                val device = chain.args.getOrNull(0) as? BluetoothDevice
                val model = if (isOppoFeatureEnabled()) OppoDeviceCatalog.resolveDevice(device) else null
                model?.virtualDeviceId ?: orig
            }
        }

        // 允许 OPPO 降噪机型通过 AncBatteryController.isSupportOpAnc 前置校验
        controllerClass.findMethodOrNull(
            "isSupportOpAnc",
            arrayOf(BluetoothDevice::class.java, Int::class.javaPrimitiveType!!)
        )?.let { method ->
            module.hookMethod("milink:AncBatteryController#isSupportOpAnc", method) { chain ->
                val device = chain.args.getOrNull(0) as? BluetoothDevice
                val model = if (isOppoFeatureEnabled()) OppoDeviceCatalog.resolveDevice(device) else null
                if (model != null) {
                    return@hookMethod if (model.supportsAnc) c.resultSuccess else c.resultOpNotSupport
                }
                chain.proceed()
            }
        }

        // 融合设备中心卡片点击「更多设置」直达原生 MiuiHeadsetActivity
        controllerClass.findMethodOrNull(
            "switchToHeadsetActivity",
            arrayOf(BluetoothDevice::class.java)
        )?.let { method ->
            module.hookMethod("milink:AncBatteryController#switchToHeadsetActivity", method) { chain ->
                val device = chain.args.getOrNull(0) as? BluetoothDevice
                if (isOppoFeatureEnabled() && device != null && OppoDeviceCatalog.resolveDevice(device) != null) {
                    val ctx = ScReflect.fieldValue(chain.thisObject, "context") as? Context
                    if (ctx != null) {
                        val launched = runCatching {
                            val intent = Intent(ACTION_MIUI_HEADSET_SETTINGS).apply {
                                setPackage(HyperDuskKeys.PKG_SETTINGS)
                                putExtra(BluetoothDevice.EXTRA_DEVICE, device)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            }
                            ctx.startActivity(intent)
                            true
                        }.getOrDefault(false)
                        if (launched) return@hookMethod null
                    }
                }
                chain.proceed()
            }
        }
    }

    /**
     * 构造 `EarphoneSupervisorKt` 规范的 6 元整型电量列表：
     * `[leftBat, rightBat, boxBat, leftChg(0/1), rightChg(0/1), boxChg(0/1)]`
     */
    private fun buildMiLink6IntBatteryList(b: Bundle): List<Int> = listOf(
        b.getInt("leftBat", -1).let { if (it in 0..100) it else -1 },
        b.getInt("rightBat", -1).let { if (it in 0..100) it else -1 },
        b.getInt("boxBat", -1).let { if (it in 0..100) it else -1 },
        if (b.getBoolean("leftChg", false)) 1 else 0,
        if (b.getBoolean("rightChg", false)) 1 else 0,
        if (b.getBoolean("boxChg", false)) 1 else 0
    )

    private fun queryOppoState(context: Context?, device: BluetoothDevice): Bundle? {
        val ctx = context ?: return null
        return callOppoProvider(ctx, device, Bundle().apply {
            putString("action", "get_state")
            putParcelable("device", device)
        })
    }

    private fun callOppoProvider(context: Context, device: BluetoothDevice, extras: Bundle): Bundle? =
        runCatching {
            val addr = runCatching { device.address }.getOrNull().orEmpty()
            context.contentResolver.call(
                DATA_PROVIDER_URI,
                XiaomiBluetoothHooks.METHOD_HYPERDUSK_OPPO_CTRL,
                addr,
                extras
            )
        }.getOrNull()
}
