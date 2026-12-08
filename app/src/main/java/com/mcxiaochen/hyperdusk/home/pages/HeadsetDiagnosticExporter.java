/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.home.pages;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;

import com.mcxiaochen.hyperdusk.BuildConfig;
import com.mcxiaochen.hyperdusk.common.utils.PrefsBridge;
import com.mcxiaochen.hyperdusk.config.HyperDuskKeys;
import com.mcxiaochen.hyperdusk.utils.RootShell;
import com.mcxiaochen.hyperdusk.utils.ScopeManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import fan.appcompat.app.AlertDialog;

/**
 * OPPO（欢律系）耳机适配信息与协议报文一键提取导出工具。
 *
 * <p>导出内容包含：
 * <ul>
 *     <li>已配对/已连接音频设备的脱敏蓝牙特征（OUI 掩码 MAC、名称、BluetoothClass、SDP UUID 列表）；</li>
 *     <li>{@code com.xiaomi.bluetooth} 进程内 {@code HeyMelodyRfcommSession} 的实时状态快照与 200 条十六进制报文环形缓冲；</li>
 *     <li>当宿主会话尚未激活时，对用户选中的已连接耳机执行一次只读无副作用的欢律握手探测（仅发 0x01xx/0x03xx 查询帧）；</li>
 *     <li>作用域勾选状态、宿主应用版本号以及脱敏后的相关 Logcat 摘要，最终打包为 ZIP 并调起系统分享。</li>
 * </ul>
 */
public final class HeadsetDiagnosticExporter {

    private static final UUID UUID_HEYMELODY_PRIMARY =
        UUID.fromString("0000079A-D102-11E1-9B23-00025B00A5A5");
    private static final UUID UUID_HEYMELODY_LEGACY =
        UUID.fromString("00001107-D102-11E1-9B23-00025B00A5A5");
    private static final UUID UUID_HEYMELODY_ALT =
        UUID.fromString("DF21FE2C-2515-4FDB-8886-F12C4D67927C");

    private static final Pattern MAC_MASK_PATTERN = Pattern.compile(
        "([0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}):[0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}"
    );

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private HeadsetDiagnosticExporter() {
    }

    /** 从宿主诊断 Bundle 统一解包 activeSessions（优先读取 {@code snapshot_json}，兼容旧字段）。 */
    @NonNull
    public static JSONArray extractActiveSessions(@Nullable Bundle bundle) {
        if (bundle == null) return new JSONArray();
        String snapRaw = bundle.getString("snapshot_json");
        if (snapRaw != null && !snapRaw.isEmpty()) {
            try {
                JSONObject obj = new JSONObject(snapRaw);
                JSONArray arr = obj.optJSONArray("activeSessions");
                if (arr != null) return arr;
            } catch (Throwable ignored) {
            }
        }
        return safeParseJsonArray(bundle.getString("sessionsJson", "[]"));
    }

    private static int resolveHostCatalogModelCount(@Nullable Bundle bundle) {
        if (bundle == null) return 0;
        String snapRaw = bundle.getString("snapshot_json");
        if (snapRaw != null && !snapRaw.isEmpty()) {
            try {
                JSONObject obj = new JSONObject(snapRaw);
                if (obj.has("catalogModelsCount")) {
                    return obj.optInt("catalogModelsCount", 0);
                }
            } catch (Throwable ignored) {
            }
        }
        return bundle.getInt("catalogModelCount", 0);
    }

