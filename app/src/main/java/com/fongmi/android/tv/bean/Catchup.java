package com.fongmi.android.tv.bean;

import com.fongmi.android.tv.utils.TextValues;
import com.fongmi.android.tv.utils.UrlUtil;

import com.google.gson.annotations.SerializedName;

import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class Catchup {

    private static final Pattern TOKEN = Pattern.compile("\\$?\\{[^}]*\\}");

    @SerializedName("type")
    private String type;
    @SerializedName("days")
    private String days;
    @SerializedName("regex")
    private String regex;
    @SerializedName("source")
    private String source;
    @SerializedName("replace")
    private String replace;
    private transient volatile String compiledRegexSource;
    private transient volatile Pattern compiledRegex;

    public static Catchup PLTV() {
        Catchup item = new Catchup();
        item.setDays("7");
        item.setType("append");
        item.setRegex("/PLTV/");
        item.setSource("?playseek=${(b)yyyyMMddHHmmss}-${(e)yyyyMMddHHmmss}");
        return item;
    }

    public static Catchup create() {
        return new Catchup();
    }

    public static Catchup decide(Catchup major, Catchup minor) {
        Catchup selected = !major.isEmpty() ? major : minor;
        if (selected.isEmpty()) return null;
        String days = major.getDays().isEmpty() ? minor.getDays() : major.getDays();
        if (days.equals(selected.getDays())) return selected;
        Catchup result = new Catchup();
        result.type = selected.type;
        result.regex = selected.regex;
        result.source = selected.source;
        result.replace = selected.replace;
        result.days = days;
        return result;
    }

    public String getType() {
        return TextValues.isEmpty(type) ? "" : type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getDays() {
        return TextValues.isEmpty(days) ? "" : days;
    }

    public void setDays(String days) {
        this.days = days;
    }

    public String getRegex() {
        return TextValues.isEmpty(regex) ? "" : regex;
    }

    public void setRegex(String regex) {
        this.regex = regex;
        this.compiledRegexSource = null;
        this.compiledRegex = null;
    }

    public String getSource() {
        return TextValues.isEmpty(source) ? "" : source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public void setReplace(String replace) {
        this.replace = replace;
    }

    public boolean match(String url) {
        String patternText = getRegex();
        if (url.contains(patternText)) return true;
        Pattern pattern = compiledRegex;
        if (pattern == null || !patternText.equals(compiledRegexSource)) {
            try {
                pattern = Pattern.compile(patternText);
            } catch (java.util.regex.PatternSyntaxException ignored) {
                pattern = Pattern.compile(Pattern.quote(patternText));
            }
            compiledRegexSource = patternText;
            compiledRegex = pattern;
        }
        return pattern.matcher(url).find();
    }

    public boolean isEmpty() {
        return getSource().isEmpty();
    }

    private boolean isAppend() {
        return getType().equals("append");
    }

    private boolean isDefault() {
        return getType().equals("default");
    }

    private String format(String url, String result) {
        String mediaUrl = UrlUtil.stripTag(url);
        String tags = url.substring(mediaUrl.length());
        url = rewrite(mediaUrl);
        int fragment = url.indexOf('#');
        String fragmentSuffix = fragment < 0 ? "" : url.substring(fragment);
        if (fragment >= 0) url = url.substring(0, fragment);
        int query = url.indexOf('?');
        if (result.startsWith("?") && query >= 0) {
            String separator = query == url.length() - 1 || url.endsWith("&") ? "" : "&";
            result = separator + result.substring(1);
        }
        return url + result + fragmentSuffix + tags;
    }

    private String rewrite(String url) {
        if (!TextValues.isEmpty(replace)) {
            String[] parts = replace.split(",", 2);
            if (parts.length == 2 && !parts[0].isEmpty()) {
                try {
                    return url.replaceAll(parts[0], parts[1]);
                } catch (IllegalArgumentException | IndexOutOfBoundsException ignored) {
                    // Fall back to legacy PLTV rewriting for invalid rules.
                }
            }
        }
        return url.replace("/PLTV/", "/TVOD/");
    }

    public String format(String url, EpgData data) {
        return format(url, data, defaultTimeZone(url, TimeZone.getDefault()));
    }

    public static TimeZone defaultTimeZone(String url, TimeZone deviceTimeZone) {
        return url.contains("/PLTV/") ? TimeZone.getTimeZone("Asia/Shanghai") : deviceTimeZone;
    }

    public String format(String url, EpgData data, TimeZone timeZone) {
        String result = getSource();
        if (data.isInRange()) return url;
        Matcher matcher = TOKEN.matcher(result);
        StringBuffer formatted = new StringBuffer();
        while (matcher.find()) matcher.appendReplacement(formatted, Matcher.quoteReplacement(data.format(matcher.group(), timeZone)));
        result = matcher.appendTail(formatted).toString();
        return isDefault() ? result : format(url, result);
    }
}
