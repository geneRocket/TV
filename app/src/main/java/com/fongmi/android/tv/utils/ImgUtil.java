package com.fongmi.android.tv.utils;

import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.view.View;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.LazyHeaders;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.RequestOptions;
import com.bumptech.glide.request.target.CustomTarget;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.signature.ObjectKey;
import com.fongmi.android.tv.App;
import com.fongmi.android.tv.BuildConfig;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.Setting;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Site;

import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jahirfiquitiva.libs.textdrawable.TextDrawable;
import okhttp3.Headers;

public class ImgUtil {

    private static final boolean IS_TV = "leanback".equals(BuildConfig.FLAVOR_mode);
    private static final String TAG_HEADERS = "@Headers=";
    private static final String TAG_COOKIE = "@Cookie=";
    private static final String TAG_REFERER = "@Referer=";
    private static final String TAG_USER_AGENT = "@User-Agent=";
    private static final Pattern COMMA_IMAGE_SEPARATOR = Pattern.compile(",\\s*(?=https?://)");

    private static ObjectKey getSignature(String url) {
        return new ObjectKey(url + "_" + Setting.getQuality());
    }

    public static void load(String url, CustomTarget<Bitmap> target) {
        if (!TextUtils.isEmpty(url)) Glide.with(App.get()).asBitmap().load(getUrl(url)).dontAnimate().signature(getSignature(url)).into(target);
    }

    public static void loadThumbnail(String url, CustomTarget<Bitmap> target) {
        if (!TextUtils.isEmpty(url)) Glide.with(App.get()).asBitmap().load(getUrl(url)).dontAnimate().signature(getSignature(url)).apply(thumbnailOptions()).into(target);
    }

    static RequestOptions thumbnailOptions() {
        return new RequestOptions().override(512, 512).fitCenter();
    }

    public static void load(String url, int error, CustomTarget<Drawable> target) {
        if (TextUtils.isEmpty(url)) target.onLoadFailed(ResUtil.getDrawable(error));
        else Glide.with(App.get()).asDrawable().load(getUrl(url)).error(error).dontAnimate().signature(getSignature(url)).into(target);
    }

    public static void rect(String text, String url, ImageView view) {
        load(text, url, view, ImageView.ScaleType.CENTER, true);
    }

    public static void rect(String text, String url, Site site, ImageView view) {
        load(text, url, site, view, ImageView.ScaleType.CENTER, true);
    }

    public static void oval(String text, String url, ImageView view) {
        load(text, url, view, ImageView.ScaleType.CENTER, false);
    }

    public static void oval(String text, String url, Site site, ImageView view) {
        load(text, url, site, view, ImageView.ScaleType.CENTER, false);
    }

    public static void load(String text, String url, ImageView view, ImageView.ScaleType scaleType, boolean rect) {
        load(text, url, null, view, scaleType, rect);
    }

    public static void load(String text, String url, Site site, ImageView view, ImageView.ScaleType scaleType, boolean rect) {
        load(text, url, site, view, scaleType, rect, null);
    }

    public static void historyPoster(String url, Site site, ImageView view, Consumer<Boolean> result) {
        clear(view); // Glide may otherwise reuse a previous binding's listener for an identical URL.
        load("", url, site, view, ImageView.ScaleType.CENTER, true, result);
    }

    private static void load(String text, String url, Site site, ImageView view, ImageView.ScaleType scaleType, boolean rect, Consumer<Boolean> result) {
        view.setScaleType(scaleType);
        if (!TextUtils.isEmpty(url)) {
            Glide.with(view).asBitmap().load(getUrl(url, site)).placeholder(R.drawable.ic_img_loading)
                    .diskCacheStrategy(result == null ? DiskCacheStrategy.AUTOMATIC : DiskCacheStrategy.ALL)
                    .dontAnimate().sizeMultiplier(Setting.getThumbnail()).signature(getSignature(url))
                    .listener(getListener(view, scaleType, result)).into(view);
        } else {
            Glide.with(view).clear(view);
            if (text.length() > 0) view.setImageDrawable(getTextDrawable(text.substring(0, 1), rect));
            else view.setImageResource(R.drawable.ic_img_error);
        }
    }

    public static void loadVod(String text, String url, ImageView view) {
        view.setScaleType(ImageView.ScaleType.CENTER);
        if (!TextUtils.isEmpty(url)) Glide.with(view).asBitmap().load(getUrl(url)).placeholder(R.drawable.ic_img_loading).dontAnimate().sizeMultiplier(Setting.getThumbnail()).signature(getSignature(url)).listener(getListener(view)).into(view);
        else {
            Glide.with(view).clear(view);
            if (text.length() > 0) view.setImageDrawable(getTextDrawable(text.substring(0, 1), true));
            else view.setImageResource(R.drawable.ic_img_error);
        }
    }

    public static void loadLive(String url, ImageView view) {
        int fallback = IS_TV ? R.drawable.ic_img_error : R.drawable.ic_img_empty;
        view.setVisibility(TextUtils.isEmpty(url) ? View.GONE : View.VISIBLE);
        if (TextUtils.isEmpty(url)) {
            Glide.with(view).clear(view);
            view.setImageResource(fallback);
        }
        else Glide.with(view).asBitmap().load(getUrl(url)).error(fallback).dontAnimate().signature(getSignature(url)).into(view);
    }

