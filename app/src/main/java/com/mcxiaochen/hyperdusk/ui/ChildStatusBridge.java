/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.ui;

import androidx.fragment.app.Fragment;

import java.util.List;

/** 让宿主 Activity 能遍历页面内的策略化子 Fragment 并刷新状态。 */
public final class ChildStatusBridge {

    private ChildStatusBridge() {
    }

    public static void refresh(Fragment host) {
        if (host == null || !host.isAdded()) return;
        List<Fragment> children = host.getChildFragmentManager().getFragments();
        for (Fragment child : children) {
            if (child instanceof Refreshable) ((Refreshable) child).refreshStatus();
        }
    }
}
