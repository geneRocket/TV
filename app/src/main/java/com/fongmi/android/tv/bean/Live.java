package com.fongmi.android.tv.bean;

import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.Ignore;
import androidx.room.PrimaryKey;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.loader.BaseLoader;
import com.fongmi.android.tv.db.AppDatabase;
import com.fongmi.android.tv.gson.ExtAdapter;
import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.crawler.Spider;
import com.github.catvod.utils.Json;
import com.google.common.net.HttpHeaders;
import com.google.gson.JsonElement;
import com.google.gson.annotations.JsonAdapter;
import com.google.gson.annotations.SerializedName;
import com.google.gson.reflect.TypeToken;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Entity
public class Live implements Cloneable {

    /** Parsing owns the new list until the latest request has succeeded. */
    public synchronized Live playlistCopy(boolean refresh) {
        try {
            Live copy = (Live) super.clone();
            copy.groups = refresh ? new ArrayList<>() : new ArrayList<>(getGroups());
            copy.loadError = null;
            return copy;
        } catch (CloneNotSupportedException impossible) {
            throw new AssertionError(impossible);
        }
    }

    public synchronized void acceptPlaylist(Live parsed) {
        groups = parsed.groups;
        epg = parsed.epg;
    }

    @Ignore
    private transient String loadError;

    public String getLoadError() { return loadError; }

    public void setLoadError(String loadError) { this.loadError = loadError; }

    @NonNull
    @PrimaryKey
    @SerializedName("name")
    private String name;

    @Ignore
    @SerializedName("url")
    private String url;

    @Ignore
    @SerializedName("api")
    private String api;

    @Ignore
    @JsonAdapter(ExtAdapter.class)
    @SerializedName("ext")
    private String ext;

    @Ignore
    @SerializedName("jar")
    private String jar;

    @Ignore
    @SerializedName("click")
    private String click;

    @Ignore
    @SerializedName("logo")
    private String logo;

    @Ignore
    @SerializedName("epg")
    private String epg;

    @Ignore
    @SerializedName("ua")
    private String ua;

    @Ignore
    @SerializedName("origin")
    private String origin;

    @Ignore
    @SerializedName("referer")
    private String referer;

    @Ignore
    @SerializedName("type")
    private Integer type;

    @Ignore
    @SerializedName("timeZone")
    private String timeZone;

    @Ignore
    @SerializedName("keep")
    private String keep;

    @Ignore
    @SerializedName("timeout")
    private Integer timeout;

    @Ignore
    @SerializedName("header")
    private JsonElement header;

    @Ignore
    @SerializedName("catchup")
    private Catchup catchup;

    @Ignore
    @SerializedName("core")
    private Core core;

    @Ignore
    @SerializedName("groups")
    private List<Group> groups;

    @SerializedName("boot")
    private boolean boot;

    @SerializedName("pass")
    private boolean pass;

    @Ignore
    private boolean activated;

    @Ignore
    private transient volatile Map<String, String> headers;

    @Ignore
    private int width;

    public static Live objectFrom(JsonElement element) {
        return objectFrom(element, "");
    }

    public static Live objectFrom(JsonElement element, String spider) {
        try {
            Live live = App.gson().fromJson(element, Live.class);
            if (live.getJar().isEmpty()) live.setJar(spider);
            live.setApi(UrlUtil.convert(live.getApi()));
            live.setExt(live.getExt().startsWith("img+")
                    ? com.fongmi.android.tv.api.Decoder.getExt(live.getExt()) : UrlUtil.convert(live.getExt()));
            return live;
        } catch (Exception e) {
            return new Live();
        }
    }

    public static List<Live> arrayFrom(String str) {
        Type listType = new TypeToken<List<Live>>() {}.getType();
        List<Live> items = App.gson().fromJson(str, listType);
        return items == null ? Collections.emptyList() : items;
    }

    public static Live get(String name) {
        Live live = new Live();
        live.setName(name);
        return live;
    }

    public Live() {
    }

    public Live(@NonNull String name, String url) {
        this.name = name;
        this.url = url;
    }

    public String getName() {
        return TextUtils.isEmpty(name) ? "" : name;
    }

    public void setName(@NonNull String name) {
        this.name = name;
    }

