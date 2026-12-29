package com.fongmi.android.tv.bean;

import com.fongmi.android.tv.utils.TextValues;
import android.view.View;
import android.widget.ImageView;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.gson.HeaderAdapter;
import com.fongmi.android.tv.utils.ImgUtil;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.utils.Json;
import com.github.catvod.utils.Trans;
import com.google.common.net.HttpHeaders;
import com.google.gson.JsonElement;
import com.google.gson.annotations.JsonAdapter;
import com.google.gson.annotations.SerializedName;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

public class Channel {

    @SerializedName("urls")
    private List<String> urls;
    @SerializedName("tvgName")
    private String tvgName;
    @SerializedName("number")
    private String number;
    @SerializedName("logo")
    private String logo;
    @SerializedName("epg")
    private String epg;
    @SerializedName("name")
    private String name;
    @SerializedName("ua")
    private String ua;
    @SerializedName("click")
    private String click;
    @SerializedName("format")
    private String format;
    @SerializedName("origin")
    private String origin;
    @SerializedName("referer")
    private String referer;
    @SerializedName("tvgId")
    private String tvgId;
    @SerializedName("catchup")
    private Catchup catchup;
    @SerializedName("header")
    @JsonAdapter(HeaderAdapter.class)
    private Map<String, String> header;
    @SerializedName("parse")
    private Integer parse;
    @SerializedName("drm")
    private Drm drm;

    private transient Map<Integer, Map<String, String>> lineHeaders;
    private transient Map<String, String> sourceHeaders;
    private boolean selected;
    private transient boolean replay;
    private Group group;
    private String url;
    private String msg;
    private Epg data;
    private int line;

    public boolean isReplay() { return replay; }

    public void setReplay(boolean replay) { this.replay = replay; }

    public static Channel objectFrom(JsonElement element) {
        return App.gson().fromJson(element, Channel.class);
    }

    public static Channel create(int number) {
        return new Channel().setNumber(number);
    }

    public static Channel create(String name) {
        return new Channel(name);
    }

    public static Channel create(Channel channel) {
        return new Channel().copy(channel);
    }

    public static Channel error(String msg) {
        Channel result = new Channel();
        result.setMsg(msg);
        return result;
    }

    public Channel() {
    }

    public Channel(String name) {
        this.name = name;
    }

    public String getTvgName() {
        return TextValues.isEmpty(tvgName) ? getName() : tvgName;
    }

    public String getTvgId() {
        return hasTvgId() ? tvgId : getTvgName();
    }

    public boolean hasTvgId() {
        return tvgId != null && !tvgId.isEmpty();
    }

    public void setTvgId(String tvgId) {
        this.tvgId = tvgId;
    }

    public void setTvgName(String tvgName) {
        this.tvgName = tvgName;
    }

    public List<String> getUrls() {
        return urls = urls == null ? new ArrayList<>() : urls;
    }

    public void setUrls(List<String> urls) {
        this.urls = urls;
    }

    public String getNumber() {
        return TextValues.isEmpty(number) ? "" : number;
    }

    public void setNumber(String number) {
        this.number = number;
    }

    public String getLogo() {
        return TextValues.isEmpty(logo) ? "" : logo;
    }

    public void setLogo(String logo) {
        this.logo = logo;
    }

    public String getEpg() {
        return TextValues.isEmpty(epg) ? "" : epg;
    }

    public void setEpg(String epg) {
        this.epg = epg;
    }