    public static void clear(ImageView view) {
        clear(view, ImageView.ScaleType.CENTER);
    }

    public static void clear(ImageView view, ImageView.ScaleType scaleType) {
        Glide.with(view).clear(view);
        view.setImageDrawable(null);
        view.setScaleType(scaleType);
    }

    private static Drawable getTextDrawable(String text, boolean rect) {
        int fill = IS_TV ? ResUtil.getColor(R.color.media_accent_dark) : ColorGenerator.get500(text);
        int border = IS_TV ? ResUtil.getColor(R.color.media_outline) : ColorGenerator.get700(text);
        TextDrawable.Builder builder = new TextDrawable.Builder().withBorder(ResUtil.dp2px(2), border);
        if (rect) return builder.buildRoundRect(text, fill, ResUtil.dp2px(8));
        return builder.buildRound(text, fill);
    }

    public static Object getUrl(String url) {
        return getUrl(url, null);
    }

    public static Object getUrl(String url, Site site) {
        url = normalizeUrl(url, site);
        if (url.startsWith("data:")) return url;
        LazyHeaders.Builder builder = new LazyHeaders.Builder();
        okhttp3.HttpUrl image = okhttp3.HttpUrl.parse(stripParam(url));
        // Home and category items carry no site. Headers still only reach that site's own origin.
        Site owner = site != null ? site : VodConfig.get().getHome();
        okhttp3.HttpUrl api = okhttp3.HttpUrl.parse(owner.getApi());
        boolean sameOrigin = UrlUtil.sameOrigin(image, api);
        for (Map.Entry<String, String> entry : imageHeaders(url, sameOrigin ? owner.getHeaders() : null).entrySet()) {
            builder.setHeader(entry.getKey(), entry.getValue());
        }
        url = stripParam(url);
        return TextUtils.isEmpty(url) ? null : new GlideUrl(url, builder.build());
    }

    static Map<String, String> imageHeaders(String url, Headers siteHeaders) {
        Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        if (siteHeaders != null) {
            for (String name : siteHeaders.names()) headers.put(UrlUtil.fixHeader(name), siteHeaders.get(name));
        }
        headers.putAll(UrlUtil.getTagHeaders(url));
        return headers;
    }

    private static String normalizeUrl(String url, Site site) {
        url = firstPic(TextUtils.isEmpty(url) ? "" : url.trim().replace("&amp;", "&"));
        if ((url.startsWith("\"") && url.endsWith("\"")) || (url.startsWith("'") && url.endsWith("'"))) url = url.substring(1, url.length() - 1).trim();
        int index = findFirstTag(url);
        String suffix = index < 0 ? "" : url.substring(index);
        String link = index < 0 ? url : url.substring(0, index);
        if (link.startsWith("//")) link = "https:" + link;
        if (site != null && !TextUtils.isEmpty(site.getApi()) && UrlUtil.scheme(link).isEmpty() && !link.startsWith("data:")) link = UrlUtil.resolve(site.getApi(), link);
        return UrlUtil.convert(link + suffix);
    }

    static String firstPic(String url) {
        int tag = findFirstTag(url);
        int end = tag < 0 ? url.length() : tag;
        for (String separator : new String[]{"$$$", "&&", "\n", "\r", "\t"}) {
            int index = url.indexOf(separator);
            if (index > 0 && (!"&&".equals(separator) || index < end)) return url.substring(0, index).trim();
        }
        Matcher comma = COMMA_IMAGE_SEPARATOR.matcher(url);
        return comma.find() && comma.start() > 0 && comma.start() < end
                ? url.substring(0, comma.start()).trim() : url;
    }

    private static String stripParam(String url) {
        int index = findFirstTag(url);
        return index < 0 ? url : url.substring(0, index);
    }

    private static int findFirstTag(String url) {
        int index = -1;
        for (String tag : new String[]{TAG_HEADERS, TAG_COOKIE, TAG_REFERER, TAG_USER_AGENT}) {
            int found = url.indexOf(tag);
            if (found >= 0 && (index < 0 || found < index)) index = found;
        }
        return index;
    }

    private static RequestListener<Bitmap> getListener(ImageView view) {
        return getListener(view, ImageView.ScaleType.CENTER, null);
    }

    private static RequestListener<Bitmap> getListener(ImageView view, ImageView.ScaleType scaleType, Consumer<Boolean> result) {
        return new RequestListener<>() {
            @Override
            public boolean onLoadFailed(@Nullable GlideException e, Object model, @NonNull Target<Bitmap> target, boolean isFirstResource) {
                if (result != null) {
                    App.post(() -> result.accept(false));
                    return true;
                }
                view.setImageResource(R.drawable.ic_img_error);
                view.setScaleType(scaleType);
                return true;
            }

            @Override
            public boolean onResourceReady(@NonNull Bitmap resource, @NonNull Object model, Target<Bitmap> target, @NonNull DataSource dataSource, boolean isFirstResource) {
                if (result != null) App.post(() -> result.accept(true));
                view.setScaleType(ImageView.ScaleType.CENTER_CROP);
                return false;
            }
        };
    }
}
