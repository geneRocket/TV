package com.fongmi.android.tv.bean;

import android.net.Uri;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;

import com.fongmi.android.tv.player.exo.ExoUtil;
import com.github.catvod.utils.Path;
import com.github.catvod.utils.Trans;
import com.google.gson.annotations.SerializedName;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class Sub {

    @SerializedName("url")
    private String url;
    @SerializedName("name")
    private String name;
    @SerializedName("lang")
    private String lang;
    @SerializedName("format")
    private String format;
    @SerializedName("flag")
    private int flag;

    public static Sub from(String path) {
        if (isEmpty(path)) return new Sub();
        if (path.startsWith("http")) {
            return http(path);
        } else {
            return file(Path.local(path));
        }
    }

    private static Sub http(String url) {
        Uri uri = Uri.parse(url);
        Sub sub = new Sub();
        sub.url = url;
        sub.name = uri.getLastPathSegment();
        sub.flag = C.SELECTION_FLAG_FORCED;
        sub.format = ExoUtil.getMimeType(uri.getLastPathSegment());
        return sub;
    }

    private static Sub file(File file) {
        Sub sub = new Sub();
        sub.name = file.getName();
        sub.url = file.getAbsolutePath();
        sub.flag = C.SELECTION_FLAG_FORCED;
        sub.format = ExoUtil.getMimeType(file.getName());
        return sub;
    }

    public String getUrl() {
        return isEmpty(url) ? "" : url.trim();
    }

    public String getName() {
        return isEmpty(name) ? "" : name;
    }

    public String getLang() {
        return isEmpty(lang) ? "" : lang;
    }

    public String getFormat() {
        return isEmpty(format) ? "" : format;
    }

    public int getFlag() {
        return flag == 0 ? C.SELECTION_FLAG_DEFAULT : flag;
    }

    public static List<Sub> withSelected(List<Sub> values, Sub selected) {
        List<Sub> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (selected != null && !selected.getUrl().isEmpty()) {
            seen.add(selected.getUrl());
            result.add(selected);
        }
        if (values != null) {
            for (Sub value : values) {
                if (value == null || value.getUrl().isEmpty() || !seen.add(value.getUrl())) continue;
                result.add(value);
            }
        }
        return result;
    }

    public void trans() {
        if (Trans.pass()) return;
        this.name = Trans.s2t(name);
    }

    public MediaItem.SubtitleConfiguration getConfig() {
        Uri uri = Uri.parse(getUrl());
        String fileName = uri.getLastPathSegment();
        String mimeType = getFormat().trim();
        if (mimeType.isEmpty()) {
            mimeType = ExoUtil.getMimeType(isEmpty(fileName) ? getName() : fileName);
        } else if (mimeType.indexOf('/') < 0) {
            // TVBox providers may supply an extension instead of a MIME type.
            mimeType = ExoUtil.getMimeType("." + mimeType);
        }
        String label = getName().trim();
        if (label.isEmpty()) label = !getLang().isEmpty() ? getLang() : fileName;
        return new MediaItem.SubtitleConfiguration.Builder(uri).setLabel(label).setMimeType(mimeType)
                .setSelectionFlags(getFlag()).setLanguage(getLang()).build();
    }

    @Override
    public boolean equals(@Nullable Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof Sub)) return false;
        Sub it = (Sub) obj;
        return getUrl().equals(it.getUrl());
    }

    private static boolean isEmpty(CharSequence value) {
        return value == null || value.length() == 0;
    }
}
