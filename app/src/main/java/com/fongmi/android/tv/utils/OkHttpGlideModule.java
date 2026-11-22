package com.fongmi.android.tv.utils;

import android.content.Context;

import androidx.annotation.NonNull;

import com.bumptech.glide.Glide;
import com.bumptech.glide.GlideBuilder;
import com.bumptech.glide.Registry;
import com.bumptech.glide.annotation.GlideModule;
import com.bumptech.glide.integration.okhttp3.OkHttpUrlLoader;
import com.bumptech.glide.load.DecodeFormat;
import com.bumptech.glide.load.engine.cache.LruResourceCache;
import com.bumptech.glide.load.engine.cache.MemorySizeCalculator;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.module.AppGlideModule;
import com.bumptech.glide.request.RequestOptions;
import com.github.catvod.net.OkHttp;

import java.io.InputStream;

import okhttp3.OkHttpClient;
import okhttp3.Request;

@GlideModule
public class OkHttpGlideModule extends AppGlideModule {

    @Override
    public void applyOptions(@NonNull Context context, @NonNull GlideBuilder builder) {
        MemorySizeCalculator calculator = new MemorySizeCalculator.Builder(context).setMemoryCacheScreens(2).build();
        builder.setMemoryCache(new LruResourceCache(calculator.getMemoryCacheSize()));
        builder.setDefaultRequestOptions(new RequestOptions().format(DecodeFormat.PREFER_RGB_565));
    }

    @Override
    public void registerComponents(@NonNull Context context, @NonNull Glide glide, @NonNull Registry registry) {
        registry.replace(GlideUrl.class, InputStream.class, new OkHttpUrlLoader.Factory(OkHttp.callFactory(OkHttpGlideModule::imageClient)));
    }

    static OkHttpClient imageClient(OkHttpClient client) {
        return client.newBuilder()
                .addInterceptor(chain -> {
                    Request original = chain.request();
                    return chain.proceed(original.newBuilder().tag(Request.class, original).build());
                })
                .addNetworkInterceptor(chain -> {
                    Request request = chain.request();
                    Request original = request.tag(Request.class);
                    if (original == null || UrlUtil.sameOrigin(original.url(), request.url())) return chain.proceed(request);
                    Request.Builder redirected = request.newBuilder();
                    for (String name : original.headers().names()) {
                        if (original.headers().values(name).equals(request.headers().values(name))) {
                            redirected.removeHeader(name);
                        }
                    }
                    return chain.proceed(redirected.build());
                })
                .build();
    }
}
