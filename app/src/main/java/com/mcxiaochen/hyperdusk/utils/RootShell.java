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
import java.io.InputStreamReader;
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

    private static boolean hasRootAccess() {
        String output = execSu("id");
        return output != null && output.contains("uid=0");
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
