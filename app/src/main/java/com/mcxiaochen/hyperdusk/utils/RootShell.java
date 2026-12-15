/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.utils;

import android.util.Log;

import com.mcxiaochen.hyperdusk.config.HyperDuskKeys;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 通过 Root Shell（su）重启目标作用域进程。
 *
 * 仅允许重启 {@link HyperDuskKeys#MODULE_SCOPES} 白名单内的作用域：
 * 普通应用使用 {@code am force-stop}，失败兜底 {@code killall}；
 * {@code system} 使用 {@code setprop ctl.restart zygote} 软重启。
 */
public final class RootShell {

    private static final long COMMAND_TIMEOUT_SECONDS = 8L;
    private static final long INSTALL_TIMEOUT_SECONDS = 60L;

    private RootShell() {
    }

    public static final class Result {
        public final boolean ok;
        public final boolean noRoot;
        public final List<String> succeeded;
        public final List<String> failed;
        public final String message;

        Result(boolean ok, boolean noRoot, List<String> succeeded, List<String> failed, String message) {
            this.ok = ok;
            this.noRoot = noRoot;
            this.succeeded = Collections.unmodifiableList(succeeded);
            this.failed = Collections.unmodifiableList(failed);
            this.message = message;
        }
    }

    public static Result restartScopes(List<String> requestedScopes) {
        LinkedHashSet<String> valid = new LinkedHashSet<>();
        if (requestedScopes != null) {
            for (String scope : requestedScopes) {
                String value = scope == null ? "" : scope.trim();
                if (HyperDuskKeys.MODULE_SCOPES.contains(value)) valid.add(value);
            }
        }
        if (valid.isEmpty()) {
            return new Result(false, false, new ArrayList<>(), new ArrayList<>(), "未选择可重启的有效作用域。");
        }

        List<String> scopes = new ArrayList<>(valid);
        if (!hasRootAccess()) {
            return new Result(false, true, new ArrayList<>(), scopes, "未获取到 Root 权限，请在框架管理器中手动重启作用域。");
        }

        List<String> appScopes = new ArrayList<>();
        for (String scope : scopes) {
            if (!HyperDuskKeys.PKG_SYSTEM.equals(scope)) appScopes.add(scope);
        }
        boolean restartSystem = scopes.contains(HyperDuskKeys.PKG_SYSTEM);

        List<String> succeeded = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        for (String pkg : appScopes) {
            if (restartPackage(pkg)) succeeded.add(pkg);
            else failed.add(pkg);
        }
        if (restartSystem) {
            if (runSu("setprop ctl.restart zygote")) succeeded.add(HyperDuskKeys.PKG_SYSTEM);
            else failed.add(HyperDuskKeys.PKG_SYSTEM);
        }

        boolean ok = failed.isEmpty();
        String message;
        if (ok && succeeded.size() == 1) {
            message = "已重启 " + succeeded.get(0);
        } else if (ok) {
            message = "已重启 " + succeeded.size() + " 个作用域";
        } else if (succeeded.isEmpty()) {
            message = "重启作用域失败：" + String.join("、", failed);
        } else {
            message = "部分重启成功（失败：" + String.join("、", failed) + "）";
        }
        return new Result(ok, false, succeeded, failed, message);
    }

    private static boolean restartPackage(String packageName) {
        if (!isSafePackageToken(packageName)) return false;
        // com.android.systemui 属于 persistent 系统进程，am force-stop 会静默返回 0 而不杀进程
        if (HyperDuskKeys.PKG_SYSTEMUI.equals(packageName)) {
            if (runSu("killall " + packageName)) return true;
            return runSu("pkill -9 -x " + packageName);
        }
        if (runSu("am force-stop " + packageName)) return true;
        return runSu("killall " + packageName);
    }

    private static boolean isSafePackageToken(String value) {
        if (value == null || value.isEmpty()) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!(Character.isLetterOrDigit(c) || c == '.' || c == '_' || c == ':')) return false;
        }
        return true;
    }

    public static boolean hasRootAccess() {
        String output = execSu("id");
        return output != null && output.contains("uid=0");
    }

    /**
     * 通过 Root 权限流式执行 {@code pm install -r -d -S <size>} 静默安装 APK。
     * 若未授权或安装失败，调用方应自动降级到系统包安装器。
     */
    public static Result installApk(File apkFile) {
        if (apkFile == null || !apkFile.isFile() || apkFile.length() <= 0L) {
            return new Result(false, false, Collections.emptyList(), Collections.emptyList(), "安装包文件无效");
        }
        if (!hasRootAccess()) {
            return new Result(false, true, Collections.emptyList(), Collections.emptyList(), "未获取到 Root 权限");
        }
        long length = apkFile.length();
        Process process = null;
        try {
            process = new ProcessBuilder("su", "-c", "pm install -r -d -S " + length)
                .redirectErrorStream(true)
                .start();
            final Process startedProcess = process;
            final StringBuilder sb = new StringBuilder();
            Thread outputReader = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(startedProcess.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (sb.length() > 0) sb.append('\n');
                        sb.append(line);
                    }
                } catch (Throwable ignored) {
                }
            }, "hyperdusk-su-install-read");
            outputReader.setDaemon(true);
            outputReader.start();

            try (FileInputStream in = new FileInputStream(apkFile);
                 OutputStream out = process.getOutputStream()) {
                byte[] buffer = new byte[16 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
                out.flush();
            }
            if (!process.waitFor(INSTALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return new Result(false, false, Collections.emptyList(), Collections.emptyList(), "静默安装超时");
            }
            outputReader.join(1000L);
            String output = sb.toString().trim();
            boolean success = process.exitValue() == 0 && output.contains("Success");
            return new Result(
                success,
                false,
                Collections.emptyList(),
                Collections.emptyList(),
                success ? "静默安装完成" : (output.isEmpty() ? "pm install exit=" + process.exitValue() : output)
            );
        } catch (Throwable t) {
            Log.w(HyperDuskKeys.TAG, "su installApk failed", t);
            return new Result(false, false, Collections.emptyList(), Collections.emptyList(),
                t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
        } finally {
            if (process != null) process.destroy();
        }
    }

    private static boolean runSu(String command) {
        return execSu(command) != null;
    }

    private static String execSu(String command) {
        Process process = null;
        try {
            process = new ProcessBuilder("su", "-c", command).redirectErrorStream(true).start();
            if (!process.waitFor(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                Log.w(HyperDuskKeys.TAG, "su command timed out: " + command);
                return null;
            }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) sb.append(line).append('\n');
            }
            return process.exitValue() == 0 ? sb.toString() : null;
        } catch (Throwable t) {
            Log.w(HyperDuskKeys.TAG, "su command failed: " + command, t);
            return null;
        } finally {
            if (process != null) process.destroy();
        }
    }
}
