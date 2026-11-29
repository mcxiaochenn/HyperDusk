/*
 * This file is part of HyperDusk.
 * Copyright (C) 2026 HyperDusk Contributors
 *
 * Licensed under the GNU Affero General Public License v3.0.
 */
package com.mcxiaochen.hyperdusk.utils;

import java.time.LocalDate;

/** 节日/愚人节主题开关（HyperDusk 只保留最简实现，不再引入农历依赖）。 */
public final class PersistConfig {

    private static final LocalDate TODAY = LocalDate.now();

    public static final boolean isNeedGrayView = false;
    public static final boolean isLunarNewYearThemeView = false;
    public static final boolean isAprilFoolsThemeView =
        TODAY.getMonthValue() == 4 && TODAY.getDayOfMonth() == 1;

    private PersistConfig() {
    }
}
