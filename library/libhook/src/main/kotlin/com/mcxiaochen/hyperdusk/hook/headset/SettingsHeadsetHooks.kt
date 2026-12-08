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

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.ComponentName
import android.content.Context
import android.content.DialogInterface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys
import com.mcxiaochen.hyperdusk.config.HyperDuskPrefs
import com.mcxiaochen.hyperdusk.hook.core.ScReflect
import com.mcxiaochen.hyperdusk.hook.core.findClassOrNull
import com.mcxiaochen.hyperdusk.hook.core.findMethodOrNull
import com.mcxiaochen.hyperdusk.hook.core.hookMethod
import com.mcxiaochen.hyperdusk.hook.headset.oppo.HeyMelodyPacketCodec
import com.mcxiaochen.hyperdusk.hook.headset.oppo.OppoDeviceCatalog
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Proxy
import java.util.concurrent.Executors

/**
 * `com.android.settings` 作用域 Hook：
 *
 * 1. 放行 `HeadsetIDConstants.checkSupport` 对 `9900<productId>` 虚拟型号的白名单校验；
 * 2. 将 `OppoDeviceCatalog` 的机型真实能力动态映射到 `HeadsetIDConstants` 特征矩阵（4 档降噪深度滑块、双设备连接、剔除不兼容的小米贴合度检测与小米固件 OTA 入口）；
 * 3. 在原生 `MiuiHeadsetFragment` 注入欢律专属的「大师调音 EQ」「游戏低延迟模式」「查找耳机响铃」等原生偏好项，并补齐「佩戴检测」实时协议下发。
 */
internal object SettingsHeadsetHooks {

    private const val CLASS_HEADSET_ID_CONSTANTS =
        "com.android.settings.bluetooth.HeadsetIDConstants"
    private const val CLASS_MIUI_HEADSET_FRAGMENT =
        "com.android.settings.bluetooth.MiuiHeadsetFragment"
    private const val CLASS_DEVICE_LIST_FRAGMENT =
        "com.android.settings.bluetooth.DeviceListPreferenceFragment"
    private const val CLASS_MIUI_BT_SERVICE_CONN =
        "com.android.settings.bluetooth.MiuiBluetoothSettings\$3"

    private const val KEY_OPPO_GAME_MODE = "hyperdusk_oppo_game_mode"
    private const val KEY_OPPO_EQ_MODE = "hyperdusk_oppo_eq_mode"
    private const val KEY_OPPO_HIRES = "hyperdusk_oppo_hires"
    private const val KEY_OPPO_FIND = "hyperdusk_oppo_find_earbuds"

    private val DATA_PROVIDER_URI: Uri =
        Uri.parse("content://${HyperDuskKeys.XIAOMI_HEADSET_DATA_AUTHORITY}")