    public String getName() {
        return TextValues.isEmpty(name) ? "" : name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getUa() {
        return TextValues.isEmpty(ua) ? "" : ua;
    }

    public void setUa(String ua) {
        this.ua = ua;
    }

    public String getClick() {
        return TextValues.isEmpty(click) ? "" : click;
    }

    public void setClick(String click) {
        this.click = click;
    }

    public String getFormat() {
        return format;
    }

    public void setFormat(String format) {
        this.format = format;
    }

    public String getOrigin() {
        return TextValues.isEmpty(origin) ? "" : origin;
    }

    public void setOrigin(String origin) {
        this.origin = origin;
    }

    public String getReferer() {
        return TextValues.isEmpty(referer) ? "" : referer;
    }

    public void setReferer(String referer) {
        this.referer = referer;
    }

    public Catchup getCatchup() {
        return catchup == null ? new Catchup() : catchup;
    }

    public void setCatchup(Catchup catchup) {
        this.catchup = catchup;
    }

    public Map<String, String> getHeader() {
        Map<String, String> fields = baseHeaders();
        if (lineHeaders != null && lineHeaders.containsKey(line)) fields.putAll(lineHeaders.get(line));
        return fields;
    }

    public void setLineHeaders(int index, Map<String, String> fields) {
        if (lineHeaders == null) lineHeaders = new HashMap<>();
        lineHeaders.put(index, fixHeaders(fields));
    }

    private Map<String, String> baseHeaders() {
        Map<String, String> fields = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        if (sourceHeaders != null) fields.putAll(sourceHeaders);
        if (header != null) fields.putAll(fixHeaders(header));
        return fields;
    }

    public void setHeader(Map<String, String> header) {
        this.header = header;
    }

    public Integer getParse() {
        return parse == null ? 0 : parse;
    }

    public void setParse(Integer parse) {
        this.parse = parse;
    }

    public Drm getDrm() {
        return drm;
    }

    public void setDrm(Drm drm) {
        this.drm = drm;
    }

    public Group getGroup() {
        return group;
    }

    public void setGroup(Group group) {
        this.group = group;
    }

    public String getUrl() {
        return TextValues.isEmpty(url) ? "" : url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public void clearUrl() {
        this.url = null;
    }

    public String getMsg() {
        return TextValues.isEmpty(msg) ? "" : msg;
    }

    public void setMsg(String msg) {
        this.msg = msg;
    }

    public boolean hasMsg() {
        return getMsg().length() > 0;
    }

    public Epg getData() {
        return data == null ? new Epg() : data;
    }

    public void setData(Epg data) {
        this.data = data;
    }

    public int getLine() {
        return line;
    }

    public void setLine(int line) {
        int next = Math.max(line, 0);
        if (this.line != next) clearUrl();
        this.line = next;
    }

    public boolean isSelected() {
        return selected;
    }

    public void setSelected(boolean selected) {
        this.selected = selected;
    }

    public void setSelected(Channel item) {
        this.selected = item.equals(this);
    }

    public int getLineVisible() {
        return isOnly() ? View.GONE : View.VISIBLE;
    }

    public void loadLogo(ImageView view) {
        ImgUtil.loadLive(getLogo(), view);
    }

    public void addUrls(String... urls) {
        getUrls().addAll(new ArrayList<>(Arrays.asList(urls)));
    }

    public void nextLine() {
        setLine(getLine() < getUrls().size() - 1 ? getLine() + 1 : 0);
    }

    public void prevLine() {
        setLine(getLine() > 0 ? getLine() - 1 : getUrls().size() - 1);
    }

    public String getCurrent() {
        return getLineUrl(getLine());
    }

    public boolean isOnly() {
        return getUrls().size() == 1;
    }

    public boolean isLast() {
        return getUrls().isEmpty() || getLine() == getUrls().size() - 1;
    }

    public boolean hasCatchup() {
        if (getCatchup().isEmpty() && getCurrent().contains("/PLTV/")) setCatchup(Catchup.PLTV());
        if (!getCatchup().getRegex().isEmpty()) return getCatchup().match(getCurrent());
        return !getCatchup().isEmpty();
    }

    public String getLineText() {
        if (getUrls().size() <= 1 || getLine() < 0 || getLine() >= getUrls().size()) return "";
        String current = getUrls().get(getLine());
        String line = current == null ? "" : getLineName(current);
        if (!line.isEmpty()) return line;
        return ResUtil.getString(R.string.live_line, getLine() + 1);
    }

    public Channel setNumber(int number) {
        setNumber(String.format(Locale.getDefault(), "%03d", number));
        return this;
    }

    public Channel group(Group group) {
        setGroup(group);
        return this;
    }

    public void live(Live live) {
        sourceHeaders = live.getHeaders();
        if (!live.getClick().isEmpty() && getClick().isEmpty()) setClick(live.getClick());
        if (!live.getCatchup().isEmpty() && getCatchup().isEmpty()) setCatchup(live.getCatchup());
        if (live.getEpg().contains("{") && !getEpg().startsWith("http")) setEpg(live.getEpgApi().replace("{id}", getTvgId()).replace("{name}", getTvgName()).replace("{epg}", getEpg()));
        if (live.getLogo().contains("{") && !getLogo().startsWith("http")) setLogo(live.getLogo().replace("{id}", getTvgId()).replace("{name}", getTvgName()).replace("{logo}", getLogo()));
    }

    public void setLine(String line) {
        for (int i = 0; i < getUrls().size(); i++) {
            String url = getUrls().get(i);
            if (url != null && (url.equals(line) || getPlayUrl(url).equals(line))) {
                setLine(i);
                break;
            }
        }
    }

    public String getLineUrl(int index) {
        if (index < 0 || index >= getUrls().size()) return "";
        String url = getUrls().get(index);
        return url == null ? "" : getPlayUrl(url);
    }

    private String getPlayUrl(String url) {
        // A label before the headers takes precedence over '$' in a cookie or user agent.
        String address = UrlUtil.stripTag(url);
        int index = getLineIndex(address);
        if (index >= 0) return address.substring(0, index) + url.substring(address.length());
        index = getLineIndex(url);
        return index < 0 ? url : url.substring(0, index);
    }

    private String getLineName(String url) {
        String address = UrlUtil.stripTag(url);
        int index = getLineIndex(address);
        if (index >= 0) return address.substring(index + 1);
        index = getLineIndex(url);
        return index < 0 ? "" : url.substring(index + 1);
    }

    private int getLineIndex(String url) {
        int index = url.lastIndexOf('$');
        if (index <= 0 || index >= url.length() - 1) return -1;
        String line = url.substring(index + 1);
        if (line.contains("://") || line.contains("/") || line.contains("?") || line.contains("&") || line.contains("=") || line.contains("#")) return -1;
        return index;
    }

    public Map<String, String> getHeaders() {
        Map<String, String> fields = headersFor(getLine());
        if (!getUrl().isEmpty()) fields.putAll(UrlUtil.getTagHeaders(getUrl()));
        return fields;
    }

    public Map<String, String> headersFor(int index) {
        Map<String, String> fields = baseHeaders();
        if (!getUa().isEmpty()) fields.put(HttpHeaders.USER_AGENT, getUa());
        if (!getOrigin().isEmpty()) fields.put(HttpHeaders.ORIGIN, getOrigin());
        if (!getReferer().isEmpty()) fields.put(HttpHeaders.REFERER, getReferer());
        if (lineHeaders != null && lineHeaders.containsKey(index)) fields.putAll(lineHeaders.get(index));
        fields.putAll(UrlUtil.getTagHeaders(index == getLine() ? getCurrent() : getLineUrl(index)));
        return fields;
    }

    private Map<String, String> fixHeaders(Map<String, String> headers) {
        Map<String, String> result = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Map.Entry<String, String> entry : headers.entrySet()) result.put(UrlUtil.fixHeader(entry.getKey()), entry.getValue());
        return result;
    }

    public Channel copy(Channel item) {
        setCatchup(item.getCatchup());
        setReferer(item.getReferer());
        setTvgId(item.hasTvgId() ? item.getTvgId() : null);
        setTvgName(item.getTvgName());
        setHeader(item.header);
        sourceHeaders = item.sourceHeaders;
        lineHeaders = item.lineHeaders;
        setNumber(item.getNumber());
        setOrigin(item.getOrigin());
        setFormat(item.getFormat());
        setParse(item.getParse());
        setClick(item.getClick());
        setLogo(item.getLogo());
        setName(item.getName());
        setUrls(item.getUrls());
        setData(item.getData());
        setDrm(item.getDrm());
        setEpg(item.getEpg());
        setUa(item.getUa());
        return this;
    }

    public Channel trans() {
        if (Trans.pass()) return this;
        this.name = Trans.s2t(name);
        return this;
    }

    public Result result() {
        Result result = new Result();
        result.setDrm(getDrm());
        result.setParse(getParse());
        result.setFormat(getFormat());
        result.setUrl(TextValues.isEmpty(getUrl()) ? getCurrent() : getUrl());
        result.setClick(getClick());
        result.setHeader(Json.toObject(getHeaders()));
        return result;
    }

    @Override
    public boolean equals(@Nullable Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof Channel)) return false;
        Channel it = (Channel) obj;
        if (!getNumber().isEmpty() && !it.getNumber().isEmpty()) return getNumber().equals(it.getNumber());
        return getName().equals(it.getName());
    }

    @Override
    public int hashCode() {
        return !getNumber().isEmpty() ? Objects.hash(getNumber()) : Objects.hash(getName());
    }
}