    public String getUrl() {
        return TextUtils.isEmpty(url) ? "" : url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getApi() {
        return TextUtils.isEmpty(api) ? "" : api;
    }

    public void setApi(String api) {
        this.api = api;
    }

    public String getExt() {
        return TextUtils.isEmpty(ext) ? "" : ext;
    }

    public void setExt(String ext) {
        this.ext = ext == null ? "" : ext.trim();
    }

    public String getJar() {
        return TextUtils.isEmpty(jar) ? "" : jar;
    }

    public void setJar(String jar) {
        this.jar = jar;
    }

    public String getClick() {
        return TextUtils.isEmpty(click) ? "" : click;
    }

    public String getLogo() {
        return TextUtils.isEmpty(logo) ? "" : logo;
    }

    public String getEpg() {
        return TextUtils.isEmpty(epg) ? "" : epg;
    }

    public void setEpg(String epg) {
        this.epg = epg;
    }

    public String getUa() {
        return TextUtils.isEmpty(ua) ? "" : ua;
    }

    public String getOrigin() {
        return TextUtils.isEmpty(origin) ? "" : origin;
    }

    public String getReferer() {
        return TextUtils.isEmpty(referer) ? "" : referer;
    }

    public Integer getType() {
        return type == null ? 0 : type;
    }

    public String getTimeZone() {
        return TextUtils.isEmpty(timeZone) ? "" : timeZone;
    }

    public String getKeep() {
        return TextUtils.isEmpty(keep) ? "" : keep;
    }

    public void setKeep(String keep) {
        this.keep = keep;
    }

    public Integer getTimeout() {
        return timeout == null ? Constant.TIMEOUT_PLAY : Math.max(timeout, 1) * 1000;
    }

    public JsonElement getHeader() {
        return header;
    }

    public Catchup getCatchup() {
        return catchup == null ? new Catchup() : catchup;
    }

    public Core getCore() {
        return core == null ? new Core() : core;
    }

    public List<Group> getGroups() {
        return groups = groups == null ? new ArrayList<>() : groups;
    }

    public boolean isBoot() {
        return boot;
    }

    public void setBoot(boolean boot) {
        this.boot = boot;
    }

    public boolean isPass() {
        return pass;
    }

    public void setPass(boolean pass) {
        this.pass = pass;
    }

    public boolean isActivated() {
        return activated;
    }

    public void setActivated(boolean activated) {
        this.activated = activated;
    }

    public void setActivated(Live item) {
        this.activated = item.equals(this);
    }

    public int getWidth() {
        return width;
    }

    public void setWidth(int width) {
        this.width = width;
    }

    public String getEpgApi() {
        for (String url : getEpg().split(",")) if (url.contains("{")) return url;
        return getEpg();
    }

    public List<String> getEpgXml() {
        List<String> items = new ArrayList<>();
        for (String epg : getEpg().split(",")) if (!epg.contains("{") && (epg.contains("xml") || epg.contains("gz"))) items.add(epg);
        return items;
    }

    public boolean isEmpty() {
        return getName().isEmpty();
    }

    public Group find(Group item) {
        for (Group group : getGroups()) if (group.getName().equals(item.getName())) return group;
        getGroups().add(item);
        return item;
    }

    public int getBootIcon() {
        return isBoot() ? R.drawable.ic_live_boot : R.drawable.ic_live_block;
    }

    public int getPassIcon() {
        return isPass() ? R.drawable.ic_live_block : R.drawable.ic_live_pass;
    }

    public Live boot(boolean boot) {
        setBoot(boot);
        return this;
    }

    public Live pass(boolean pass) {
        getGroups().clear();
        setPass(pass);
        return this;
    }

    public Live sync() {
        return sync(null);
    }

    public Live sync(Map<String, Live> cache) {
        Live item = cache != null ? cache.get(getName()) : find(getName());
        if (item == null) return this;
        setBoot(item.isBoot());
        setPass(item.isPass());
        setKeep(item.getKeep());
        return this;
    }

    public synchronized void updateMetadata(Live source) {
        if (this == source) return;
        boolean changed = !Objects.equals(click, source.click) || !Objects.equals(logo, source.logo)
                || !Objects.equals(epg, source.epg) || !Objects.equals(ua, source.ua)
                || !Objects.equals(origin, source.origin) || !Objects.equals(referer, source.referer)
                || !Objects.equals(type, source.type) || !Objects.equals(timeZone, source.timeZone)
                || !Objects.equals(timeout, source.timeout) || !Objects.equals(header, source.header)
                || !Objects.equals(catchup, source.catchup)
                || !Objects.equals(core, source.core);
        if (changed) getGroups().clear();
        click = source.click;
        logo = source.logo;
        epg = source.epg;
        ua = source.ua;
        origin = source.origin;
        referer = source.referer;
        type = source.type;
        timeZone = source.timeZone;
        timeout = source.timeout;
        header = source.header;
        catchup = source.catchup;
        core = source.core;
        headers = null;
        if (source.groups != null) {
            List<Group> incoming = new ArrayList<>(source.groups);
            getGroups().clear();
            getGroups().addAll(incoming);
        }
    }

    public Live recent() {
        BaseLoader.get().setLiveRecent(getName(), getApi(), getExt(), getJar());
        return this;
    }

    public Spider spider() {
        return BaseLoader.get().getLiveSpider(getName(), getApi(), getExt(), getJar());
    }

    public Map<String, String> getHeaders() {
        Map<String, String> cached = headers;
        if (cached == null) {
            synchronized (this) {
                cached = headers;
                if (cached == null) {
                    Map<String, String> resolved = fixHeaders(Json.toMap(getHeader()));
                    if (!getUa().isEmpty()) resolved.put(HttpHeaders.USER_AGENT, getUa());
                    if (!getOrigin().isEmpty()) resolved.put(HttpHeaders.ORIGIN, getOrigin());
                    if (!getReferer().isEmpty()) resolved.put(HttpHeaders.REFERER, getReferer());
                    headers = cached = Collections.unmodifiableMap(resolved);
                }
            }
        }
        return new HashMap<>(cached);
    }

    private Map<String, String> fixHeaders(Map<String, String> headers) {
        Map<String, String> result = new HashMap<>();
        for (Map.Entry<String, String> entry : headers.entrySet()) result.put(UrlUtil.fixHeader(entry.getKey()), entry.getValue());
        return result;
    }

    public static Live find(String name) {
        return AppDatabase.get().getLiveDao().find(name);
    }

    public void save() {
        AppDatabase.get().getLiveDao().insertOrUpdate(this);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof Live)) return false;
        Live it = (Live) obj;
        return getName().equals(it.getName());
    }
}
