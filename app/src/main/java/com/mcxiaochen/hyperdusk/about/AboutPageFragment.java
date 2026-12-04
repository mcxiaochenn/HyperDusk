package com.mcxiaochen.hyperdusk.about;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.mcxiaochen.hyperdusk.R;
import com.mcxiaochen.hyperdusk.ui.ChildStatusBridge;
import com.mcxiaochen.hyperdusk.ui.Refreshable;

import fan.appcompat.app.Fragment;

public class AboutPageFragment extends Fragment implements Refreshable {

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setThemeRes(R.style.AboutNavigatorContentTheme);
    }

    @Override
    public View onInflateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_about, container, false);
    }

    @Override
    public void onViewInflated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewInflated(view, savedInstanceState);
        getChildFragmentManager()
            .beginTransaction()
            .replace(R.id.prefs, new AboutSettingsFragment())
            .commit();
    }

    @Override
    public void refreshStatus() {
        refreshChildStatus();
    }

    public void refreshChildStatus() {
        ChildStatusBridge.refresh(this);
    }
}