    private val bgExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "HyperDusk-SettingsOppoBridge").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    fun install(module: XposedModule, classLoader: ClassLoader) {
        hookBluetoothSettingsBinding(module, classLoader)
        hookHeadsetIdConstants(module, classLoader)
        hookMiuiHeadsetFragment(module, classLoader)
    }

    @SuppressLint("MissingPermission")
    private fun hookBluetoothSettingsBinding(module: XposedModule, classLoader: ClassLoader) {
        val listFragClass = classLoader.findClassOrNull(CLASS_DEVICE_LIST_FRAGMENT)
        if (listFragClass != null) {
            listOf("headSetFeatureIsEnable", "headSetMoreDetailEnable").forEach { methodName ->
                listFragClass.findMethodOrNull(methodName, arrayOf(Context::class.java))?.let { method ->
                    module.hookMethod("settings:DeviceListPreferenceFragment#$methodName", method) { chain ->
                        val orig = chain.proceed() as? Boolean ?: false
                        if (orig || isOppoFeatureEnabled()) true else false
                    }
                }
            }
        }

        val connClass = classLoader.findClassOrNull(CLASS_MIUI_BT_SERVICE_CONN)
        if (connClass != null) {
            connClass.findMethodOrNull(
                "onServiceConnected",
                arrayOf(ComponentName::class.java, IBinder::class.java)
            )?.let { method ->
                module.hookMethod("settings:MiuiBluetoothSettings\$3#onServiceConnected", method) { chain ->
                    val res = chain.proceed()
                    if (!isOppoFeatureEnabled()) return@hookMethod res
                    val outer = ScReflect.fieldValue(chain.thisObject, "this\$0") ?: return@hookMethod res
                    val infoHandler = ScReflect.fieldValue(outer, "mInfoHandler") as? Handler
                        ?: return@hookMethod res
                    runCatching {
                        val bonded = BluetoothAdapter.getDefaultAdapter()?.bondedDevices ?: return@runCatching
                        for (dev in bonded) {
                            if (OppoDeviceCatalog.resolveDevice(dev) != null) {
                                infoHandler.sendMessage(infoHandler.obtainMessage(0, dev))
                            }
                        }
                    }
                    res
                }
            }
        }
    }

    private fun isOppoFeatureEnabled(): Boolean =
        HyperDuskPrefs.isFeatureEnabled(HyperDuskKeys.FEATURE_OPPO_HEADSET, false)

    private fun hookHeadsetIdConstants(module: XposedModule, classLoader: ClassLoader) {
        val constantsClass = classLoader.findClassOrNull(CLASS_HEADSET_ID_CONSTANTS) ?: return

        // 1. 允许 "9900<PID>,<24位掩码>" 通过系统设置支持性校验
        constantsClass.findMethodOrNull("checkSupport", arrayOf(String::class.java))?.let { method ->
            module.hookMethod("settings:HeadsetIDConstants#checkSupport", method) { chain ->
                val str = chain.args.getOrNull(0) as? String
                if (isOppoFeatureEnabled() && !str.isNullOrEmpty()) {
                    val idPart = str.substringBefore(',')
                    if (OppoDeviceCatalog.isOppoVirtualDeviceId(idPart)) {
                        return@hookMethod true
                    }
                }
                chain.proceed()
            }
        }

        // 2. 移除小米专有 AT 贴合度检测项 (fitness_check)
        constantsClass.findMethodOrNull("isK77sHeadset", arrayOf(String::class.java))?.let { method ->
            module.hookMethod("settings:HeadsetIDConstants#isK77sHeadset", method) { chain ->
                val id = chain.args.getOrNull(0) as? String
                if (isOppoFeatureEnabled() && OppoDeviceCatalog.isOppoVirtualDeviceId(id)) {
                    return@hookMethod true
                }
                chain.proceed()
            }
        }

        // 3. 对支持多档降噪深度的 OPPO 机型开启原生 4 档降噪深度滑块 (ancAdjustView.setPointCount(4))
        constantsClass.findMethodOrNull("isK75Headset", arrayOf(String::class.java))?.let { method ->
            module.hookMethod("settings:HeadsetIDConstants#isK75Headset", method) { chain ->
                val id = chain.args.getOrNull(0) as? String
                if (isOppoFeatureEnabled() && OppoDeviceCatalog.isOppoVirtualDeviceId(id)) {
                    val model = OppoDeviceCatalog.findByVirtualDeviceId(id)
                    return@hookMethod model != null && model.supportsAnc && model.ancDepthSubModes().size >= 3
                }
                chain.proceed()
            }
        }

        // 4. 对支持双设备连接的 OPPO 机型保留原生 MultiConnectMode 开关
        constantsClass.findMethodOrNull("isK75SHeadset", arrayOf(String::class.java))?.let { method ->
            module.hookMethod("settings:HeadsetIDConstants#isK75SHeadset", method) { chain ->
                val id = chain.args.getOrNull(0) as? String
                if (isOppoFeatureEnabled() && OppoDeviceCatalog.isOppoVirtualDeviceId(id)) {
                    val model = OppoDeviceCatalog.findByVirtualDeviceId(id)
                    return@hookMethod model?.supportsDualConnect == true
                }
                chain.proceed()
            }
        }
    }

    private fun hookMiuiHeadsetFragment(module: XposedModule, classLoader: ClassLoader) {
        val fragmentClass = classLoader.findClassOrNull(CLASS_MIUI_HEADSET_FRAGMENT) ?: return
        val prefClass = classLoader.findClassOrNull("androidx.preference.Preference")

        fragmentClass.findMethodOrNull(
            "onCreateView",
            arrayOf(LayoutInflater::class.java, ViewGroup::class.java, Bundle::class.java)
        )?.let { method ->
            module.hookMethod("settings:MiuiHeadsetFragment#onCreateView", method) { chain ->
                val view = chain.proceed() as? View
                val fragment = chain.thisObject ?: return@hookMethod view
                val deviceId = ScReflect.fieldValue(fragment, "mDeviceId") as? String
                if (!isOppoFeatureEnabled() || !OppoDeviceCatalog.isOppoVirtualDeviceId(deviceId)) {
                    return@hookMethod view
                }
                val model = OppoDeviceCatalog.findByVirtualDeviceId(deviceId) ?: return@hookMethod view
                val device = ScReflect.fieldValue(fragment, "mDevice") as? BluetoothDevice

                if (view != null) {
                    adaptFragmentViews(view, model)
                }
                if (device != null) {
                    injectOppoPreferencesAndSync(module, classLoader, fragment, device, model)
                }
                view
            }
        }

        if (prefClass != null) {
            fragmentClass.findMethodOrNull(
                "onPreferenceChange",
                arrayOf(prefClass, Any::class.java)
            )?.let { method ->
                module.hookMethod("settings:MiuiHeadsetFragment#onPreferenceChange", method) { chain ->
                    val fragment = chain.thisObject
                    val deviceId = ScReflect.fieldValue(fragment, "mDeviceId") as? String
                    if (!isOppoFeatureEnabled() || !OppoDeviceCatalog.isOppoVirtualDeviceId(deviceId)) {
                        return@hookMethod chain.proceed()
                    }
                    val pref = chain.args.getOrNull(0)
                    val newValue = chain.args.getOrNull(1)
                    val key = ScReflect.call(pref, listOf("getKey")) as? String
                    val device = ScReflect.fieldValue(fragment, "mDevice") as? BluetoothDevice
                    val context = (ScReflect.fieldValue(fragment, "mActivity") as? Context)
                        ?: (ScReflect.call(fragment, listOf("getContext")) as? Context)

                    if (context != null && device != null && !key.isNullOrEmpty()) {
                        when (key) {
                            "Ineartest" -> {
                                val enabled = (newValue as? Boolean) == true
                                sendOppoControlAsync(context, device, Bundle().apply {
                                    putString("action", "set_feature")
                                    putInt("featureId", HeyMelodyPacketCodec.FEATURE_ID_WEAR_DETECTION)
                                    putBoolean("enabled", enabled)
                                })
                                return@hookMethod chain.proceed()
                            }

                            KEY_OPPO_GAME_MODE -> {
                                val enabled = (newValue as? Boolean) == true
                                sendOppoControlAsync(context, device, Bundle().apply {
                                    putString("action", "set_feature")
                                    putInt("featureId", HeyMelodyPacketCodec.FEATURE_ID_GAME_MODE)
                                    putBoolean("enabled", enabled)
                                })
                                return@hookMethod true
                            }

                            KEY_OPPO_HIRES -> {
                                val enabled = (newValue as? Boolean) == true
                                sendOppoControlAsync(context, device, Bundle().apply {
                                    putString("action", "set_feature")
                                    putInt("featureId", HeyMelodyPacketCodec.FEATURE_ID_HIGH_QUALITY_AUDIO)
                                    putBoolean("enabled", enabled)
                                })
                                return@hookMethod true
                            }

                            KEY_OPPO_FIND -> {
                                val play = (newValue as? Boolean) == true
                                sendOppoControlAsync(context, device, Bundle().apply {
                                    putString("action", "set_find_ring")
                                    putBoolean("play", play)
                                })
                                return@hookMethod true
                            }
                        }
                    }
                    chain.proceed()
                }
            }
        }
    }

    private fun adaptFragmentViews(rootView: View, model: OppoDeviceCatalog.OppoDeviceModel) {
        val ctx = rootView.context ?: return
        val res = ctx.resources
        val pkg = ctx.packageName

        // 非降噪机型隐藏降噪卡片
        if (!model.supportsAnc) {
            val ancCardId = res.getIdentifier("groupAncCard", "id", pkg)
            if (ancCardId != 0) {
                rootView.findViewById<View?>(ancCardId)?.visibility = View.GONE
            }
        }

        // 禁用小米固件升级点击与 OTA 红点（仅保留固件版本号展示）
        listOf("red_dot", "ota_red_dot").forEach { name ->
            val id = res.getIdentifier(name, "id", pkg)
            if (id != 0) {
                rootView.findViewById<View?>(id)?.visibility = View.GONE
            }
        }
        listOf("device_ota_update", "firmware_version", "headset_ota").forEach { name ->
            val id = res.getIdentifier(name, "id", pkg)
            if (id != 0) {
                rootView.findViewById<View?>(id)?.apply {
                    setOnClickListener(null)
                    isClickable = false
                }
            }
        }
    }

    private fun injectOppoPreferencesAndSync(
        module: XposedModule,
        classLoader: ClassLoader,
        fragment: Any,
        device: BluetoothDevice,
        model: OppoDeviceCatalog.OppoDeviceModel
    ) {
        try {
            val prefContext = (ScReflect.call(fragment, listOf("getPrefContext", "getContext")) as? Context)
                ?: (ScReflect.fieldValue(fragment, "mActivity") as? Context)
                ?: return
            val switchGroup = ScReflect.call(fragment, listOf("findPreference"), "switchConfig")
                ?: ScReflect.call(fragment, listOf("getPreferenceScreen"))
                ?: return

            val checkBoxClass = classLoader.findClassOrNull("androidx.preference.CheckBoxPreference")
            val basePrefClass = classLoader.findClassOrNull("androidx.preference.Preference")
            val clickListenerIntf =
                classLoader.findClassOrNull("androidx.preference.Preference\$OnPreferenceClickListener")

            if (checkBoxClass != null) {
                if (model.supportsGameMode && findPref(switchGroup, KEY_OPPO_GAME_MODE) == null) {
                    createCheckBoxPref(
                        checkBoxClass,
                        prefContext,
                        fragment,
                        KEY_OPPO_GAME_MODE,
                        "游戏模式（低延迟）",
                        "降低游戏与影音场景蓝牙音频延迟"
                    )?.let { addPref(switchGroup, it) }
                }

                if (model.supportsHiRes && findPref(switchGroup, KEY_OPPO_HIRES) == null) {
                    createCheckBoxPref(
                        checkBoxClass,
                        prefContext,
                        fragment,
                        KEY_OPPO_HIRES,
                        "高清音质增强",
                        "启用欢律高解析音频增强特性"
                    )?.let { addPref(switchGroup, it) }
                }

                if (model.supportsFindDevice && findPref(switchGroup, KEY_OPPO_FIND) == null) {
                    createCheckBoxPref(
                        checkBoxClass,
                        prefContext,
                        fragment,
                        KEY_OPPO_FIND,
                        "查找耳机（播放响铃）",
                        "使耳机发出高频蜂鸣声，佩戴入耳时请勿开启"
                    )?.let { addPref(switchGroup, it) }
                }
            }

            if (model.supportsEq && basePrefClass != null && clickListenerIntf != null &&
                findPref(switchGroup, KEY_OPPO_EQ_MODE) == null
            ) {
                createEqPreference(
                    basePrefClass,
                    clickListenerIntf,
                    prefContext,
                    fragment,
                    device,
                    model
                )?.let { addPref(switchGroup, it) }
            }

            // 异步从 com.xiaomi.bluetooth 同步实时状态至偏好项
            syncStateFromProvider(prefContext, fragment, switchGroup, device, model)
        } catch (t: Throwable) {
            module.log(Log.WARN, HyperDuskKeys.TAG, "inject OPPO preferences failed", t)
        }
    }

    private fun createCheckBoxPref(
        checkBoxClass: Class<*>,
        prefContext: Context,
        fragment: Any,
        key: String,
        title: String,
        summary: String
    ): Any? = runCatching {
        val pref = checkBoxClass.getConstructor(Context::class.java).newInstance(prefContext)
        ScReflect.call(pref, listOf("setKey"), key)
        ScReflect.call(pref, listOf("setTitle"), title)
        ScReflect.call(pref, listOf("setSummary"), summary)
        ScReflect.call(pref, listOf("setPersistent"), false)
        ScReflect.call(pref, listOf("setOnPreferenceChangeListener"), fragment)
        pref
    }.getOrNull()

    private fun createEqPreference(
        basePrefClass: Class<*>,
        clickListenerIntf: Class<*>,
        prefContext: Context,
        fragment: Any,
        device: BluetoothDevice,
        model: OppoDeviceCatalog.OppoDeviceModel
    ): Any? = runCatching {
        val pref = basePrefClass.getConstructor(Context::class.java).newInstance(prefContext)
        ScReflect.call(pref, listOf("setKey"), KEY_OPPO_EQ_MODE)
        ScReflect.call(pref, listOf("setTitle"), "大师调音（均衡器）")
        ScReflect.call(pref, listOf("setSummary"), eqModeDisplayName(1))
        ScReflect.call(pref, listOf("setPersistent"), false)

        val eqOptions = buildEqOptions(model)
        val listener = Proxy.newProxyInstance(
            clickListenerIntf.classLoader,
            arrayOf(clickListenerIntf)
        ) { _, method, _ ->
            if (method.name == "onPreferenceClick") {
                val activity = (ScReflect.fieldValue(fragment, "mActivity") as? Activity)
                    ?: (prefContext as? Activity)
                if (activity != null && !activity.isFinishing) {
                    showEqPickerDialog(activity, pref, device, eqOptions)
                }
                true
            } else {
                false
            }
        }
        ScReflect.call(pref, listOf("setOnPreferenceClickListener"), listener)
        pref
    }.getOrNull()

    private fun buildEqOptions(model: OppoDeviceCatalog.OppoDeviceModel): List<Pair<Int, String>> {
        val modes = model.eqModes.ifEmpty { listOf(1, 2, 3) }.distinct()
        return modes.map { idx -> idx to eqModeDisplayName(idx) }
    }

    private fun eqModeDisplayName(index: Int): String = when (index) {
        0, 1 -> "均衡（默认原音）"
        2 -> "清澈人声"
        3 -> "澎湃低音"
        4 -> "纯粹原音"
        5 -> "悠扬高音"
        else -> "大师预设 #$index"
    }

    private fun showEqPickerDialog(
        activity: Activity,
        eqPref: Any,
        device: BluetoothDevice,
        options: List<Pair<Int, String>>
    ) {
        val currentSummary = (ScReflect.call(eqPref, listOf("getSummary")) as? CharSequence)?.toString().orEmpty()
        val checkedIdx = options.indexOfFirst { it.second == currentSummary }.coerceAtLeast(0)
        val labels = options.map { it.second as CharSequence }.toTypedArray()

        val listener = DialogInterface.OnClickListener { dialog, which ->
            val chosen = options.getOrNull(which) ?: return@OnClickListener
            ScReflect.call(eqPref, listOf("setSummary"), chosen.second)
            sendOppoControlAsync(activity, device, Bundle().apply {
                putString("action", "set_eq")
                putInt("eqMode", chosen.first)
            })
            dialog.dismiss()
        }

        val shownMiuix = runCatching {
            val builderCls = activity.classLoader.loadClass("miuix.appcompat.app.AlertDialog\$Builder")
            val builder = builderCls.getConstructor(Context::class.java).newInstance(activity)
            builderCls.getMethod("setTitle", CharSequence::class.java)
                .invoke(builder, "大师调音（均衡器）")
            builderCls.getMethod(
                "setSingleChoiceItems",
                Array<CharSequence>::class.java,
                Int::class.javaPrimitiveType,
                DialogInterface.OnClickListener::class.java
            ).invoke(builder, labels, checkedIdx, listener)
            builderCls.getMethod(
                "setNegativeButton",
                Int::class.javaPrimitiveType,
                DialogInterface.OnClickListener::class.java
            ).invoke(builder, android.R.string.cancel, null)
            builderCls.getMethod("show").invoke(builder)
            true
        }.getOrDefault(false)

        if (!shownMiuix) {
            AlertDialog.Builder(activity)
                .setTitle("大师调音（均衡器）")
                .setSingleChoiceItems(labels, checkedIdx, listener)
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun syncStateFromProvider(
        context: Context,
        fragment: Any,
        switchGroup: Any,
        device: BluetoothDevice,
        model: OppoDeviceCatalog.OppoDeviceModel
    ) {
        val appCtx = context.applicationContext ?: context
        bgExecutor.execute {
            val reply = callOppoProvider(appCtx, device, Bundle().apply {
                putString("action", "get_state")
                putParcelable("device", device)
            }) ?: return@execute
            if (!reply.getBoolean("supported", false)) return@execute

            mainHandler.post {
                runCatching {
                    findPref(switchGroup, "Ineartest")?.let {
                        ScReflect.call(it, listOf("setChecked"), reply.getBoolean("wearDetect", true))
                    }
                    findPref(switchGroup, "MultiConnectMode")?.let {
                        ScReflect.call(it, listOf("setChecked"), reply.getBoolean("dualConnect", false))
                    }
                    findPref(switchGroup, KEY_OPPO_GAME_MODE)?.let {
                        ScReflect.call(it, listOf("setChecked"), reply.getBoolean("gameMode", false))
                    }
                    findPref(switchGroup, KEY_OPPO_HIRES)?.let {
                        ScReflect.call(it, listOf("setChecked"), reply.getBoolean("hiRes", false))
                    }
                    findPref(switchGroup, KEY_OPPO_FIND)?.let {
                        ScReflect.call(it, listOf("setChecked"), reply.getBoolean("findRinging", false))
                    }
                    if (model.supportsEq) {
                        val eqIdx = reply.getInt("eqMode", 1).let { if (it <= 0) 1 else it }
                        findPref(switchGroup, KEY_OPPO_EQ_MODE)?.let {
                            ScReflect.call(it, listOf("setSummary"), eqModeDisplayName(eqIdx))
                        }
                    }
                    // 保留片段引用避免编译器警告
                    fragment.hashCode()
                }
            }
        }
    }

    private fun findPref(group: Any, key: String): Any? =
        ScReflect.call(group, listOf("findPreference"), key)

    private fun addPref(group: Any, pref: Any) {
        ScReflect.call(group, listOf("addPreference"), pref)
    }

    private fun sendOppoControlAsync(context: Context, device: BluetoothDevice, extras: Bundle) {
        val appCtx = context.applicationContext ?: context
        extras.putParcelable("device", device)
        bgExecutor.execute {
            callOppoProvider(appCtx, device, extras)
        }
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