    private static void appendHostPacketLogs(
        @Nullable Bundle bundle,
        @NonNull List<String> out
    ) {
        if (bundle == null) return;
        String snapRaw = bundle.getString("snapshot_json");
        if (snapRaw != null && !snapRaw.isEmpty()) {
            try {
                JSONObject obj = new JSONObject(snapRaw);
                JSONArray logs = obj.optJSONArray("packetLogs");
                if (logs != null) {
                    for (int i = 0; i < logs.length(); i++) {
                        String line = logs.optString(i, "");
                        if (!line.isEmpty()) out.add(sanitizeText(line));
                    }
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        ArrayList<String> legacyLogs = bundle.getStringArrayList("packetLogs");
        if (legacyLogs != null) {
            for (String line : legacyLogs) {
                out.add(sanitizeText(line));
            }
        }
    }

    /** 查询 {@code com.xiaomi.bluetooth} 当前会话快照（供功能页状态卡与诊断导出共用）。 */
    @Nullable
    public static Bundle queryBluetoothSessionBundle(@NonNull Context context) {
        try {
            Uri uri = Uri.parse("content://" + HyperDuskKeys.XIAOMI_HEADSET_DATA_AUTHORITY);
            return context.getContentResolver().call(
                uri,
                HyperDuskKeys.METHOD_HYPERDUSK_DUMP_SESSION,
                null,
                null
            );
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressLint("MissingPermission")
    public static void startInteractiveExport(@NonNull Activity activity) {
        if (activity.isFinishing() || activity.isDestroyed()) return;

        List<BluetoothDevice> candidates = getSortedBondedDevices();
        if (candidates.size() <= 1) {
            BluetoothDevice singleTarget = candidates.isEmpty() ? null : candidates.get(0);
            runExportAsync(activity, candidates, singleTarget);
            return;
        }

        CharSequence[] items = new CharSequence[candidates.size() + 1];
        items[0] = "全部已配对设备 + 当前活跃会话（仅对首个已连接耳机探测）";
        BluetoothDevice firstConnected = null;
        for (int i = 0; i < candidates.size(); i++) {
            BluetoothDevice dev = candidates.get(i);
            boolean connected = isDeviceConnected(dev);
            if (connected && firstConnected == null) {
                firstConnected = dev;
            }
            String name = safeDeviceName(dev);
            String masked = maskMac(safeAddress(dev));
            items[i + 1] = (connected ? "[已连接] " : "[已配对] ") + name + " (" + masked + ")";
        }

        final BluetoothDevice defaultProbeTarget = firstConnected;
        new AlertDialog.Builder(activity)
            .setTitle("选择要提取适配信息的耳机")
            .setItems(items, (dialog, which) -> {
                BluetoothDevice probeTarget = which == 0
                    ? defaultProbeTarget
                    : candidates.get(which - 1);
                runExportAsync(activity, candidates, probeTarget);
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private static void runExportAsync(
        @NonNull Activity activity,
        @NonNull List<BluetoothDevice> allBonded,
        @Nullable BluetoothDevice probeTarget
    ) {
        Context appContext = activity.getApplicationContext();
        Toast.makeText(activity, "正在采集耳机蓝牙特征、握手信息与协议日志…", Toast.LENGTH_SHORT).show();

        new Thread(() -> {
            try {
                ExportArtifact artifact = buildExportArtifact(appContext, allBonded, probeTarget);
                MAIN_HANDLER.post(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    showExportReadyDialog(activity, artifact);
                });
            } catch (Throwable t) {
                String msg = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                MAIN_HANDLER.post(() ->
                    Toast.makeText(appContext, "提取失败：" + msg, Toast.LENGTH_LONG).show()
                );
            }
        }, "HyperDusk-HeadsetDiagExport").start();
    }

    private record ExportArtifact(File zipFile, String summaryText) {
    }

    @SuppressLint("MissingPermission")
    private static ExportArtifact buildExportArtifact(
        @NonNull Context context,
        @NonNull List<BluetoothDevice> allBonded,
        @Nullable BluetoothDevice probeTarget
    ) throws Exception {
        String timestamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        JSONObject root = new JSONObject();
        root.put("schemaVersion", 1);
        root.put("generatedAt", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT).format(new Date()));

        // 1. 模块与系统环境信息
        JSONObject env = new JSONObject();
        env.put("hyperduskVersion", BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")");
        env.put("gitHash", BuildConfig.GIT_HASH);
        env.put("deviceModel", Build.MODEL);
        env.put("deviceCode", Build.DEVICE);
        env.put("manufacturer", Build.MANUFACTURER);
        env.put("sdkInt", Build.VERSION.SDK_INT);
        env.put("osIncremental", Build.VERSION.INCREMENTAL);
        env.put("moduleEnabled", PrefsBridge.getBoolean(HyperDuskKeys.PREF_MODULE_ENABLED, true));
        env.put("oppoFeatureEnabled", PrefsBridge.getBoolean(HyperDuskKeys.FEATURE_OPPO_HEADSET, false));
        env.put("oppoArtworkEnabled", PrefsBridge.getBoolean(HyperDuskKeys.FEATURE_OPPO_HEADSET_ARTWORK, false));
        env.put("oppoIslandEnabled", PrefsBridge.getBoolean(HyperDuskKeys.FEATURE_OPPO_HEADSET_ISLAND, false));
        env.put("oppoPopupEnabled", PrefsBridge.getBoolean(HyperDuskKeys.FEATURE_OPPO_HEADSET_POPUP, false));

        Set<String> activeScopes = ScopeManager.peekNormalizedScopeSync();
        JSONArray scopeArr = new JSONArray();
        if (activeScopes != null) {
            for (String s : activeScopes) scopeArr.put(s);
        }
        env.put("activeXposedScopes", scopeArr);
        env.put("pkgXiaomiBluetooth", queryPkgVersion(context, HyperDuskKeys.PKG_XIAOMI_BLUETOOTH));
        env.put("pkgMiLinkService", queryPkgVersion(context, HyperDuskKeys.PKG_MILINK_SERVICE));
        env.put("pkgSettings", queryPkgVersion(context, HyperDuskKeys.PKG_SETTINGS));
        env.put("pkgHeyMelody", queryPkgVersion(context, HyperDuskKeys.PKG_HEYTAP_HEADSET));
        root.put("environment", env);

        // 2. 已配对蓝牙设备特征快照（全量 OUI 脱敏）
        JSONArray devicesJson = new JSONArray();
        for (BluetoothDevice dev : allBonded) {
            devicesJson.put(inspectBluetoothDevice(dev));
        }
        root.put("bondedDevices", devicesJson);

        // 3. com.xiaomi.bluetooth 宿主进程内实时会话与报文缓冲快照
        Bundle sessionBundle = queryBluetoothSessionBundle(context);
        JSONObject hostSessionJson = new JSONObject();
        List<String> packetLogs = new ArrayList<>();
        boolean hasActiveHostSession = false;
        if (sessionBundle != null) {
            hostSessionJson.put("providerReachable", true);
            hostSessionJson.put("hookFeatureEnabled", sessionBundle.getBoolean("featureEnabled", false));
            hostSessionJson.put("catalogModelCount", resolveHostCatalogModelCount(sessionBundle));
            JSONArray parsedSessions = extractActiveSessions(sessionBundle);
            hostSessionJson.put("activeSessions", parsedSessions);
            hasActiveHostSession = parsedSessions.length() > 0;
            appendHostPacketLogs(sessionBundle, packetLogs);
        } else {
            hostSessionJson.put("providerReachable", false);
        }
        root.put("xiaomiBluetoothHookSnapshot", hostSessionJson);

        // 4. 若宿主尚未持有活跃会话且目标耳机当前已连接，执行一次安全的只读欢律握手探测
        JSONObject probeJson = null;
        if (probeTarget != null && isDeviceConnected(probeTarget) && !hasActiveHostSession) {
            probeJson = performReadOnlyHeyMelodyProbe(probeTarget, packetLogs);
            root.put("readOnlyHandshakeProbe", probeJson);
        }

        // 5. 采集脱敏 Logcat（优先 Root 全系统过滤，无 Root 则降级为本进程日志）
        String filteredLogcat = collectFilteredLogcat();

        // 6. 生成人类可读中文摘要
        String summaryText = buildHumanSummary(
            env,
            allBonded,
            probeTarget,
            hostSessionJson,
            probeJson,
            packetLogs.size()
        );

        // 7. 写入 shared_logs 目录打包为 ZIP
        File outDir = new File(context.getCacheDir(), "shared_logs");
        if (!outDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            outDir.mkdirs();
        }
        File zipFile = new File(outDir, "hyperdusk-oppo-headset-diag-" + timestamp + ".zip");
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zipFile))) {
            writeZipEntry(zos, "summary.txt", summaryText);
            writeZipEntry(zos, "report.json", root.toString(2));

            StringBuilder logBuilder = new StringBuilder();
            logBuilder.append("==== HeyMelody Packet Ring Buffer (").append(packetLogs.size()).append(" entries) ====\n");
            for (String pkt : packetLogs) {
                logBuilder.append(pkt).append('\n');
            }
            logBuilder.append("\n==== Filtered System Logcat ====\n");
            logBuilder.append(filteredLogcat);
            writeZipEntry(zos, "packets_and_logcat.log", logBuilder.toString());
        }

        return new ExportArtifact(zipFile, summaryText);
    }

    /**
     * 只读无副作用的欢律 RFCOMM 握手探测：
     * 仅发送查询指令（0x0100 协议版本 / 0x0101 能力掩码 / 0x0102 VID / 0x0103 PID / 0x0104 固件版本 / 0x0106 配色 / 0x0302 电量 / 0x0304 降噪），
     * 绝不发送任何 0x04xx 修改类指令，探测结束后立即关闭 Socket。
     */
    @SuppressLint("MissingPermission")
    private static JSONObject performReadOnlyHeyMelodyProbe(
        @NonNull BluetoothDevice device,
        @NonNull List<String> packetLogsOut
    ) {
        JSONObject res = new JSONObject();
        String maskedAddr = maskMac(safeAddress(device));
        try {
            res.put("targetName", safeDeviceName(device));
            res.put("targetAddress", maskedAddr);
        } catch (Throwable ignored) {
        }

        UUID[] candidateUuids = collectProbeUuids(device);
        BluetoothSocket socket = null;
        UUID connectedUuid = null;
        String lastErr = "";

        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter != null) {
                try {
                    adapter.cancelDiscovery();
                } catch (Throwable ignored) {
                }
            }
            for (UUID uuid : candidateUuids) {
                try {
                    BluetoothSocket candidate = device.createRfcommSocketToServiceRecord(uuid);
                    candidate.connect();
                    socket = candidate;
                    connectedUuid = uuid;
                    break;
                } catch (Throwable e1) {
                    try {
                        BluetoothSocket insecure = device.createInsecureRfcommSocketToServiceRecord(uuid);
                        insecure.connect();
                        socket = insecure;
                        connectedUuid = uuid;
                        break;
                    } catch (Throwable e2) {
                        lastErr = uuid + ": " + e2.getClass().getSimpleName() + "(" + e2.getMessage() + ")";
                    }
                }
            }

            if (socket == null) {
                res.put("connected", false);
                res.put("error", sanitizeText(lastErr));
                return res;
            }

            res.put("connected", true);
            res.put("connectedUuid", connectedUuid.toString());

            OutputStream out = socket.getOutputStream();
            InputStream in = socket.getInputStream();

            int[][] readOnlyQueries = new int[][]{
                {0x0200, 1},                 // 注册状态推送通知
                {0x0100, 2},                 // 协议版本
                {0x0101, 3, 0x00, 0x02},     // 能力特征位
                {0x0102, 4, 0x9A, 0x07},     // 厂商 VID
                {0x0103, 5},                 // 机型 ProductID (核心适配字段)
                {0x0105, 6},                 // 固件版本
                {0x011D, 7},                 // 机身配色 ColorID (贴图索引字段)
                {0x0106, 8},                 // 实时三电量
                {0x010C, 9, 0x02, 0x01}      // 当前降噪状态
            };

            for (int[] q : readOnlyQueries) {
                byte[] payload = new byte[Math.max(0, q.length - 2)];
                for (int i = 2; i < q.length; i++) payload[i - 2] = (byte) (q[i] & 0xFF);
                byte[] frame = buildHeyMelodyQueryFrame(q[0], q[1], payload);
                out.write(frame);
                out.flush();
                packetLogsOut.add(String.format(
                    Locale.ROOT,
                    "[PROBE-TX] [%s] cmd=0x%04X seq=%d raw=%s",
                    maskedAddr, q[0], q[1], toHex(frame, 64)
                ));
            }

            // 非阻塞轮询读取 1200ms 内的握手应答帧
            long deadline = System.currentTimeMillis() + 1200L;
            ByteArrayOutputStream rxBuf = new ByteArrayOutputStream();
            byte[] tmp = new byte[512];
            while (System.currentTimeMillis() < deadline) {
                int avail = in.available();
                if (avail > 0) {
                    int n = in.read(tmp, 0, Math.min(tmp.length, avail));
                    if (n > 0) {
                        rxBuf.write(tmp, 0, n);
                        deadline = Math.min(deadline + 180L, System.currentTimeMillis() + 500L);
                    }
                } else {
                    Thread.sleep(50L);
                }
            }

            byte[] allRx = rxBuf.toByteArray();
            res.put("rawResponseBytes", allRx.length);
            res.put("rawResponseHex", toHex(allRx, 512));
            parseProbedResponses(allRx, maskedAddr, res, packetLogsOut);
        } catch (Throwable t) {
            try {
                res.put("probeException", sanitizeText(t.getClass().getSimpleName() + ": " + t.getMessage()));
            } catch (Throwable ignored) {
            }
        } finally {
            if (socket != null) {
                try {
                    socket.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return res;
    }

    private static byte[] buildHeyMelodyQueryFrame(int cmd, int seq, byte[] payload) {
        int innerLen = 5 + payload.length;
        int bodyLen = 2 + innerLen; // controlFSN(0x00) + reserved(0x00) + inner
        ByteArrayOutputStream bos = new ByteArrayOutputStream(innerLen + 5);
        bos.write(0xAA);
        int rem = bodyLen;
        while (rem > 0x7F) {
            bos.write((rem & 0x7F) | 0x80);
            rem >>>= 7;
        }
        bos.write(rem & 0x7F);
        bos.write(0x00);
        bos.write(0x00);
        bos.write(cmd & 0xFF);
        bos.write((cmd >>> 8) & 0xFF);
        bos.write(seq & 0xFF);
        bos.write(payload.length & 0xFF);
        bos.write((payload.length >>> 8) & 0xFF);
        bos.write(payload, 0, payload.length);
        return bos.toByteArray();
    }

    private static void parseProbedResponses(
        byte[] buf,
        String maskedAddr,
        JSONObject outJson,
        List<String> packetLogsOut
    ) {
        JSONArray framesArr = new JSONArray();
        int pos = 0;
        while (pos + 7 <= buf.length) {
            if ((buf[pos] & 0xFF) != 0xAA) {
                pos++;
                continue;
            }
            int b1 = buf[pos + 1] & 0xFF;
            int varBytes = 1;
            int bodyLen = b1 & 0x7F;
            if ((b1 & 0x80) != 0) {
                if (pos + 3 >= buf.length) break;
                varBytes = 2;
                bodyLen |= ((buf[pos + 2] & 0x7F) << 7);
            }
            int total = 1 + varBytes + bodyLen;
            if (bodyLen <= 5 || pos + total > buf.length) break;

            int dataStart = pos + 1 + varBytes + 1;
            int dataLen = bodyLen - 1;
            int innerOff = dataStart;
            int cmd;
            int seq;
            int payLen;
            int headerBytes;
            if (dataLen >= 6 && (buf[dataStart] & 0xFF) == 0) {
                int len7 = (buf[dataStart + 4] & 0xFF) | ((buf[dataStart + 5] & 0xFF) << 8);
                if (len7 == dataLen - 6) {
                    innerOff = dataStart + 1;
                    cmd = (buf[innerOff] & 0xFF) | ((buf[innerOff + 1] & 0xFF) << 8);
                    seq = buf[innerOff + 2] & 0xFF;
                    payLen = len7;
                    headerBytes = 5;
                } else {
                    cmd = (buf[innerOff] & 0xFF) | ((buf[innerOff + 1] & 0xFF) << 8);
                    seq = buf[innerOff + 2] & 0xFF;
                    payLen = Math.min((buf[innerOff + 3] & 0xFF) | ((buf[innerOff + 4] & 0xFF) << 8), dataLen - 5);
                    headerBytes = 5;
                }
            } else {
                cmd = (buf[innerOff] & 0xFF) | ((buf[innerOff + 1] & 0xFF) << 8);
                seq = buf[innerOff + 2] & 0xFF;
                payLen = Math.min((buf[innerOff + 3] & 0xFF) | ((buf[innerOff + 4] & 0xFF) << 8), dataLen - 5);
                headerBytes = 5;
            }
            byte[] payload = new byte[payLen];
            System.arraycopy(buf, innerOff + headerBytes, payload, 0, payLen);
            String payHex = toHex(payload, 128);

            packetLogsOut.add(String.format(
                Locale.ROOT,
                "[PROBE-RX] [%s] cmd=0x%04X seq=%d len=%d payload=%s",
                maskedAddr, cmd, seq, payLen, payHex
            ));

            try {
                JSONObject item = new JSONObject();
                item.put("cmd", String.format(Locale.ROOT, "0x%04X", cmd));
                item.put("seq", seq);
                item.put("payloadHex", payHex);
                framesArr.put(item);

                int baseCmd = cmd & 0x7FFF;
                if (baseCmd == 0x0103 && payload.length >= 3 && payload[0] == 0) {
                    byte[] pidRaw = new byte[payload.length - 1];
                    System.arraycopy(payload, 1, pidRaw, 0, pidRaw.length);
                    boolean ascii = true;
                    for (byte b : pidRaw) {
                        int c = b & 0xFF;
                        if (!((c >= '0' && c <= '9') || (c >= 'A' && c <= 'F') || (c >= 'a' && c <= 'f'))) {
                            ascii = false;
                            break;
                        }
                    }
                    String pid = ascii && pidRaw.length >= 4
                        ? new String(pidRaw, StandardCharsets.US_ASCII).trim().toUpperCase(Locale.ROOT)
                        : toHex(pidRaw, 16);
                    outJson.put("detectedProductId", pid);
                } else if (baseCmd == 0x0105 && payload.length > 1 && payload[0] == 0) {
                    StringBuilder fw = new StringBuilder();
                    for (int i = 1; i < payload.length; i++) {
                        int c = payload[i] & 0xFF;
                        if (c == 0) break;
                        if (c >= 0x20 && c <= 0x7E) fw.append((char) c);
                    }
                    outJson.put("detectedFirmware", fw.toString().trim());
                } else if (baseCmd == 0x011D && payload.length >= 2 && payload[0] == 0) {
                    outJson.put("detectedColorId", payload[1] & 0xFF);
                } else if (baseCmd == 0x0101 && payload.length > 1 && payload[0] == 0) {
                    byte[] cap = new byte[payload.length - 1];
                    System.arraycopy(payload, 1, cap, 0, cap.length);
                    outJson.put("detectedCapabilityHex", toHex(cap, 64));
                } else if (baseCmd == 0x0204 && payload.length >= 4 && (payload[0] & 0xFF) == 0x01) {
                    int cnt = payload[1] & 0xFF;
                    if (cnt >= 1 && cnt <= 8 && 2 + cnt * 2 <= payload.length) {
                        JSONObject batObj = new JSONObject();
                        for (int i = 0; i < cnt; i++) {
                            int t = payload[2 + i * 2] & 0xFF;
                            int v = payload[3 + i * 2] & 0xFF;
                            String label = t == 1 ? "left" : (t == 2 ? "right" : (t == 3 ? "box" : "part" + t));
                            batObj.put(label, v & 0x7F);
                        }
                        outJson.put("detectedBattery", batObj);
                    }
                }
            } catch (Throwable ignored) {
            }

            pos += total;
        }
        try {
            outJson.put("decodedFrames", framesArr);
        } catch (Throwable ignored) {
        }
    }

    @SuppressLint("MissingPermission")
    private static UUID[] collectProbeUuids(@NonNull BluetoothDevice device) {
        LinkedHashSet<UUID> set = new LinkedHashSet<>();
        set.add(UUID_HEYMELODY_PRIMARY);
        set.add(UUID_HEYMELODY_LEGACY);
        set.add(UUID_HEYMELODY_ALT);
        try {
            ParcelUuid[] uuids = device.getUuids();
            if (uuids != null) {
                for (ParcelUuid pu : uuids) {
                    if (pu != null && pu.getUuid() != null) {
                        String u = pu.getUuid().toString().toUpperCase(Locale.ROOT);
                        if (u.endsWith("00025B00A5A5") || u.startsWith("0000079A") || u.startsWith("DF21FE2C")) {
                            set.add(pu.getUuid());
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return set.toArray(new UUID[0]);
    }

    @SuppressLint("MissingPermission")
    private static JSONObject inspectBluetoothDevice(@NonNull BluetoothDevice device) {
        JSONObject obj = new JSONObject();
        try {
            obj.put("name", safeNameOnly(device));
            obj.put("alias", safeDeviceName(device));
            obj.put("maskedAddress", maskMac(safeAddress(device)));
            obj.put("connected", isDeviceConnected(device));
            obj.put("bondState", device.getBondState());
            obj.put("deviceType", device.getType());

            BluetoothClass btClass = device.getBluetoothClass();
            if (btClass != null) {
                obj.put("majorDeviceClass", String.format(Locale.ROOT, "0x%04X", btClass.getMajorDeviceClass()));
                obj.put("deviceClass", String.format(Locale.ROOT, "0x%04X", btClass.getDeviceClass()));
            }

            JSONArray uuidArr = new JSONArray();
            boolean hasHeyMelodyUuid = false;
            ParcelUuid[] uuids = device.getUuids();
            if (uuids != null) {
                for (ParcelUuid pu : uuids) {
                    if (pu == null || pu.getUuid() == null) continue;
                    String s = pu.getUuid().toString().toUpperCase(Locale.ROOT);
                    uuidArr.put(s);
                    if (s.equalsIgnoreCase(UUID_HEYMELODY_PRIMARY.toString())
                        || s.equalsIgnoreCase(UUID_HEYMELODY_LEGACY.toString())
                        || s.equalsIgnoreCase(UUID_HEYMELODY_ALT.toString())) {
                        hasHeyMelodyUuid = true;
                    }
                }
            }
            obj.put("sdpUuids", uuidArr);
            obj.put("hasHeyMelodySdpUuid", hasHeyMelodyUuid);
        } catch (Throwable ignored) {
        }
        return obj;
    }

    @SuppressLint("MissingPermission")
    private static String buildHumanSummary(
        @NonNull JSONObject env,
        @NonNull List<BluetoothDevice> allBonded,
        @Nullable BluetoothDevice probeTarget,
        @NonNull JSONObject hostSessionJson,
        @Nullable JSONObject probeJson,
        int packetCount
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append("【HyperDusk · OPPO 耳机适配诊断摘要】\n");
        sb.append("版本：").append(env.optString("hyperduskVersion"))
            .append(" | 机型：").append(env.optString("deviceModel"))
            .append(" (").append(env.optString("deviceCode")).append(")\n");
        sb.append("系统：Android ").append(env.optInt("sdkInt"))
            .append(" / ").append(env.optString("osIncremental")).append('\n');
        sb.append("开关：总开关=").append(env.optBoolean("oppoFeatureEnabled") ? "开启" : "关闭")
            .append(" | 贴图=").append(env.optBoolean("oppoArtworkEnabled") ? "开启" : "关闭")
            .append(" | 超级岛=").append(env.optBoolean("oppoIslandEnabled") ? "开启" : "关闭")
            .append(" | 快连弹窗=").append(env.optBoolean("oppoPopupEnabled") ? "开启" : "关闭").append('\n');
        sb.append("欢律 App：").append(env.optString("pkgHeyMelody", "未安装")).append('\n');
        sb.append("小米蓝牙宿主连通：")
            .append(hostSessionJson.optBoolean("providerReachable") ? "正常（已注入）" : "未响应（请检查 com.xiaomi.bluetooth 作用域并重启作用域）")
            .append('\n');

        JSONArray activeSessions = hostSessionJson.optJSONArray("activeSessions");
        if (activeSessions != null && activeSessions.length() > 0) {
            sb.append("\n【活跃协议栈会话】\n");
            for (int i = 0; i < activeSessions.length(); i++) {
                JSONObject s = activeSessions.optJSONObject(i);
                if (s == null) continue;
                sb.append("• ").append(s.optString("modelName"))
                    .append(" | PID=").append(s.optString("productId"))
                    .append(" | Color=").append(s.optInt("colorId"))
                    .append(" | FW=").append(s.optString("firmware"))
                    .append(" | MAC=").append(s.optString("maskedAddress", s.optString("address"))).append('\n');
                sb.append("  电量：L=").append(s.optInt("leftBattery"))
                    .append("% R=").append(s.optInt("rightBattery"))
                    .append("% Box=").append(s.optInt("boxBattery"))
                    .append("% | ANC=").append(s.optInt("miuiAncMode")).append('\n');
            }
        } else if (probeJson != null) {
            sb.append("\n【只读握手探测结果】\n");
            sb.append("• 目标：").append(probeJson.optString("targetName"))
                .append(" (").append(probeJson.optString("targetAddress")).append(")\n");
            if (probeJson.optBoolean("connected")) {
                sb.append("• 通道 UUID：").append(probeJson.optString("connectedUuid")).append('\n');
                sb.append("• 识别 ProductID：").append(probeJson.optString("detectedProductId", "未返回")).append('\n');
                sb.append("• 配色 ColorID：").append(probeJson.optInt("detectedColorId", -1)).append('\n');
                sb.append("• 固件版本：").append(probeJson.optString("detectedFirmware", "未返回")).append('\n');
                sb.append("• 能力特征 Hex：").append(probeJson.optString("detectedCapabilityHex", "未返回")).append('\n');
            } else {
                sb.append("• RFCOMM 未连通：").append(probeJson.optString("error", "无欢律通道或已被占用")).append('\n');
            }
        } else if (probeTarget != null) {
            sb.append("\n• 选中设备：").append(safeDeviceName(probeTarget))
                .append(" (").append(maskMac(safeAddress(probeTarget)))
                .append(") 当前未处于连接状态\n");
        }

        sb.append("\n已配对蓝牙设备数：").append(allBonded.size())
            .append(" | 捕获脱敏协议报文条数：").append(packetCount).append('\n');
        return sb.toString();
    }

    private static void showExportReadyDialog(@NonNull Activity activity, @NonNull ExportArtifact artifact) {
        new AlertDialog.Builder(activity)
            .setTitle("耳机适配信息与日志已就绪")
            .setMessage(artifact.summaryText())
            .setPositiveButton("分享 / 导出 ZIP", (dialog, which) -> shareZipFile(activity, artifact.zipFile()))
            .setNeutralButton("复制摘要", (dialog, which) -> {
                ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("HyperDusk Headset Diag", artifact.summaryText()));
                    Toast.makeText(activity, "诊断摘要已复制到剪贴板", Toast.LENGTH_SHORT).show();
                }
            })
            .setNegativeButton("关闭", null)
            .show();
    }

    private static void shareZipFile(@NonNull Activity activity, @NonNull File zipFile) {
        try {
            Uri uri = FileProvider.getUriForFile(
                activity,
                activity.getPackageName() + ".fileprovider",
                zipFile
            );
            Intent share = new Intent(Intent.ACTION_SEND);
            share.setType("application/zip");
            share.putExtra(Intent.EXTRA_STREAM, uri);
            share.putExtra(Intent.EXTRA_SUBJECT, zipFile.getName());
            share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(Intent.createChooser(share, "分享耳机适配诊断压缩包"));
        } catch (Throwable t) {
            Toast.makeText(activity, "调起分享失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    @SuppressLint("MissingPermission")
    private static List<BluetoothDevice> getSortedBondedDevices() {
        List<BluetoothDevice> list = new ArrayList<>();
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) return list;
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded != null) {
                list.addAll(bonded);
            }
            Collections.sort(list, (a, b) -> {
                boolean ca = isDeviceConnected(a);
                boolean cb = isDeviceConnected(b);
                if (ca != cb) return ca ? -1 : 1;
                return safeDeviceName(a).compareToIgnoreCase(safeDeviceName(b));
            });
        } catch (Throwable ignored) {
        }
        return list;
    }

    private static boolean isDeviceConnected(@Nullable BluetoothDevice device) {
        if (device == null) return false;
        try {
            Method m = BluetoothDevice.class.getMethod("isConnected");
            Object r = m.invoke(device);
            return r instanceof Boolean && (Boolean) r;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @SuppressLint("MissingPermission")
    private static String safeDeviceName(@Nullable BluetoothDevice device) {
        if (device == null) return "Unknown";
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                String alias = device.getAlias();
                if (alias != null && !alias.trim().isEmpty()) return alias.trim();
            }
            String name = device.getName();
            if (name != null && !name.trim().isEmpty()) return name.trim();
        } catch (Throwable ignored) {
        }
        return "Bluetooth Earbuds";
    }

    @SuppressLint("MissingPermission")
    private static String safeNameOnly(@Nullable BluetoothDevice device) {
        if (device == null) return "";
        try {
            String n = device.getName();
            return n == null ? "" : n.trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String safeAddress(@Nullable BluetoothDevice device) {
        if (device == null) return "";
        try {
            String a = device.getAddress();
            return a == null ? "" : a.toUpperCase(Locale.ROOT);
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static String maskMac(@Nullable String mac) {
        if (mac == null || mac.isEmpty()) return "**:**:**:**:**:**";
        String[] parts = mac.split(":");
        if (parts.length == 6) {
            return (parts[0] + ":" + parts[1] + ":" + parts[2] + ":**:**:**").toUpperCase(Locale.ROOT);
        }
        return sanitizeText(mac);
    }

    private static String sanitizeText(@Nullable String text) {
        if (text == null || text.isEmpty()) return "";
        return MAC_MASK_PATTERN.matcher(text).replaceAll("$1:**:**:**");
    }

    private static String queryPkgVersion(@NonNull Context context, @NonNull String pkg) {
        try {
            PackageInfo pi = context.getPackageManager().getPackageInfo(pkg, 0);
            long code = pi.getLongVersionCode();
            return (pi.versionName != null ? pi.versionName : "?") + " (" + code + ")";
        } catch (PackageManager.NameNotFoundException e) {
            return "not_installed";
        } catch (Throwable t) {
            return "unknown";
        }
    }

    private static String collectFilteredLogcat() {
        String cmd = RootShell.hasRootAccess()
            ? "su -c \"logcat -d -t 800\""
            : "logcat -d -t 400";
        Process process = null;
        StringBuilder out = new StringBuilder();
        try {
            process = RootShell.hasRootAccess()
                ? new ProcessBuilder("su", "-c", "logcat -d -t 800").redirectErrorStream(true).start()
                : new ProcessBuilder("logcat", "-d", "-t", "400").redirectErrorStream(true).start();
            try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.contains("HyperDusk")
                        || line.contains("HeyMelody")
                        || line.contains("MiuiHeadset")
                        || line.contains("BluetoothHeadsetService")
                        || line.contains("MiuiBluetoothNotification")
                        || line.contains("AncBatteryController")) {
                        out.append(sanitizeText(line)).append('\n');
                    }
                }
            }
            process.waitFor(4, TimeUnit.SECONDS);
        } catch (Throwable t) {
            out.append("logcat unavailable (").append(cmd).append("): ").append(t.getMessage()).append('\n');
        } finally {
            if (process != null) process.destroy();
        }
        return out.toString();
    }

    private static JSONArray safeParseJsonArray(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) return new JSONArray();
        try {
            return new JSONArray(raw);
        } catch (Throwable ignored) {
            return new JSONArray();
        }
    }

    private static void writeZipEntry(
        @NonNull ZipOutputStream zos,
        @NonNull String entryName,
        @NonNull String content
    ) throws Exception {
        ZipEntry entry = new ZipEntry(entryName);
        zos.putNextEntry(entry);
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        zos.write(bytes);
        zos.closeEntry();
    }

    private static String toHex(@NonNull byte[] bytes, int maxBytes) {
        int limit = Math.min(bytes.length, maxBytes);
        StringBuilder sb = new StringBuilder(limit * 2 + 4);
        for (int i = 0; i < limit; i++) {
            sb.append(String.format(Locale.ROOT, "%02X", bytes[i] & 0xFF));
        }
        if (bytes.length > limit) sb.append("...");
        return sb.toString();
    }
}
