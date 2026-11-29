/*
 * This file is part of HyperCeiler.

 * HyperCeiler is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License.

 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.

 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.

 * Copyright (C) 2023-2026 HyperCeiler Contributions
 */
package com.mcxiaochen.hyperdusk.dashboard;

import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;

import com.mcxiaochen.hyperdusk.dashboard.base.SettingsBaseActivity;

import fan.preference.PreferenceFragment;

public abstract class SettingsActivity extends SettingsBaseActivity
    implements PreferenceFragment.OnPreferenceStartFragmentCallback {

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        initCreate();
    }

    public void initCreate() {}

    @Override
    public boolean onPreferenceStartFragment(@NonNull PreferenceFragmentCompat caller, @NonNull Preference pref) {
        boolean isAddPreferenceKey = false;

        onStartSettingsForArguments(pref, isAddPreferenceKey);
        return true;
    }

    public void onStartSettingsForArguments(Preference preference, boolean isAddPreferenceKey) {
        onStartSubSettingsForArguments(this, preference, isAddPreferenceKey);
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
    }
}
