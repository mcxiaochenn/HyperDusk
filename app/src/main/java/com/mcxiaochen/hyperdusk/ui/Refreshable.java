/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.ui;

/** 框架状态变化时由宿主 Activity 触发的刷新入口。 */
public interface Refreshable {
    void refreshStatus();
}
